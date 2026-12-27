"""What must be known of ONE song so that a phone can mix it with any other: tempo, beats and bars, key, loudness, who
sings when, and the start of the song without its singer. Made once per song (by the Windows tool in windows/Analyse),
kept by the server.

Everything is in seconds of the song itself. "start" and "end" describe the only two places where a song is mixed.
"""
import os
import subprocess

import numpy as np

import sillon_dj as d

REVISION = 1
START, END = 70.0, 80.0   # seconds listened to at both ends
INTRO = 60.0              # seconds kept without the singer
SHORT = 45.0              # shorter songs are not worth taking apart
_quiet = {"creationflags": 0x08000000} if os.name == "nt" else {}   # no black window


def load(source, start=0.0, length=None, headers=""):
    cmd = ["ffmpeg", "-v", "error", "-nostdin"]
    if source.startswith("http"):
        cmd += ["-headers", headers, "-rw_timeout", "30000000", "-reconnect", "1", "-reconnect_on_network_error", "1", "-reconnect_delay_max", "20"]
    cmd += ["-ss", f"{max(0.0, start):.6f}"] + (["-t", f"{length:.6f}"] if length else [])
    cmd += ["-i", source, "-map", "0:a:0", "-f", "f32le", "-ac", "2", "-ar", str(d.SR), "pipe:1"]
    r = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL, **_quiet)
    x = np.frombuffer(r.stdout[: len(r.stdout) // 8 * 8], np.float32).reshape(-1, 2).T.copy()
    # A file cut in the middle would be described wrongly for ever
    if r.returncode or x.shape[1] < d.SR:
        raise RuntimeError("cannot be read: " + r.stderr.decode("utf8", "replace").strip()[-200:])
    return x


def flac(x):
    r = subprocess.run(["ffmpeg", "-v", "error", "-f", "f32le", "-ar", str(d.SR), "-ac", "2", "-i", "pipe:0", "-c:a", "flac",
                        "-sample_fmt", "s16", "-compression_level", "8", "-f", "flac", "pipe:1"],
                       input=np.clip(x, -1, 1).T.astype(np.float32).tobytes(), capture_output=True, **_quiet)
    if r.returncode:
        raise RuntimeError("cannot be written: " + r.stderr.decode("utf8", "replace")[-200:])
    return r.stdout


def listen(source, duration, headers=""):
    """The two ends of the song and their beats, before they are taken apart."""
    t0 = max(0.0, duration - END)
    b = load(source, 0.0, min(START, duration), headers)
    a = load(source, t0, None, headers)
    if a.shape[1] < (duration - t0) * d.SR - 3 * d.SR or b.shape[1] < (min(START, duration) - 3) * d.SR:
        raise RuntimeError("only a part of the file was received")
    first, _ = d.sound_bounds(b)
    _, last = d.sound_bounds(a)
    gb, ga = d.find_beat(b[:, first:]), d.find_beat(a[:, :last])
    if gb:
        gb.shift = first / d.SR
    return dict(duration=duration, t0=t0, a=a, b=b, first=first, last=last, ga=ga, gb=gb)


def short(h):
    return h["duration"] < SHORT


def _r(v, n=3):
    return [round(float(x), n) for x in v]


def _parts(stems, x):
    p = d.Parts.__new__(d.Parts)
    p.start, p.stems, p.lines = 0, stems, d.sung(stems[d.VOICE], x)
    return p


def _describe(x, t0, begin, end, g, parts):
    n = d.SR
    m = x.shape[1] // n
    sec = 10 * np.log10((x[:, : m * n].reshape(2, m, n) ** 2).mean(axis=(0, 2)) + 1e-9)
    out = {"from": round(t0, 3), "first": round(t0 + begin, 3), "last": round(t0 + end, 3), "level": round(float(d.level(x)), 1),
           "seconds": [round(float(v)) for v in sec], "key": _r(d.key_of(x[:, int(begin * n): int(end * n)]), 3)}
    if parts:
        out["sung"] = [_r((t0 + s, t0 + e), 2) for s, e in parts.lines]
    if g is None or g.steady < d.MIN_STEADY:
        return out
    k0, k1 = g.bar_at(begin), g.bar_at(end + 0.03, -1)
    if k1 - k0 < 16:
        return out
    # The first of every four beats is the first of a bar
    out.update(bpm=round(float(g.bpm), 2), steady=round(float(g.steady), 2), beats=_r(t0 + g.time(np.arange(k0, k1 + 1)), 4))
    if parts:
        b = d.Bars(x[:, : int(end * n)], g, begin, parts)
        out["bars"] = {"level": _r(10 * np.log10(b.power + 1e-9), 1), "drums": _r(b.each[:, 0], 2), "bass": _r(b.each[:, 1], 2),
                       "other": _r(b.each[:, 2], 2), "full": _r(b.full, 3), "solid": int(b.solid - b.first) // 4,
                       "chroma": [_r(c / (np.linalg.norm(c) + 1e-9), 2) for c in b.chroma]}
    return out


def describe(h, stems_b=None, stems_a=None):
    """(what is known of the song, its start without the singer as FLAC or None)"""
    pb = pa = None
    if stems_b is not None:
        pb, pa = _parts(stems_b, h["b"]), _parts(stems_a, h["a"])
    info = {"v": REVISION, "duration": round(h["duration"], 3), "voices": pb is not None,
            "start": _describe(h["b"], 0.0, h["first"] / d.SR, h["b"].shape[1] / d.SR, h["gb"], pb),
            "end": _describe(h["a"], h["t0"], 0.0, h["last"] / d.SR, h["ga"], pa)}
    intro = None
    if pb and any(s < INTRO for s, _ in pb.lines):   # else nobody sings at the start: the song itself does the job
        n = int(INTRO * d.SR)
        intro = flac(h["b"][:, :n] - stems_b[d.VOICE][:, :n])
    info["intro"] = intro is not None
    return info, intro
