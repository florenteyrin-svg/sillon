"""« Sillon Analyse »: the window. `--test URL USER PASSWORD PLAYLIST` does the work without it (checks of the build)."""
import json
import multiprocessing
import os
import sys
import time

import work


def saved():
    """The account of this program, or the one of Sillon for Windows when it is installed."""
    for p, u, k in ((os.path.join(work.HOME, "compte.json"), "url", "key"),
                    (os.path.join(os.environ.get("APPDATA", ""), "Sillon", "settings.json"), "ServerUrl", "ApiKey")):
        try:
            with open(p, encoding="utf8") as f:
                d = json.load(f)
            low = {a.lower(): b for a, b in d.items()}
            if low.get(u.lower()) and low.get(k.lower()):
                return low[u.lower()], low[k.lower()]
        except (OSError, ValueError, AttributeError):
            pass
    return None


def save(server):
    os.makedirs(work.HOME, exist_ok=True)
    with open(os.path.join(work.HOME, "compte.json"), "w", encoding="utf8") as f:
        json.dump({"url": server.url, "key": server.key}, f)


def span(s):
    s = int(s)
    if s >= 86400:
        return f"{s // 86400} j {s % 86400 // 3600} h"
    if s >= 3600:
        return f"{s // 3600} h {s % 3600 // 60:02d}"
    return f"{s // 60} min" if s >= 60 else f"{s} s"


def window(auto=False):
    import threading
    import tkinter as tk
    from tkinter import ttk

    BG, CARD, TEXT, SOFT, RED = "#141416", "#202024", "#f4f4f5", "#a1a1aa", "#fa2d48"
    if os.name == "nt":
        import ctypes
        try:
            ctypes.windll.shcore.SetProcessDpiAwareness(1)
        except OSError:
            pass
    root = tk.Tk()
    k = root.winfo_fpixels("1i") / 96
    px = lambda v: int(v * k)
    root.title("Sillon Analyse")
    root.configure(bg=BG)
    try:
        root.iconbitmap(os.path.join(work.HERE, "sillon.ico"))
    except tk.TclError:
        pass
    # Never taller than the screen: the buttons are at the bottom
    root.geometry(f"{px(620)}x{min(px(620), root.winfo_screenheight() - px(110))}+{px(80)}+{px(20)}")
    root.minsize(px(520), px(420))

    def trouble(kind, e, trace):
        """Whatever goes wrong is said, never a button that does nothing."""
        import traceback
        from tkinter import messagebox
        work.log("".join(traceback.format_exception(kind, e, trace)))
        messagebox.showerror("Sillon Analyse", f"Quelque chose n'a pas marché :\n{kind.__name__} : {e}\n\nEnvoie une capture de ce message.")
    root.report_callback_exception = trouble
    font = lambda size, bold=False: ("Segoe UI", size, "bold" if bold else "normal")
    ttk.Style().theme_use("clam")
    ttk.Style().configure("S.Horizontal.TProgressbar", troughcolor=CARD, background=RED, bordercolor=CARD, lightcolor=RED, darkcolor=RED, thickness=px(10))
    page = tk.Frame(root, bg=BG, padx=px(28), pady=px(22))
    page.pack(fill="both", expand=True)
    label = lambda parent, text="", size=10, color=TEXT, bold=False, **o: tk.Label(parent, text=text, bg=parent["bg"], fg=color, font=font(size, bold), anchor="w", justify="left", **o)
    button = lambda parent, text, do, main=True: tk.Button(parent, text=text, command=do, bg=RED if main else CARD, fg="white", activebackground="#d9243c" if main else "#2c2c32",
                                                         activeforeground="white", disabledforeground="#8a8a92", relief="flat", bd=0, font=font(11, True), padx=px(20), pady=px(9), cursor="hand2")
    state = {"server": None, "work": None}

    def clear(title):
        for w in page.winfo_children():
            w.destroy()
        label(page, title, 20, bold=True).pack(fill="x", pady=(0, px(4)))

    def away(do, then, fail, waiting=lambda seconds: None):
        """Network calls never freeze the window, and the time they take is shown."""
        box, t0 = {}, time.time()

        def go():
            try:
                box["ok"] = do()
            except Exception as e:
                box["no"] = e
        t = threading.Thread(target=go, daemon=True)
        t.start()

        def look():
            if t.is_alive():
                waiting(int(time.time() - t0))
                root.after(80, look)
            elif "no" in box:
                fail(box["no"])
            else:
                then(box["ok"])
        look()

    def account(message=""):
        clear("Connexion à ton serveur")
        label(page, "Le même compte que dans l'application Sillon.", color=SOFT).pack(fill="x", pady=(0, px(14)))
        fields = []
        for name, value, hide in (("Adresse du serveur", (saved() or ("http://10.0.0.2:4747", ""))[0], ""), ("Utilisateur", "", ""), ("Mot de passe", "", "•")):
            label(page, name, 10, SOFT).pack(fill="x")
            e = tk.Entry(page, bg=CARD, fg=TEXT, insertbackground=TEXT, relief="flat", font=font(12), show=hide)
            e.insert(0, value)
            e.pack(fill="x", ipady=px(7), pady=(px(3), px(12)))
            fields.append(e)
        say = label(page, message, color=RED, wraplength=px(540))

        def go(*_):
            b.config(state="disabled", text="Connexion…")
            say["text"] = ""
            url, user, password = (e.get() for e in fields)
            s = work.Server(url)
            away(lambda: s.sign_in(user.strip(), password), lambda me: (save(s), state.update(server=s), lists()) if me.get("admin") else no("Ce compte n'est pas administrateur : il faut le compte administrateur de Sillon"), no,
                 lambda n: b.winfo_exists() and b.config(text=f"Connexion… {n} s" if n > 1 else "Connexion…"))

        def no(e):
            b.config(state="normal", text="Se connecter")
            say["text"] = "Utilisateur ou mot de passe incorrect" if str(e) == "401" else f"Le serveur ne répond pas à cette adresse ({e})" if isinstance(e, work.NoServer) else str(e)
        b = button(page, "Se connecter", go)
        b.pack(anchor="w", pady=px(6))
        say.pack(fill="x", before=b)
        fields[2].bind("<Return>", go)

    def lists():
        clear("Quelles playlists analyser ?")
        info = label(page, "Je regarde tes playlists…", color=SOFT, wraplength=px(540))
        info.pack(fill="x", pady=(0, px(10)))

        def no(e):
            if str(e) in ("401", "403"):
                account("Reconnecte-toi, s'il te plaît")
                return
            info["text"] = "Ton serveur Sillon doit d'abord être mis à jour." if str(e) == "404" else f"Le serveur ne donne pas tes playlists ({e})."
            row = tk.Frame(page, bg=BG)
            row.pack(anchor="w")
            button(row, "Réessayer", lists).pack(side="left")
            button(row, "Changer de compte", account, False).pack(side="left", padx=px(10))

        def show(r):
            ps = r["playlists"]
            info["text"] = "Chaque chanson est analysée une seule fois, même si elle est dans plusieurs playlists." if ps else "Il n'y a aucune playlist sur ce compte. Connecte-toi avec le compte que tu utilises sur ton téléphone."
            info["text"] = f"✓ Connecté à {state['server'].url}\n" + info["text"]
            work.log(len(ps), "playlists shown")
            foot = tk.Frame(page, bg=BG)
            foot.pack(side="bottom", fill="x", pady=(px(14), 0))
            box = tk.Frame(page, bg=CARD)
            box.pack(fill="both", expand=True)
            bar = tk.Scrollbar(box)
            bar.pack(side="right", fill="y")
            area = tk.Canvas(box, bg=CARD, highlightthickness=0, yscrollcommand=bar.set)
            area.pack(fill="both", expand=True)
            bar.config(command=area.yview)
            inner = tk.Frame(area, bg=CARD, padx=px(10), pady=px(8))
            area.create_window(0, 0, window=inner, anchor="nw")
            inner.bind("<Configure>", lambda _: area.configure(scrollregion=area.bbox("all")))
            area.bind_all("<MouseWheel>", lambda e: area.winfo_exists() and area.yview_scroll(-e.delta // 120, "units"))
            own = [p for p in ps if not p["smart"]] or ps
            big = max(own, key=lambda p: p["songs"])["id"] if own else None
            picks = []
            for p in ps:
                v = tk.BooleanVar(value=p["id"] == big)
                n, d = p["songs"], p["known"]
                tail = "tout est fait" if d >= n else f"{n} titres" + (f", {d} déjà faits" if d else "")
                tk.Checkbutton(inner, text=f"{p['name']}   ({tail})", variable=v, bg=CARD, fg=TEXT, selectcolor=BG, activebackground=CARD, activeforeground=TEXT,
                               font=font(11), anchor="w", bd=0, highlightthickness=0).pack(fill="x", pady=px(3))
                picks.append((p["id"], v))

            def go():
                ids = [i for i, v in picks if v.get()]
                work.log("Commencer:", len(ids), "ticked")
                if ids:
                    run(ids)
                else:
                    info["text"], info["fg"] = "Coche au moins une playlist d'abord.", RED
            if ps:
                button(foot, "Commencer", go).pack(side="left")
            if auto:   # checks of the build: nobody is there to click
                root.after(6000, go)
            button(foot, "Changer de compte", account, False).pack(side="left", padx=px(10))
        away(lambda: state["server"].call("GET", "/api/mix/playlists", limit=25), show, no,
             lambda n: n > 1 and info.winfo_exists() and info.config(text=f"Je regarde tes playlists… {n} s"))

    def run(ids, only=None):
        w = state["work"] = work.Work(state["server"], ids, only).start()
        clear("Analyse en cours")
        big = label(page, "", 12, SOFT, wraplength=px(550))
        big.pack(fill="x", pady=(0, px(14)))
        bar = ttk.Progressbar(page, style="S.Horizontal.TProgressbar", maximum=1000)
        bar.pack(fill="x")
        count = label(page, "", 13, bold=True)
        count.pack(fill="x", pady=(px(10), px(2)))
        now = label(page, "", 10, SOFT, wraplength=px(550))
        now.pack(fill="x")
        card = tk.Frame(page, bg=CARD, padx=px(16), pady=px(12))
        card.pack(fill="x", pady=px(18))
        lines = {}
        for name in ("Temps par chanson", "Temps restant", "Temps passé", "Place utilisée", "Matériel"):
            row = tk.Frame(card, bg=CARD)
            row.pack(fill="x", pady=px(3))
            label(row, name, 11, SOFT).pack(side="left")
            lines[name] = label(row, "…", 11, bold=True)
            lines[name].pack(side="right")
        note = label(page, "", 10, SOFT, wraplength=px(550))
        note.pack(fill="x")
        foot = tk.Frame(page, bg=BG)
        foot.pack(side="bottom", fill="x")

        def pause():
            w.stop()
            b.config(state="disabled", text="J'arrête après cette chanson…")
        b = button(foot, "Pause", pause, False)
        b.pack(side="left")

        def tick():
            if not bar.winfo_exists():
                return
            n = w.done + len(w.failed)
            bar["value"] = 1000 * n / max(1, w.total)
            big["text"] = w.waiting or (w.message if w.phase in ("start", "error") else "Tu peux continuer à utiliser ton PC. Ne le mets pas en veille.")
            big["fg"] = RED if w.waiting or w.phase == "error" else SOFT
            if w.total:
                count["text"] = f"{w.done} sur {w.total} chansons"
            now["text"] = w.now
            if w.per_song:
                lines["Temps par chanson"]["text"] = f"{w.per_song:.0f} s" if w.per_song >= 10 else f"{w.per_song:.1f} s".replace(".", ",")
            if w.left is not None and w.done >= 3:
                lines["Temps restant"]["text"] = "environ " + span(w.left)
            elif w.phase == "work":
                lines["Temps restant"]["text"] = "après 3 chansons"
            if w.began:
                lines["Temps passé"]["text"] = span(time.time() - w.began)
            lines["Place utilisée"]["text"] = f"{w.sent / 1e9:.2f} Go".replace(".", ",") if w.sent > 1e8 else f"{w.sent / 1e6:.0f} Mo"
            lines["Matériel"]["text"] = {"gpu": "carte graphique", "cpu": "processeur"}.get(w.device, "…")
            note["text"] = w.bench + (f"\n{len(w.failed)} chanson(s) illisible(s), notées dans le journal" if w.failed else "")
            if w.thread.is_alive():
                root.after(400, tick)
                return
            title = {"end": "C'est fini !", "stopped": "En pause", "error": "Arrêté"}[w.phase]
            page.winfo_children()[0]["text"] = title
            if w.phase != "error":
                big["text"] = ("Tout était déjà analysé." if not w.total else "Tout est sur ton serveur.") if w.phase == "end" else "Ce qui est fait est gardé : ça reprendra au même endroit."
            b.config(state="normal", text="Fermer" if w.phase == "end" else "Reprendre", command=root.destroy if w.phase == "end" else lambda: run(ids))
            button(foot, "Mes playlists", lists, False).pack(side="left", padx=px(10))
        tick()

    def leave():
        w = state["work"]
        if w:
            w.stop()
        root.destroy()
        os._exit(0)   # what is being listened to is simply done again next time
    root.protocol("WM_DELETE_WINDOW", leave)
    known = saved()
    work.log("opened, screen", root.winfo_screenwidth(), root.winfo_screenheight(), "scale", round(k, 2))
    if known:
        state["server"] = work.Server(*known)
        lists()
    else:
        account()
    root.mainloop()


def check(url, user, password, name, only=None, device=None):
    """Without the window: everything a person would do, and what came out of it."""
    s = work.Server(url)
    s.sign_in(user, password)
    ps = s.call("GET", "/api/mix/playlists")["playlists"]
    w = work.Work(s, [p["id"] for p in ps if p["name"] == name], only).start()
    last = ""
    while w.thread.is_alive():
        line = f"{w.phase} {w.message if w.phase == 'start' else ''} {w.done}/{w.total} {w.now} {w.waiting}"
        if line != last:
            print(line, flush=True)
            last = line
        time.sleep(0.3)
    print("RESULT", json.dumps(dict(phase=w.phase, message=w.message, done=w.done, failed=w.failed, total=w.total, device=w.device, bench=w.bench,
                                    per_song=w.per_song, MB=round(w.sent / 1e6, 1))), flush=True)
    return 0 if w.phase == "end" and not w.failed and w.done == w.total else 1


if __name__ == "__main__":
    multiprocessing.freeze_support()
    if len(sys.argv) > 5 and sys.argv[1] == "--test":
        if sys.stdout is None:   # a program with a window has no console
            sys.stdout = sys.stderr = open(os.path.join(os.getcwd(), "test.txt"), "w", encoding="utf8", buffering=1)
        sys.exit(check(*sys.argv[2:6]))
    window("--auto" in sys.argv)
