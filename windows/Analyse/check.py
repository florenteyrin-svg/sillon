"""Checks of the build, on Windows: a small server with a few made-up songs, the finished program against it, pictures of its window."""
import base64
import http.server
import json
import os
import subprocess
import sys
import threading
import time
import urllib.parse

EXE, FFMPEG = sys.argv[1], sys.argv[2]
os.makedirs("songs", exist_ok=True)
SONGS = {}
for i, (bpm, ext, codec) in enumerate(((120, "flac", ["-c:a", "flac"]), (98, "m4a", ["-c:a", "alac"]), (128, "mp3", ["-b:a", "192k"]), (110, "flac", ["-c:a", "flac"]))):
    p, b = f"songs/s{i}.{ext}", 60 / bpm
    n = 90 if i < 3 else 20
    e = f"0.6*sin(2*PI*(50+90*exp(-30*mod(t,{b})))*mod(t,{b}))*exp(-9*mod(t,{b}))+0.2*(random(0)-0.5)*exp(-60*mod(t+{b}/2,{b}))+0.1*sin(2*PI*220*(1+0.25*mod(floor(t/{b}/4),2))*t)"
    subprocess.run([FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", f"aevalsrc='{e}':d={n}:s=44100", "-ac", "2", *codec, p], check=True)
    SONGS[f"s{i}"] = dict(path=p, duration=n, bpm=bpm)
got = {}


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def answer(self, body, code=200, **headers):
        self.send_response(code)
        for k, v in headers.items():
            self.send_header(k.replace("_", "-"), v)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        auth = self.headers.get("Authorization", "")
        if auth not in ("Bearer cle", "Basic " + base64.b64encode(b"moi:secret").decode()):
            return self.answer(b"{}", 401)
        done = {k for k, _ in got if (k, "info") in got}
        if u.path == "/api/me":
            r = dict(name="moi", admin=True, apiKey="cle")
        elif u.path == "/api/mix/playlists":
            r = dict(playlists=[dict(id="p", name="Ma grande playlist", songs=len(SONGS), known=len(done), smart=False), dict(id="q", name="Soirée d'été", songs=2, known=0, smart=False)])
        elif u.path == "/api/mix/songs":
            r = dict(known=len(done), songs=[dict(id=k, title=f"Chanson {k}", artist="Essai", duration=v["duration"]) for k, v in SONGS.items() if k not in done])
        else:
            with open(SONGS[urllib.parse.parse_qs(u.query)["id"][0]]["path"], "rb") as f:
                b = f.read()
            at = self.headers.get("Range")
            if at:
                a, z = at.split("=")[1].split("-")
                a, z = int(a), int(z or len(b) - 1)
                try:
                    return self.answer(b[a: z + 1], 206, Content_Range=f"bytes {a}-{z}/{len(b)}", Accept_Ranges="bytes")
                except OSError:
                    return
            return self.answer(b, Accept_Ranges="bytes")
        self.answer(json.dumps(r).encode())

    def do_PUT(self):
        _, _, _, _, key, part = self.path.split("/")
        got[key, part] = self.rfile.read(int(self.headers["Content-Length"]))
        self.answer(b"{}")


server = http.server.ThreadingHTTPServer(("127.0.0.1", 4797), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()

t0 = time.time()
r = subprocess.run([EXE, "--test", "http://127.0.0.1:4797", "moi", "secret", "Ma grande playlist"], timeout=1500)
print(open("test.txt", encoding="utf8").read()[-3000:] if os.path.exists("test.txt") else "(no console)")
print("exit", r.returncode, round(time.time() - t0), "s")
log = os.path.join(os.environ["APPDATA"], "Sillon Analyse", "journal.txt")
print(open(log, encoding="utf8").read() if os.path.exists(log) else "no log")
bad = r.returncode != 0
for k, v in SONGS.items():
    info = json.loads(got.get((k, "info"), b"{}"))
    bpm = info.get("start", {}).get("bpm")
    print(k, v["bpm"], "->", bpm, "voices", info.get("voices"), "intro", len(got.get((k, "intro"), b"")))
    bad |= not info or v["duration"] > 45 and (not bpm or abs(bpm / v["bpm"] - 1) > 0.01)

# The window, as a person sees it
got.clear()
with open(os.path.join(os.environ["APPDATA"], "Sillon Analyse", "compte.json"), "w") as f:
    json.dump(dict(url="http://127.0.0.1:4797", key="cle"), f)
from PIL import ImageGrab
p = subprocess.Popen([EXE, "--auto"])
for i, wait in enumerate((5, 14, 60)):
    time.sleep(wait)
    ImageGrab.grab().save(f"window{i}.png")
end = time.time() + 400
while time.time() < end and len([1 for _, part in got if part == "info"]) < len(SONGS):
    time.sleep(1)
time.sleep(4)
ImageGrab.grab().save("window3.png")
print("window: done", len([1 for _, part in got if part == "info"]), "still there", p.poll() is None)
bad |= p.poll() is not None
subprocess.run(["taskkill", "/F", "/T", "/PID", str(p.pid)], capture_output=True)
sys.exit(1 if bad else 0)
