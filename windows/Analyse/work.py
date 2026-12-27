"""The work of « Sillon Analyse »: fetches each song from the server, listens to it, sends back what a phone needs to mix it."""
import collections
import json
import multiprocessing
import os
import queue
import shutil
import sys
import threading
import time
import traceback
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor

HERE = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
for p in (HERE, os.path.join(HERE, "..", "..", "dj")):
    if os.path.exists(os.path.join(p, "sillon_song.py")):
        sys.path.insert(0, p)
os.environ["PATH"] = HERE + os.pathsep + os.environ.get("PATH", "")   # ffmpeg.exe is beside

HOME = os.path.join(os.environ.get("APPDATA") or os.path.expanduser("~/.config"), "Sillon Analyse")


class NoServer(Exception):
    """The server does not answer: wait, do not give the song up."""


class Refused(Exception):
    pass


def log(*a):
    try:
        os.makedirs(HOME, exist_ok=True)
        p = os.path.join(HOME, "journal.txt")
        if os.path.exists(p) and os.path.getsize(p) > 3_000_000:
            os.replace(p, p + ".1")
        with open(p, "a", encoding="utf8") as f:
            print(time.strftime("%d/%m %H:%M:%S"), *a, file=f)
    except OSError:
        pass


# Straight to the server: a proxy set in Windows (VPN, antivirus...) often cannot reach a home address
_net = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class Server:
    def __init__(self, url, key=""):
        url = url.strip().rstrip("/")
        self.url = url if url.startswith("http") else "http://" + url
        self.key = key

    def call(self, method, path, body=None, auth=None, limit=60):
        req = urllib.request.Request(self.url + path, data=body, method=method)
        req.add_header("Authorization", auth or "Bearer " + self.key)
        if body is not None:
            req.add_header("Content-Type", "application/octet-stream")
        t0 = time.time()
        said = lambda what: log(f"{method} {path.split('?')[0]}: {what}, {time.time() - t0:.1f} s")
        try:
            with _net.open(req, timeout=limit) as r:
                v = json.loads(r.read() or b"{}")
            if method == "GET":
                said("ok")
            return v
        except urllib.error.HTTPError as e:
            said(e.code)
            if e.code in (502, 503, 504):
                raise NoServer(f"réponse {e.code}") from None
            raise Refused(str(e.code)) from None
        except (OSError, ValueError) as e:
            said(f"{type(e).__name__} {e}")
            raise NoServer(str(e)) from None

    def sign_in(self, user, password):
        import base64
        me = self.call("GET", "/api/me", auth="Basic " + base64.b64encode(f"{user}:{password}".encode()).decode(), limit=15)
        self.key = me["apiKey"]
        return me

    def songs(self, playlists):
        return self.call("GET", "/api/mix/songs?" + urllib.parse.urlencode([("playlist", p) for p in playlists]))

    def stream(self, song):
        return self.url + "/rest/stream?" + urllib.parse.urlencode({"id": song["id"], "format": "raw", "c": "sillon-analyse", "v": "1.16.1"})


def _listen(url, duration, headers):   # in another process
    import sillon_song
    return sillon_song.listen(url, duration, headers)


def _gentle():
    """Below everything else on the computer: a game or the desktop always comes first."""
    if os.name == "nt":
        import ctypes
        k = ctypes.windll.kernel32
        k.GetCurrentProcess.restype = ctypes.c_void_p
        k.SetPriorityClass(ctypes.c_void_p(k.GetCurrentProcess()), 0x4000)
    else:
        os.nice(5)


def _try_card(folder, out):
    """In another process: a graphics driver that hangs or falls over does not take the program with it."""
    import numpy as np
    import voices
    try:
        _gentle()
        x = np.load(os.path.join(folder, "essai.npy"))
        v = voices.Voices(folder, "gpu")
        v.piece(x)   # the first one prepares the card
        t0 = time.perf_counter()
        y = v.piece(x)
        t = time.perf_counter() - t0
        np.save(os.path.join(folder, "essai-carte.npy"), y)
        out.put(("ok", t))
    except BaseException as e:
        out.put(("no", f"{type(e).__name__} {e}"))


def _stay_awake(on):
    if os.name == "nt":
        import ctypes
        ctypes.windll.kernel32.SetThreadExecutionState(0x80000001 if on else 0x80000000)


class Work:
    """State read by the window: phase, message, done, failed, left, now, device, per_song..."""

    def __init__(self, server, playlists, only=None):
        self.server, self.playlists, self.only = server, playlists, only
        self.phase, self.message = "start", "Préparation…"
        self.done, self.failed, self.total, self.known = 0, [], 0, 0
        self.now, self.device, self.bench = "", "", ""
        self.sent = 0
        self.began = None
        self.ends = collections.deque(maxlen=30)
        self.stopping = threading.Event()
        self.thread = threading.Thread(target=self._run, daemon=True)
        self.waiting = ""

    def start(self):
        self.thread.start()
        return self

    def stop(self):
        self.stopping.set()

    @property
    def per_song(self):
        """Seconds from one song to the next, over the last ones."""
        if len(self.ends) < 2:
            return None
        return (self.ends[-1] - self.ends[0]) / (len(self.ends) - 1)

    @property
    def left(self):
        p = self.per_song
        return None if p is None else p * max(0, self.total - self.done - len(self.failed))

    def _run(self):
        try:
            _gentle()
            _stay_awake(True)
            self._work()
            self.phase = "stopped" if self.stopping.is_set() else "end"
        except Exception as e:
            log(traceback.format_exc())
            self.phase, self.message = "error", {"404": "Ton serveur Sillon doit être mis à jour", "401": "Connexion refusée : reconnecte-toi",
                                                 "403": "Il faut le compte administrateur"}.get(str(e), f"Erreur : {e}")
        finally:
            _stay_awake(False)

    def _patient(self, do):
        """Again until the server answers."""
        wait = 3
        while True:
            try:
                r = do()
                self.waiting = ""
                return r
            except NoServer as e:
                log("server:", e)
                self.waiting = "Le serveur ne répond pas, je réessaie…"
                if self.stopping.wait(wait):
                    raise
                wait = min(60, wait * 2)

    # ---- what takes songs apart

    def _voices(self):
        import numpy as np
        import voices
        self.message = "Je récupère le modèle qui sépare les voix (84 Mo, une seule fois)…"
        voices.fetch(HOME, lambda p: setattr(self, "message", f"Je récupère le modèle qui sépare les voix (84 Mo, une seule fois) : {p} %"))
        self.message = "Je mesure la vitesse de ton processeur…"
        t = np.arange(voices.SEGMENT) / 44100
        r = np.random.default_rng(1)
        x = np.stack([np.sin(2 * np.pi * f * t) * (0.6 + 0.4 * np.sin(5 * t)) + 0.3 * r.standard_normal(len(t)) * (t % 0.5 < 0.05) for f in (220, 331)]).astype(np.float32)
        threads = max(2, (os.cpu_count() or 4) * 2 // 3)
        cpu = voices.Voices(HOME, "cpu", threads)
        t0 = time.perf_counter()
        ref = cpu.piece(x)
        slow = time.perf_counter() - t0
        try:
            np.save(os.path.join(HOME, "essai.npy"), x)
            out = multiprocessing.Queue()
            p = multiprocessing.Process(target=_try_card, args=(HOME, out), daemon=True)
            p.start()
            t0, r = time.time(), None
            while r is None and p.is_alive() and time.time() - t0 < 150 and not self.stopping.is_set():
                self.message = f"J'essaie ta carte graphique ({time.time() - t0:.0f} s)…"
                try:
                    r = out.get(timeout=0.5)
                except queue.Empty:
                    pass
            if r is None:
                try:
                    r = out.get(timeout=1)
                except queue.Empty:
                    r = ("no", f"no answer (ended: {p.exitcode})")
            p.join(5)
            if p.is_alive():
                p.terminate()
            if r[0] != "ok":
                raise RuntimeError(r[1])
            fast, y = r[1], np.load(os.path.join(HOME, "essai-carte.npy"))
            off = float(np.sqrt(((y - ref) ** 2).mean() / (ref ** 2).mean()))
            log(f"card {fast:.2f} s, processor {slow:.2f} s, difference {off:.5f}")
            if not off < 0.02:
                self.bench = "La carte graphique donne un résultat faux : je prends le processeur"
            elif fast > slow:
                self.bench = f"Le processeur est plus rapide ({slow:.1f} s contre {fast:.1f} s)"
            else:
                self.bench = f"Carte graphique {slow / fast:.1f} fois plus rapide que le processeur ({fast:.1f} s contre {slow:.1f} s)".replace(".", ",")
                self.message = "Je prépare ta carte graphique…"
                gpu = voices.Voices(HOME, "gpu")
                self.device = "gpu"
                del cpu
                return gpu
        except Exception as e:
            log("card:", type(e).__name__, e)
            self.bench = "Carte graphique pas utilisable : je prends le processeur"
        self.device = "cpu"
        return cpu

    def _apart(self, h):
        """Both ends taken apart; the card may be taken away (a game, a driver update): the processor goes on."""
        import voices
        for again in (True, False):
            try:
                return self.voices.separate(h["b"]), self.voices.separate(h["a"])
            except Exception as e:
                log("separation:", type(e).__name__, e)
                if not again or self.device != "gpu":
                    raise
                self.device, self.bench = "cpu", "La carte graphique a lâché : je continue avec le processeur"
                self.voices = voices.Voices(HOME, "cpu", max(2, (os.cpu_count() or 4) * 2 // 3))

    # ---- one song after the other

    def _work(self):
        import sillon_song
        log("begins,", len(self.playlists), "playlists")
        self.message = "Je demande la liste des chansons au serveur…"
        r = self._patient(lambda: self.server.songs(self.playlists))
        todo, self.known = r["songs"], r["known"]
        if self.only:
            todo = todo[: self.only]
        self.total = len(todo)
        if not todo:
            return
        self.voices = self._voices()
        log(f"{self.total} songs, {self.device}, {self.bench}")
        self.phase, self.began = "work", time.time()
        self.ends.append(time.time())
        ahead = 3 if self.device == "gpu" else 1
        headers = f"Authorization: Bearer {self.server.key}\r\n"
        todo = collections.deque((s, 0) for s in todo)
        coming = collections.deque()
        lock = threading.Lock()

        def finish(song, h, b, a, tries):
            try:
                info, intro = sillon_song.describe(h, b, a)
                path = "/api/mix/song/" + urllib.parse.quote(song["id"]) + "/"
                if intro:
                    self._patient(lambda: self.server.call("PUT", path + "intro", intro, limit=300))
                data = json.dumps(info, separators=(",", ":")).encode()
                self._patient(lambda: self.server.call("PUT", path + "info", data))
                with lock:
                    self.done += 1
                    self.sent += len(data) + len(intro or b"")
                    self.ends.append(time.time())
            except NoServer:
                pass   # stopped while waiting
            except Exception as e:
                missed(song, e, tries)

        def missed(song, e, tries):
            log("song:", song.get("artist"), "-", song.get("title"), ":", e)
            with lock:
                if tries == 0:
                    todo.append((song, 1))   # once more at the end
                else:
                    self.failed.append(f"{song.get('artist')} - {song.get('title')}")

        with ProcessPoolExecutor(2 if self.device == "gpu" else 1, initializer=_gentle) as ears, ThreadPoolExecutor(2) as ends:
            going = []
            while not self.stopping.is_set():
                while todo and len(coming) < ahead:
                    s, tries = todo.popleft()
                    coming.append((s, tries, ears.submit(_listen, self.server.stream(s), float(s["duration"]), headers)))
                if not coming:
                    if any(not g.done() for g in going):   # one of them may come back
                        time.sleep(0.2)
                        continue
                    if todo:
                        continue
                    break
                song, tries, f = coming.popleft()
                self.now = " - ".join(v for v in (song.get("artist"), song.get("title")) if v)
                try:
                    h = f.result()
                    b, a = (None, None) if sillon_song.short(h) else self._apart(h)
                except Exception as e:
                    # A server that stopped looks like a broken song: make sure it is there before judging
                    try:
                        self._patient(lambda: self.server.call("GET", "/api/me", limit=15))
                    except (NoServer, Refused):
                        break
                    missed(song, e, tries)
                    continue
                going = [g for g in going if not g.done()]
                while len(going) > 2 and not self.stopping.is_set():
                    time.sleep(0.1)
                    going = [g for g in going if not g.done()]
                going.append(ends.submit(finish, song, h, b, a, tries))
                h = b = a = None
            for _, _, f in coming:
                f.cancel()
            self.now = ""
