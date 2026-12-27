#!/usr/bin/env python3
"""Sillon DJ: the transition between two songs, the way a DJ (or Apple's AutoMix) does it.

    sillon_dj.py render A B OUT.flac     -> writes the transition, prints its description as JSON

The transition replaces the end of A from "aOut" and the start of B up to "bIn" (seconds). Its first and last
samples are the songs' own, so the joins cannot be heard. numpy, scipy, ffmpeg and rubberband are needed; with
Demucs (torch) and its model, the voices are taken apart from the instruments and never sing over each other.
"""
import json
import math
import os
import subprocess
import sys
import tempfile
import time
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import scipy.signal as sg

SR = 44100
REVISION = 13        # a few millionths of a second in "length": the phones tell a mix made again from the copy they kept
WINDOW = 110.0       # seconds looked at: the end of A, the start of B
JOIN = 0.03          # crossfade into the untouched songs at both ends
MAX_GLIDE = 1.30     # largest tempo change glided through (after half / double time)
MIN_STEADY = 0.7     # share of the excerpt where the beat must be found to be followed
CLEAR = 2.75         # how sharply the hits gather on the beat (random notes: about 1.7)
MIN_SHARP = 2.2      # under this, no beat at all
MIN_OVER = 1.5       # a bending beat must be this much better than the same hits in disorder
MAX_CUT = 32.0       # seconds of A that may go unheard (up to twice that when it ends nearly silent)
MAX_INTRO = 32.0     # seconds of B's opening at most that are skipped
SPLIT_A = 88.0       # seconds taken apart at the end of A...
SPLIT_B = 72.0       # ...and at the start of B
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(os.path.join(HERE, "lib"))   # torch and demucs in Sillon's image
MODEL = os.environ.get("SILLON_DJ_MODEL") or os.path.join(HERE, "model")
MODEL_NAME = "955717e8"  # htdemucs
NEEDED_MB = 2300     # memory that must be free to take songs apart


# ---------------------------------------------------------------- audio files

def probe(path):
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "format=duration",
                          "-of", "csv=p=0", path], capture_output=True, text=True, check=True).stdout
    return float(out.strip().splitlines()[0])


def decode(path, start=0.0, length=None):
    cmd = ["ffmpeg", "-v", "error", "-nostdin", "-ss", f"{max(0, start):.6f}"]
    if length is not None:
        cmd += ["-t", f"{length:.6f}"]
    cmd += ["-i", path, "-map", "0:a:0", "-f", "f32le", "-ac", "2", "-ar", str(SR), "pipe:1"]
    raw = subprocess.run(cmd, capture_output=True, check=True).stdout
    return np.frombuffer(raw, dtype=np.float32).reshape(-1, 2).T.copy()


def encode(x, path, codec):
    subprocess.run(["ffmpeg", "-v", "error", "-nostdin", "-y", "-f", "f32le", "-ar", str(SR), "-ac", "2", "-i", "pipe:0", *codec, path],
                   input=np.ascontiguousarray(x.T).astype(np.float32).tobytes(), check=True)


def sound_bounds(x):
    """First and last sample that can be heard (silence at the ends of files is not music)."""
    n = 2048
    m = x.shape[1] // n
    if m == 0:
        return 0, x.shape[1]
    rms = np.sqrt((x[:, :m * n].reshape(2, m, n) ** 2).mean(axis=(0, 2)))
    loud = np.flatnonzero(rms > max(1e-4, rms.max() * 0.006))
    return (0, x.shape[1]) if len(loud) == 0 else (int(loud[0] * n), int((loud[-1] + 1) * n))


# ---------------------------------------------------------------- listening

def attacks(mono, hop, fmin=0.0, fmax=11000.0, n_fft=2048):
    """How much new sound appears at each step (spectral flux on a log scale)."""
    pad = np.pad(mono, (n_fft // 2, n_fft // 2))
    count = 1 + (len(pad) - n_fft) // hop
    win = np.hanning(n_fft).astype(np.float32)
    freqs = np.fft.rfftfreq(n_fft, 1 / SR)
    edges = np.unique(np.searchsorted(freqs, np.geomspace(max(fmin, 30), fmax, 41)))
    env = np.zeros(count, dtype=np.float32)
    last = None
    lag = max(1, round(0.010 * SR / hop))  # compared with 10 ms before
    for s in range(0, count, 2048):
        idx = np.arange(s, min(count, s + 2048))
        fr = np.lib.stride_tricks.sliding_window_view(pad, n_fft)[idx * hop] * win
        p = np.abs(np.fft.rfft(fr, axis=1)) ** 2
        c = np.concatenate([np.zeros((len(idx), 1)), np.cumsum(p, axis=1)], axis=1)
        band = np.log10(1e-4 + (c[:, edges[1:]] - c[:, edges[:-1]]) / np.diff(edges))
        if last is None:
            last = band[:1].repeat(lag, 0)
        lagged = np.concatenate([last, band])[:len(idx)]
        env[idx] = np.maximum(0, band - lagged).mean(axis=1)
        last = np.concatenate([last, band])[-lag:]
    return env


def chroma(seg):
    n = 8192
    if seg.shape[-1] < n:
        return np.zeros(12)
    f, _, z = sg.stft(seg, SR, nperseg=n, noverlap=n // 2, boundary=None)
    p = np.abs(z).mean(axis=1)
    ok = (f > 60) & (f < 2000)
    cls = np.round(12 * np.log2(f[ok] / 440.0) + 69).astype(int) % 12
    c = np.bincount(cls, weights=p[ok], minlength=12)
    return c / (np.linalg.norm(c) + 1e-9)


class Grid:
    """The beats of an excerpt. A band is never a clock: `drift` follows how far it is from an even beat."""

    def __init__(self, period, phase, steady, at, drift):
        self.period, self.phase, self.steady, self.at, self.drift = period, phase, steady, at, drift
        self.down = 0       # beat k opens a bar when (k - down) % 4 == 0
        self.shift = 0.0    # seconds added when the excerpt starts later in the song

    @property
    def bpm(self):
        return 60.0 / self.period

    def time(self, k):
        t = self.phase + np.asarray(k, dtype=float) * self.period
        return t + np.interp(t, self.at, self.drift) + self.shift

    def index(self, t):
        t = t - self.shift
        return (t - self.phase - float(np.interp(t, self.at, self.drift))) / self.period

    def index_all(self, t):
        return (t - self.shift - self.phase - np.interp(t - self.shift, self.at, self.drift)) / self.period

    def bar_at(self, t, side=1):
        """Number of the first beat of a bar just after t (side 1) or just before it (side -1)."""
        k = self.index(t)
        k = math.ceil(k - 0.02) if side > 0 else math.floor(k + 0.02)
        while (k - self.down) % 4:
            k += side
        return k


_SMOOTH = np.hanning(9) / np.hanning(9).sum()


def folded(env, t, period, bins=120):
    """All the beats laid on one another: how much is played at each moment of the beat."""
    b = ((t / period) % 1 * bins).astype(int) % bins
    f = np.bincount(b, weights=env, minlength=bins) / np.maximum(1, np.bincount(b, minlength=bins))
    return np.convolve(np.concatenate([f[-4:], f, f[:4]]), _SMOOTH, mode="valid")


def find_beat(x):
    """Tempo, beats and bars; None when nothing is long enough. `steady` (0..1) says how far it can be trusted."""
    mono = x.mean(axis=0)
    if len(mono) < 15 * SR:
        return None
    hop = 128
    fps = SR / hop
    low, full = attacks(mono, hop, 30, 200), attacks(mono, hop)
    if full.max() <= 0:
        return None

    def even(e):  # every moment of the song counts the same, loud or not
        w = int(fps * 4)
        m = np.convolve(e, np.ones(w) / w, "same")
        return np.minimum(e / (m + 0.15 * e.mean() + 1e-9), 12)

    env = even(low) + even(full)
    t = np.arange(len(env)) / fps

    # First guesses: the delays at which the music looks like itself, leaning towards usual tempos
    c = env[: len(env) // 4 * 4].reshape(-1, 4).mean(axis=1)
    f = np.fft.rfft(c - c.mean(), 2 * len(c))
    ac = np.fft.irfft(np.abs(f) ** 2)[:len(c)]
    k = np.arange(len(ac))
    bpms = np.arange(66, 180, 0.25)
    lags = fps / 4 * 60 / bpms
    look = sum(g * np.interp(m * lags, k, ac) for m, g in ((1, 1), (2, 0.8), (4, 0.8), (3, 0.3), (8, 0.4)))
    prior = np.exp(-0.5 * (np.log2(bpms / 115) / 0.75) ** 2)
    look = np.maximum(look, 0) * prior
    if look.max() <= 0:
        return None
    guesses = []
    for i in np.argsort(look)[::-1]:
        if all(abs(bpms[i] / g - 1) > 0.05 for g in guesses):
            guesses.append(float(bpms[i]))
        if len(guesses) == 4:
            break
    found = []
    for g in guesses:
        # Over 15 s the tempo hardly moves: every part of the song votes for the exact tempo around the guess
        n = int(15 * fps)
        parts = [slice(s, s + n) for s in range(0, len(env) - n + 1, n)]
        coarse = g * np.linspace(0.965, 1.035, 71)
        votes = [sum(np.ptp(folded(env[p][::2], t[p][::2], 60 / q)) for p in parts) for q in coarse]
        found.append(track(env, t, 60 / coarse[int(np.argmax(votes))]))
    if max(g.sharp for g in found) < CLEAR:
        # No fixed tempo holds: a band speeding up and slowing down, followed beat by beat
        for g in list(guesses):
            e = elastic(env, t, 60 / g)
            e.over = e.gain / max(1e-9, elastic(shuffled(env, fps), t, 60 / g).gain)
            if e.over < MIN_OVER:
                e.steady = 0.0
            found.append(e)
        guesses = guesses * 2
    best = max(range(len(found)), key=lambda i: found[i].steady * found[i].sharp ** 2 * look[np.argmin(abs(bpms - guesses[i]))] ** 0.35)
    grid = found[best]
    # On the beat or between two beats? The kick and the bass say: hi-hats and guitars often play the off-beat louder
    pos = (grid.index_all(t) % 1 * 24).astype(int) % 24
    bass = np.bincount(pos, weights=even(low), minlength=24) / np.maximum(1, np.bincount(pos, minlength=24))
    near = lambda i: bass[[(i - 1) % 24, i, i + 1]].max()
    if near(12) > near(0) * 1.3:
        grid.phase += grid.period / 2
    if grid.sharp < MIN_SHARP:
        grid.steady = 0.0
    find_bars(mono, grid)
    return grid


def track(env, t, period, size=10.0, step=2.5):
    """Follows the beat from one end to the other in overlapping parts, letting it drift a little."""
    end = t[-1]
    starts = np.arange(0, max(0.1, end - size + 0.01), step)
    for _ in range(2):
        rows = []
        for s in starts:
            sel = slice(int(np.searchsorted(t, s)), int(np.searchsorted(t, s + size)))
            f = folded(env[sel], t[sel], period)
            rows.append((f - f.mean()) / (f.std() + 1e-9))
        rows = np.array(rows)
        bins = rows.shape[1]
        # The path through the parts which stays on the hits without jumping (Viterbi, on a circle)
        move = 3
        cost = np.array([0.35 * abs(d) for d in range(-move, move + 1)])
        acc, back = rows[0].copy(), []
        for r in rows[1:]:
            opts = np.stack([np.roll(acc, d) - cost[d + move] for d in range(-move, move + 1)])
            b = np.argmax(opts, axis=0)
            back.append(b - move)
            acc = opts[b, np.arange(bins)] + r
        path = [int(np.argmax(acc))]
        for b in reversed(back):
            path.append(path[-1] - int(b[path[-1] % bins]))
        path = np.array(path[::-1])
        val = rows[np.arange(len(rows)), path % bins]
        # finer than the bins: centre of the peak
        fine = []
        for r, p in zip(rows, path):
            w = np.maximum(0, r[(p + np.arange(-3, 4)) % bins])
            fine.append(p + 0.5 + float((w * np.arange(-3, 4)).sum() / (w.sum() + 1e-9)))
        off = np.array(fine) / bins * period
        mid = starts + size / 2
        slope, base = np.polyfit(mid, off, 1) if len(mid) > 2 else (0.0, float(off.mean()))
        if abs(slope) < 2e-5 or _ == 1:
            break
        period *= 1 + slope   # the tempo was a hair off: once more with the right one
    line = base + slope * mid
    dev = off - line
    if len(dev) >= 5:
        dev = sg.medfilt(np.pad(dev, 2, mode="edge"), 5)[2:-2]
        dev = np.convolve(np.pad(dev, 1, mode="edge"), [0.25, 0.5, 0.25], "valid")
    # A part agrees when its strongest moment is the beat followed (or, for a syncopated bar, nearly as strong)
    top = rows.max(axis=1)
    g = Grid(period, float(base), float(np.mean(val > 0.6 * top)), mid, dev + slope * mid)
    g.sharp = float(np.mean(val))
    return g


def elastic(env, t, period):
    """The chain of hits that goes best with the tempo while letting it bend (dynamic programming)."""
    step = 2
    e = env[: len(env) // step * step].reshape(-1, step).mean(axis=1)
    fps = 1 / (t[step] - t[0])
    e = np.convolve(e, np.hanning(7) / np.hanning(7).sum(), "same")
    e = (e - e.mean()) / (e.std() + 1e-9)
    for _ in range(2):
        p = period * fps
        d = np.arange(int(p * 0.75), int(p * 1.33) + 1)
        cost = 700 * np.log(d / p) ** 2
        acc, back = e.copy(), np.full(len(e), -1)
        for i in range(d[-1], len(e)):
            c = acc[i - d] - cost
            j = int(np.argmax(c))
            acc[i] += c[j]
            back[i] = i - d[j]
        i = len(e) - int(p) + int(np.argmax(acc[-int(p):]))
        beats = []
        while i >= 0:
            beats.append(i)
            i = back[i]
        beats = (np.array(beats[::-1]) + 0.5) * step * (t[1] - t[0])
        k = np.arange(len(beats))
        slope, base = np.polyfit(k, beats, 1)
        if abs(slope / period - 1) < 0.01:
            break
        period = slope
    dev = beats - (base + slope * k)
    w = min(11, len(dev) // 2 * 2 - 1)
    raw, dev = dev, sg.savgol_filter(dev, w, 2)
    g = Grid(float(slope), float(base), 0.0, base + slope * k, dev)
    # How well the hits gather on these beats
    pos = (g.index_all(t) % 1 * 120).astype(int) % 120
    val, top = [], []
    for s in np.arange(0, max(0.1, t[-1] - 10), 2.5):
        q = slice(int(np.searchsorted(t, s)), int(np.searchsorted(t, s + 10)))
        f = np.bincount(pos[q], weights=env[q], minlength=120) / np.maximum(1, np.bincount(pos[q], minlength=120))
        f = np.convolve(np.concatenate([f[-4:], f, f[:4]]), _SMOOTH, mode="valid")
        f = (f - f.mean()) / (f.std() + 1e-9)
        val.append(f[[-2, -1, 0, 1, 2]].max())
        top.append(f.max())
    g.steady, g.sharp = float(np.mean(np.array(val) > 0.6 * np.array(top))), float(np.mean(val))
    g.gain = float(acc.max() / len(beats))
    return g


def shuffled(env, fps):
    """The same hits in disorder: what a chain of hits is worth when there is no beat at all."""
    r = np.random.default_rng(1)
    cuts = np.cumsum(r.uniform(0.09, 0.4, int(len(env) / fps / 0.2)) * fps).astype(int)
    parts = np.split(env, cuts[cuts < len(env)])
    return np.concatenate([parts[i] for i in r.permutation(len(parts))])


def find_bars(mono, g):
    """The beat (of 4) where chords change and the kick is strongest."""
    first = math.ceil(g.index(0.0) + 0.01)
    last = math.floor(g.index(len(mono) / SR)) - 1
    ks = np.arange(first, last)
    if len(ks) < 12:
        return
    at = g.time(ks)
    lowenv = attacks(mono, 256, 30, 160)
    n = int(g.period * SR)
    ch = np.array([chroma_fast(mono[int(a * SR): int(a * SR) + n]) for a in at])
    kick = np.array([lowenv[max(0, int(a * SR / 256) - 3): int(a * SR / 256) + 6].max(initial=0) for a in at])
    kick = kick / (kick.max() + 1e-9)
    s = np.zeros(4)
    for i in range(2, len(ks) - 1):
        s[ks[i] % 4] += float(np.linalg.norm(ch[i:i + 2].mean(0) - ch[i - 2:i].mean(0))) + 0.35 * kick[i]
    g.down = int(np.argmax(s))


def chroma_fast(seg):
    if len(seg) < 2048:
        return np.zeros(12)
    p = np.abs(np.fft.rfft(seg * np.hanning(len(seg)), 16384 * 2))
    f = np.fft.rfftfreq(16384 * 2, 1 / SR)
    ok = (f > 80) & (f < 1500)
    c = np.bincount(np.round(12 * np.log2(f[ok] / 440.0) + 69).astype(int) % 12, weights=p[ok], minlength=12)
    return c / (np.linalg.norm(c) + 1e-9)


_MAJOR = np.array([6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88])
_MINOR = np.array([6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17])
_NAMES = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]


def key_of(x):
    c = chroma(x.mean(axis=0))
    if c.std() == 0:
        return 0, False
    return max(((r, m) for r in range(12) for m in (False, True)),
               key=lambda k: float(np.corrcoef(c, np.roll(_MINOR if k[1] else _MAJOR, k[0]))[0, 1]))


def keys_agree(a, b):
    """Neighbours on the circle of fifths, or relative major / minor."""
    pos = lambda k: ((k[0] + (3 if k[1] else 0)) * 7) % 12
    d = (pos(a) - pos(b)) % 12
    return d in (0, 1, 11) if a[1] == b[1] else d == 0


def level(x):
    """Loudness in dB of the loud parts, bass counting less (as the ear does)."""
    y = sg.sosfilt(sg.butter(2, 120, "highpass", fs=SR, output="sos"), x, axis=1)
    m = y.shape[1] // 4410
    if m < 4:
        return -20.0
    r = (y[:, :m * 4410].reshape(2, m, 4410) ** 2).mean(axis=(0, 2))
    return float(10 * np.log10(np.mean(np.sort(r)[m // 2:]) + 1e-9))


def phrases(x, grid, bars=4):
    """(first beat, start, end, level, change of harmony) of every group of `bars` bars."""
    out, prev = [], None
    k = grid.bar_at(0.0)
    end = x.shape[1] / SR + 0.05
    while grid.time(k + bars * 4) <= end:
        t0, t1 = float(grid.time(k)), float(grid.time(k + bars * 4))
        seg = x[:, max(0, int(t0 * SR)): int(t1 * SR)]
        c = chroma(seg.mean(axis=0))
        out.append((k, t0, t1, float(10 * np.log10((seg ** 2).mean() + 1e-9)), 0.0 if prev is None else float(np.linalg.norm(c - prev))))
        prev = c
        k += bars * 4
    return out


# ---------------------------------------------------------------- voices

DRUMS, BASS, OTHER, VOICE = range(4)
_model = None


def free_mb():
    try:
        with open("/proc/meminfo") as f:
            return next(int(l.split()[1]) // 1024 for l in f if l.startswith("MemAvailable"))
    except (OSError, StopIteration):
        return 10 ** 6


_told = -1


def tell(percent):
    """How far the work is, for the server (a line "@42" on stderr); never goes back."""
    global _told
    if int(percent) > _told:
        _told = int(percent)
        print(f"@{_told}", file=sys.stderr, flush=True)


def separate(x, begin=0, end=0):
    """The song in four: drums, bass, other instruments, voice (they add up to the song exactly).
    begin, end: the percents of the whole work this stands for."""
    global _model
    import pathlib
    if not any(f.startswith(MODEL_NAME) for f in (os.listdir(MODEL) if os.path.isdir(MODEL) else ())):
        raise FileNotFoundError("no model")
    if _model is None and free_mb() < NEEDED_MB:
        raise MemoryError(f"only {free_mb()} MB free")
    import torch
    from demucs.apply import apply_model
    from demucs.pretrained import get_model
    if _model is None:
        torch.set_num_threads(int(os.environ.get("SILLON_DJ_THREADS") or max(2, (os.cpu_count() or 2) - 1)))
        _model = get_model(MODEL_NAME, repo=pathlib.Path(MODEL))
        if list(_model.sources) != ["drums", "bass", "other", "vocals"]:
            raise RuntimeError("unexpected model")
    w = torch.from_numpy(np.ascontiguousarray(x))
    mean, std = float(x.mean()), float(x.mean(axis=0).std()) + 1e-8
    stride = 0.85 * float(_model.segment if hasattr(_model, "segment") else _model.models[0].segment) * SR

    def step(d):
        if end and d.get("state") == "end":
            tell(begin + (end - begin) * min(1.0, (d.get("segment_offset", 0) + stride) / x.shape[1]))

    with torch.inference_mode():
        y = apply_model(_model, ((w - mean) / std)[None], shifts=0, overlap=0.15, callback=step)[0]
    y = y.numpy().astype(np.float32) * std
    if not np.isfinite(y).all():
        raise RuntimeError("bad separation")
    y[OTHER] += x - y.sum(axis=0)
    return y


def kept(x):
    """Tests: what was taken apart once is not taken apart again."""
    import hashlib
    p = os.path.join(os.environ["SILLON_DJ_KEEP"], hashlib.sha1(x.tobytes()).hexdigest()[:16] + ".npy")
    if not os.path.exists(p):
        np.save(p, separate(x).astype(np.float16))
    return np.load(p).astype(np.float32)


STORED = 1   # to change when a separation would come out different


def store(path, y):
    """Drums, bass and voice in one file of six channels (the other instruments are what is left of the song).
    Middle and sides, 13 bits: half the size, and what is lost, 78 dB down, goes to the other instruments: the sum stays exact."""
    z = y[[DRUMS, BASS, VOICE]]
    gain = max(1.0, float(np.abs(z).max()) * 1.001)
    z = np.stack([z[:, 0] + z[:, 1], z[:, 0] - z[:, 1]], axis=1).reshape(6, -1).T / (2 * gain)
    z = (np.clip(np.round(z * 4096), -4096, 4095) * 8).astype("<i2")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = f"{path}.{os.getpid()}.tmp"
    try:
        subprocess.run(["ffmpeg", "-v", "error", "-nostdin", "-y", "-f", "s16le", "-ar", str(SR), "-ac", "6", "-i", "pipe:0", "-c:a", "flac",
                        "-compression_level", "8", "-metadata", f"comment=sillon {STORED} {y.shape[2]} {gain:.6f}", "-f", "flac", tmp],
                       input=z.tobytes(), check=True, capture_output=True)
        os.chmod(tmp, 0o644)
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)


def stored(path, x):
    """What store() kept of this very excerpt, or None."""
    if not os.path.exists(path):
        return None
    try:
        tag = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format_tags=comment", "-of", "csv=p=0", path],
                             capture_output=True, text=True, check=True).stdout.split()
        if tag[:3] != ["sillon", str(STORED), str(x.shape[1])]:
            return None
        raw = subprocess.run(["ffmpeg", "-v", "error", "-nostdin", "-i", path, "-f", "f32le", "pipe:1"], capture_output=True, check=True).stdout
        z = np.frombuffer(raw, np.float32).reshape(-1, 6).T.reshape(3, 2, -1) * float(tag[3])
        z = np.stack([z[:, 0] + z[:, 1], z[:, 0] - z[:, 1]], axis=1)
        if z.shape[2] != x.shape[1]:
            return None
        y = np.empty((4, *x.shape), np.float32)
        y[[DRUMS, BASS, VOICE]] = z
        y[OTHER] = x - z.sum(axis=0)
        os.utime(path)
        return y
    except (OSError, ValueError, IndexError, subprocess.CalledProcessError):
        return None   # damaged: made again


class Parts:
    """The four parts of an excerpt, and the moments when somebody sings."""

    def __init__(self, x, start, length, begin=0, end=0, path=""):
        self.start = max(0, int(start * SR))
        x = x[:, self.start: self.start + int(length * SR)]
        self.known = True
        self.stems = stored(path, x) if path else None
        if self.stems is None:
            self.known = False
            self.stems = kept(x) if os.environ.get("SILLON_DJ_KEEP") else separate(x, begin, end)
            if path:
                try:
                    store(path, self.stems)
                except (OSError, subprocess.CalledProcessError) as e:   # disk full...: the mix is made all the same
                    print("not kept:", e, file=sys.stderr)
        tell(end)
        self.lines = [(a + self.start / SR, b + self.start / SR) for a, b in sung(self.stems[VOICE], x)]

    def cut(self, which, i, j):
        """Samples i to j of the song, silent where nothing was taken apart."""
        y = np.zeros((2, max(0, j - i)), dtype=np.float32)
        a, b = max(i, self.start), min(j, self.start + self.stems.shape[2])
        if b > a:
            y[:, a - i: b - i] = self.stems[which][:, a - self.start: b - self.start]
        return y

    def sings(self, a, b):
        """Seconds sung between two moments."""
        return sum(max(0.0, min(b, e) - max(a, s)) for s, e in self.lines)

    def inside(self, t):
        return any(s + 0.02 < t < e - 0.02 for s, e in self.lines)

    def pause(self, t):
        """How good a place it is to stop or start singing: 0 between two sentences, 8 in the middle of a word."""
        if self.inside(t):
            return 8.0
        last = max((e for s, e in self.lines if e <= t + 0.03), default=-99.0)
        then = min((s for s, e in self.lines if s >= t - 0.03), default=1e9)
        return float(np.interp(then - last, [0.1, 0.25, 0.5, 0.9], [4, 2.5, 0.8, 0]))


def sung(voice, x):
    """(start, end) of every line sung, in seconds. What the separation leaves in an instrumental is not a voice."""
    hop = 441
    n = voice.shape[1] // hop
    if n < 100:
        return []
    db = lambda y: 10 * np.log10(np.convolve((y[:, :n * hop].reshape(2, n, hop) ** 2).mean(axis=(0, 2)), np.ones(5) / 5, "same") + 1e-10)
    # Under 150 Hz it is a kick or a bass left over
    v, m = db(sg.sosfilt(sg.butter(2, 150, "highpass", fs=SR, output="sos"), voice, axis=1)), db(x)
    lead, loud = np.percentile(v, 97), np.percentile(m, 90)
    if lead < loud - 20:
        return []
    on = (v > lead - 21) & (v > loud - 32)
    lines = []
    edge = np.flatnonzero(np.diff(np.concatenate([[0], on.astype(int), [0]])))
    for a, b in zip(edge[::2], edge[1::2]):
        if lines and a - lines[-1][1] < 12:   # between two syllables
            lines[-1][1] = b
        else:
            lines.append([a, b])
    lines = [l for l in lines if l[1] - l[0] > 18]
    # A little room for the first consonant and for the end of the last note, never past the middle of the pause
    out = []
    for i, (a, b) in enumerate(lines):
        before = (a - lines[i - 1][1]) / 200 if i else 9
        after = (lines[i + 1][0] - b) / 200 if i + 1 < len(lines) else 9
        out.append((max(0.0, a / 100 - min(0.06, before)), b / 100 + min(0.15, after)))
    return out


# ---------------------------------------------------------------- mixing

def bend(x, src, dst, n, wd, name):
    """Changes the speed (never the pitch) so that beat src[k] of x falls at dst[k]."""
    a, b, m = (os.path.join(wd, name + e) for e in ("-in.wav", "-out.wav", ".map"))
    encode(x, a, ["-c:a", "pcm_f32le"])
    with open(m, "w") as f:
        f.writelines(f"{round(s * SR)} {round(d * SR)}\n" for s, d in zip(src, dst))
    # The standard engine: the finer one drifts by up to 100 ms when the tempo changes a lot
    subprocess.run(["rubberband", "-q", "-2", "-c", "5", "--timemap", m, "-D", f"{n / SR:.6f}", a, b], check=True, capture_output=True)
    y = decode(b)
    return np.pad(y, ((0, 0), (0, max(0, n - y.shape[1]))))[:, :n]


def bands(x):
    """Bass, middle (voices), treble. They add up to the song exactly."""
    lp = lambda f: sg.sosfiltfilt(sg.butter(3, f, "low", fs=SR, output="sos"), x, axis=1).astype(np.float32)
    low, below = lp(180), lp(3000)
    return low, below - low, x - below


def curve(n, points):
    """Smooth gain through (fraction, gain) points."""
    f = np.linspace(0, 1, n, dtype=np.float32)
    y = np.full(n, points[-1][1], dtype=np.float32)
    y[f < points[0][0]] = points[0][1]
    for (x0, y0), (x1, y1) in zip(points, points[1:]):
        s = (f >= x0) & (f <= x1)
        y[s] = y0 + (y1 - y0) * np.sin((f[s] - x0) / max(1e-9, x1 - x0) * math.pi / 2) ** 2
    return y


def power(g):
    return np.sin(g * math.pi / 2)


def limit(x):
    """Under full scale without crackling: the volume dips smoothly around the peaks, and not at the ends."""
    over = np.maximum(1.0, np.abs(x).max(axis=0) / 0.985)
    if over.max() <= 1.0:
        return x
    w = int(0.004 * SR) | 1
    g = np.minimum(1.0, 1.0 / over)
    from scipy.ndimage import minimum_filter1d, uniform_filter1d
    g = uniform_filter1d(minimum_filter1d(g, 2 * w + 1), w)
    return x * g.astype(np.float32)


def sync_error(x, beats):
    """How far (ms) the hits of a song are from the common beat, measured on the finished sound."""
    hop = 64
    env = attacks(x.mean(axis=0), hop, 30, 200)
    full = attacks(x.mean(axis=0), hop)
    env = env / (env.max() + 1e-9) + full / (full.max() + 1e-9)
    t = np.arange(len(env)) * hop / SR
    k = np.interp(t, beats, np.arange(len(beats)))
    b = (k % 1 * 240).astype(int) % 240
    f = np.bincount(b, weights=env, minlength=240) / np.maximum(1, np.bincount(b, minlength=240))
    f = np.convolve(np.concatenate([f[-4:], f, f[:4]]), _SMOOTH, mode="valid")
    near = np.arange(-30, 31)
    return round(float(near[int(np.argmax(f[near % 240]))]) / 240 * float(np.median(np.diff(beats))) * 1000, 1)


def render(a_path, b_path, wd):
    a_dur, b_dur = probe(a_path), probe(b_path)
    a0 = max(0.0, a_dur - WINDOW)
    a = decode(a_path, a0)
    s, e = sound_bounds(a)
    a = a[:, :e]
    b = decode(b_path, 0, min(WINDOW, b_dur))
    b_first, _ = sound_bounds(b)
    b_first /= SR
    info = {}
    tell(4)

    ga, gb = find_beat(a), find_beat(b[:, int(b_first * SR):])
    if gb:
        gb.shift = b_first
    steady_a, steady_b = (g is not None and g.steady >= MIN_STEADY for g in (ga, gb))
    tell(10)
    if steady_a:
        info["bpmFrom"] = round(ga.bpm, 1)
    if steady_b:
        info["bpmTo"] = round(gb.bpm, 1)
    info["steady"] = [round(g.steady, 2) if g else 0 for g in (ga, gb)]
    if min(a_dur, b_dur) < 45:
        return *fade(a, a0, None, b, b_first, None, info), info
    pa = pb = None
    try:
        t0 = time.time()
        end = a.shape[1] / SR
        keep = os.environ.get
        pa = Parts(a, end - SPLIT_A, SPLIT_A, 12, 48, keep("SILLON_DJ_END", ""))
        pb = Parts(b, b_first, SPLIT_B, 48, 78, keep("SILLON_DJ_START", ""))
        info["known"] = [pa.known, pb.known]
        info["voices"] = "apart"
        info["split_s"] = round(time.time() - t0, 1)
    except (Exception, SystemExit) as e:  # no Demucs here, or not enough memory: the mix without it
        pa = pb = None
        info["voices"] = f"off: {type(e).__name__} {e}"[:200]
    tell(80)
    if steady_a and steady_b:
        # A 70 BPM rap over a 140 BPM track: one beat for two, as a DJ counts it
        mult = min((0.5, 1.0, 2.0), key=lambda m: abs(math.log(gb.period * m / ga.period)))
        ratio = gb.period * mult / ga.period
        if max(ratio, 1 / ratio) <= MAX_GLIDE:
            r = pa and blend(a, a0, ga, pa, b, b_first, gb, pb, mult, wd, info)
            r = r or glide(a, a0, ga, b, b_first, gb, mult, wd, info)
            if r:
                return *r, info
    if steady_a:
        r = echo(a, a0, ga, pa, b, b_first, gb if steady_b else None, pb, info)
        if r:
            return *r, info
    return *fade(a, a0, pa, b, b_first, pb, info), info


def leave_a(a, ga, beats):
    """The beat where A starts to go: a group of bars where the song calms down or changes, near its end."""
    end = a.shape[1] / SR
    ph = phrases(a, ga)
    best = None
    usual = float(np.median([p[3] for p in ph])) if ph else 0
    for i, (k, t, _, lev, change) in enumerate(ph):
        left = end - float(ga.time(k + beats))
        if left < 0 or left > 2 * MAX_CUT:
            continue
        before = ph[i - 1][3] if i else lev
        # Not where the song is nearly silent (a long fade-out, a bare break): B is still faint then, it would leave a hole
        score = 0.8 * min(4, max(-3, before - lev)) + 3 * change - 0.05 * left - 0.2 * max(0, left - MAX_CUT) - 1.2 * max(0, usual - lev - 5)
        if best is None or score > best[0]:
            best = (score, k)
    k = best[1] if best else ga.bar_at(float(ga.time(ga.index(end) - beats)), -1)
    return k if ga.time(k) >= 0 else None


def enter_b(b, gb, b_first, beats):
    """The beat where B comes in: its first strong part lands right when the transition ends."""
    first = gb.bar_at(b_first)
    goal, rise = first + beats, 2.5
    ph = phrases(b, gb)
    for p, q in zip(ph, ph[1:]):
        if q[3] - p[3] > rise and first + beats <= q[0] and q[1] <= float(gb.time(first + beats)) + MAX_INTRO:
            goal, rise = q[0], q[3] - p[3]
    return goal - beats


class Bars:
    """Level and harmony of every bar of an excerpt, and of its instruments alone."""

    def __init__(self, x, g, start, parts):
        self.first = g.bar_at(start)
        self.last = g.bar_at(x.shape[1] / SR + 0.03, -1)   # where the last whole bar ends
        self.power, self.chroma, self.each = [], [], []
        ear = sg.butter(1, 100, "highpass", fs=SR, output="sos")   # the ear hardly counts the lowest notes
        heard = sg.sosfilt(ear, parts.stems[:VOICE], axis=-1)
        for k in range(self.first, self.last, 4):
            seg = x[:, max(0, int(g.time(k) * SR)): int(g.time(k + 4) * SR)]
            self.power.append(float((seg ** 2).mean()))
            self.chroma.append(chroma(seg.mean(axis=0)))
            i, j = int(g.time(k) * SR) - parts.start, int(g.time(k + 4) * SR) - parts.start
            known = i >= 0 and min(j, heard.shape[2]) - i > (j - i) / 2
            self.each.append([float((heard[w][:, i:j] ** 2).mean()) if known else 0.0 for w in (DRUMS, BASS, OTHER)])
        self.power, self.chroma = np.array(self.power), np.array(self.chroma)
        self.each = np.array(self.each).reshape(-1, 3)
        whole = self.each.sum(axis=1)
        if whole.max(initial=0) > 0:   # 1 = as loud as the instruments of this song usually are
            self.each = self.each / np.median(whole[whole > 0])
        self.band = self.each.sum(axis=1)
        self.full = np.maximum(np.percentile(self.each, 70, axis=0), 0.03) if len(self.each) else np.ones(3)
        # Where the instruments stop playing for good: after that it is a fade-out or a last chord
        self.solid = self.last
        while self.solid - self.first > 32 and self.band[(self.solid - self.first) // 4 - 1] < 0.3:
            self.solid -= 4
        self.usual = float(np.median(10 * np.log10(self.power + 1e-9))) if len(self.power) else -20.0

    def level(self, k, bars=4):
        """dB over the bars from beat k (before it when bars is negative); None outside of the excerpt."""
        i = (k - self.first) // 4
        i, j = (i, i + bars) if bars > 0 else (i + bars, i)
        i, j = max(0, i), min(len(self.power), j)
        return None if j <= i else float(10 * np.log10(self.power[i:j].mean() + 1e-9))

    def parts(self, k):
        """How loud the drums, the bass and the rest are over the bar at beat k, with the bars repeated outside."""
        if k >= self.solid:
            k = self.solid - LOOP + (k - self.solid) % LOOP
        elif k < self.first:
            k = self.first + (k - self.first) % LOOP
        i = int(k - self.first) // 4
        return self.each[i] if i < len(self.each) else self.full

    def beat_block(self):
        """The first four bars where the drums play in full; None when they never do."""
        d = self.each[:, 0] / self.full[0] if len(self.each) else np.zeros(0)
        if self.full[0] < 0.06:   # hardly any drums in this song
            return None
        return next((self.first + 4 * i for i in range(len(d) - 3) if d[i:i + 4].min() > 0.55), None)

    def bare(self, k):
        """No drums to speak of over the bar at beat k."""
        return self.parts(k)[0] < 0.25 * self.full[0]

    def change(self, k):
        """How much the harmony or the sound turns a page at beat k."""
        i = (k - self.first) // 4
        if i < 2 or i > len(self.power) - 2:
            return 0.0
        m = lambda c: c.mean(axis=0) / (np.linalg.norm(c.mean(axis=0)) + 1e-9)
        return float(np.linalg.norm(m(self.chroma[max(0, i - 4):i]) - m(self.chroma[i:i + 4])))


def handover(there, agree, stop, start, sung_a, first_b):
    """When the drums and the harmony (bass and instruments) go from A to B: (drums, harmony), fractions of the mix, None
    when B's do not really play before the end. there: for every bar, B's drums and B's harmony against their full level.

    Never before B's really play: a quiet opening would leave a hole. When the keys clash (agree False) the harmony goes
    with the singer: nobody sings over the wrong chords."""
    bars = len(there)

    def come(which, at):
        return next((i / bars for i in range(max(1, int(round(at * bars))), bars) if there[i:i + 2, which].min() >= 0.25), None)

    # B's instruments come under A's last sentences: early enough to be heard
    early = 0.375 if sung_a and stop > 0.5 else 0.5
    drums = come(0, early)
    if agree:
        return drums, come(1, early)
    at = 0.5
    if sung_a:
        at = min(max(0.5, round(stop * bars) / bars), 1 - 1 / bars)
    if first_b is not None:   # B's singer: over B's chords, or over A's drums alone
        latest = max(1, math.floor(first_b * bars + 0.25)) / bars
        when = come(1, min(at, latest))
        return drums, latest if when is None or when > latest else when
    return drums, come(1, at)


def held(when, at, long):
    """A's and B's faders at the moments `at`, for the planning."""
    if when is None:
        return np.interp(at, [0.5, 1], [1, 0.05]), np.interp(at, [0.3, 0.5], [0.05, 1])
    return np.interp(at, [when - long, when + long], [1, 0.03]), np.interp(at, [when - long, when + long], [0.03, 1])


LOOP = 16   # beats repeated when a song has no more instruments to give


def plan(a, ga, pa, ba, b, gb, pb, bb, b_first, mult, bars, stretch, agree):
    """Where A is left, where B comes in, and who sings when: every possibility on the bars is weighed.

    The instruments can go on after A's last bar, or start before B's first one, by repeating four bars."""
    beats, nb = bars * 4, int(round(bars * 4 * mult))
    end = a.shape[1] / SR
    outs = []
    block = bb.beat_block()
    for ka in range(ba.solid - beats + (8 if bars == 4 else LOOP), ba.first - 1, -4):
        t0, t1 = float(ga.time(ka)), float(ga.time(ka + beats))
        left = end - t1
        if t0 < pa.start / SR + 1 or left > 2 * MAX_CUT:
            break
        before, lev = ba.level(ka, -4), ba.level(ka, 4)
        if before is None or lev is None:
            continue
        s = 0.5 * min(4, max(-3, before - lev)) + 3 * ba.change(ka)
        s -= 0.05 * max(0, left) + 0.2 * max(0, left - MAX_CUT)
        s -= 0.35 * max(0, ka + beats - ba.solid) / 4 + 0.5 * pa.sings(t1, end)
        outs.append((s, ka, t0, t1, np.array([ba.parts(ka + 4 * i) for i in range(bars)])))
    ins = []
    for kb in range(bb.first - nb, bb.last - nb, 4):
        t0, t1 = float(gb.time(kb)), float(gb.time(kb + nb))
        if kb > bb.first and t0 - b_first > MAX_INTRO or t1 + 1 > pb.start / SR + pb.stems.shape[2] / SR:
            break
        before, lev = bb.level(kb + nb, -4), bb.level(kb + nb, 4)
        if lev is None:
            continue
        rise = 0.0 if before is None else lev - before
        s = 0.5 * min(6, max(0, rise)) + 2 * bb.change(kb + nb) - 0.8 * max(0, bb.usual - lev - 4)
        s -= 0.06 * max(0, t0 - b_first) + 0.35 * pb.sings(b_first, t0)
        if bb.bare(kb + nb):   # the beat would stop when the mix ends
            s -= 5
        s -= 0.3 * max(0, bb.first - kb) / (4 * mult)
        ins.append((s, kb, t0, t1, np.array([bb.parts(kb + 4 * i * mult) for i in range(bars)])))
    if not outs or not ins:
        return None
    best = None
    easy = lambda f: f * f * (3 - 2 * f)
    at = (np.arange(bars) + 0.5) / bars
    for sa, ka, a_from, a_to, band_a in outs:
        stops = [(0.0, a_from)] + [((float(ga.index(e)) - ka) / beats, e) for _, e in pa.lines if a_from < e < a_to] + [(1.0, a_to)]
        stops = [(f, pa.pause(t) + 0.6 * pa.sings(t, a_to) + 6 * stretch * easy(f) * (pa.sings(max(a_from, t - 4), t) > 0.5), t) for f, t in stops]
        for sb, kb, b_from, b_to, band_b in ins:
            if block is not None:   # bars without drums are given the song's own (see blend)
                band_b = band_b.copy()
                band_b[:, 0] = np.where(band_b[:, 0] < 0.25 * bb.full[0], bb.full[0], band_b[:, 0])
            there = np.stack([band_b[:, 0] / bb.full[0], band_b[:, 1:].sum(axis=1) / bb.full[1:].sum()], axis=1)
            holes = {}
            if best is not None and sa + sb <= best[0]:
                continue
            starts = [(0.0, b_from)] + [((float(gb.index(s)) - kb) / nb, s) for s, _ in pb.lines if b_from < s < b_to] + [(1.0, b_to)]
            starts = [(f, pb.pause(t) + 0.15 * pb.sings(b_from, t) + 6 * stretch * (1 - easy(f)) * (pb.sings(t, t + 4) > 0.5), t) for f, t in starts]
            for fa, ca, ta in stops:
                for fb, cb, tb in starts:
                    if fb < fa - 1e-6:
                        continue   # never two voices
                    score = sa + sb - ca - cb
                    if best is not None and score <= best[0]:
                        continue
                    lines = [(float(gb.index(s)) - kb) / nb for s, e in pb.lines if e > tb + 0.1 and s < b_to - 0.3]
                    first = max(fb, min(lines)) if lines else None
                    sang = pa.sings(a_from, ta) > 1
                    when = handover(there, agree, fa, fb, sang, first)
                    if when not in holes:   # the music must not fall away while it goes from one to the other
                        da, db = held(when[0], at, 0.03)
                        ha, hb = held(when[1], at, 0.15 if agree else 0.06)
                        loud = band_a[:, 0] * da + band_b[:, 0] * db + band_a[:, 1:].sum(axis=1) * ha + band_b[:, 1:].sum(axis=1) * hb
                        holes[when] = 6 * float(np.maximum(0, -3 - 10 * np.log10(loud + 1e-4)).mean())
                    score -= holes[when]
                    if best is None or score > best[0]:
                        best = (score, ka, kb, fa, fb, when)
    return best


def pieces_of(first, last, k):
    """Pieces of a song to put end to end so that beats k are all there: [(from beat, to beat, moved by)].
    Outside of the song's own bars, four bars of it are repeated."""
    out, at = [], k[0]
    while at < k[-1] - 1e-6:
        if at < first:
            shift = math.ceil((first - at) / LOOP) * LOOP
            to = min(first, at + LOOP - (at + shift - first) % LOOP)
        elif at >= last:
            shift = -math.ceil((at + 1e-6 - last) / LOOP) * LOOP
            if (last - at) % LOOP == 0:
                shift = -(math.floor((at - last) / LOOP) + 1) * LOOP
            to = at + LOOP - (at + shift - (last - LOOP)) % LOOP
        else:
            shift, to = 0, last
        to = min(to, k[-1])
        out.append((at, to, shift))
        at = to
    return out


def with_drums(bars, k, pieces):
    """The pieces of B's drums: where its opening has none, four bars of its own beat are lent. (pieces, bars lent)"""
    block = bars.beat_block()
    if block is None:
        return pieces, 0
    out, lent, at, end = [], 0, float(k[0]), float(k[-1])
    while at < end - 1e-6:
        to = min(end, at + 4 - (at - bars.first) % 4)
        shift = next((s for a, b, s in pieces if a - 1e-6 <= at < b - 1e-6), 0)
        if bars.bare(at):
            shift = block + (at - bars.first) % LOOP - at
            lent += 1
        if out and abs(out[-1][2] - shift) < 1e-6:
            out[-1] = (out[-1][0], to, shift)
        else:
            out.append((at, to, shift))
        at = to
    return out, lent


def lay(cut, g, pieces, k, tail):
    """The sound of these pieces, and where beats k fall in it (seconds). cut(i, j) gives samples of the song."""
    x = int(0.008 * SR)
    fade_in = np.sin(np.linspace(0, math.pi / 2, x, dtype=np.float32))
    parts, at, times = [], 0, np.zeros(len(k))
    for n, (k0, k1, shift) in enumerate(pieces):
        i, j = int(round(float(g.time(k0 + shift)) * SR)), int(round(float(g.time(k1 + shift)) * SR))
        end = n == len(pieces) - 1
        y = cut(i, j + (tail if end else x))
        if parts:   # the piece before runs a little over this one
            y[:, :x] = y[:, :x] * fade_in + parts[-1][:, -x:] * fade_in[::-1]
            parts[-1] = parts[-1][:, :-x]
        parts.append(y)
        here = (k >= k0 - 1e-6) & (k <= k1 + 1e-6)
        times[here] = at / SR + g.time(k[here] + shift) - i / SR
        at += j - i
    return np.concatenate(parts, axis=1), times


def blend(a, a0, ga, pa, b, b_first, gb, pb, mult, wd, info):
    """Like a DJ with four faders a song: drums, bass and instruments go from A to B on the bars, A's singer ends the
    sentence over B's beat or B's starts over A's, and one voice at most is heard at any time."""
    agree = keys_agree(key_of(a[:, -int(40 * SR):]), key_of(b[:, int(b_first * SR):int((b_first + 40) * SR)]))
    ratio = gb.period * mult / ga.period
    ba, bb = Bars(a, ga, max(0.0, pa.start / SR), pa), Bars(b, gb, b_first, pb)
    if ba.last - ba.first < 32 or bb.last - bb.first < 32:
        return None
    best = None
    for bars, cost in ((8, 0), (12, 0.6), (16, 1.2), (4, 3)):
        if bars == 4 and (max(ratio, 1 / ratio) > 1.12 or 4 * mult * 4 < 8):
            continue
        p = plan(a, ga, pa, ba, b, gb, pb, bb, b_first, mult, bars, abs(math.log(ratio)), agree)
        if p and (best is None or p[0] - cost > best[0][0] - best[2]):
            best = (p, bars, cost)
    if not best:
        return None
    (score, ka, kb, stop, start, (kick, low)), bars, _ = best
    beats = bars * 4
    k = np.arange(beats + 1)
    qa, qb = (ka + k).astype(float), kb + k * mult
    # How long a beat is at both ends, in the songs themselves
    beat_a = float(ga.time(min(ka + 8, ba.solid)) - ga.time(min(ka + 8, ba.solid) - 8)) / 8
    beat_b = float(gb.time(qb[-1]) - gb.time(max(qb[-1] - 8, bb.first))) / max(1e-9, qb[-1] - max(qb[-1] - 8, bb.first)) * mult
    s = np.linspace(0, 1, beats)
    ease = s * s * (3 - 2 * s)
    step = beat_a * (beat_b / beat_a) ** ease
    out = np.concatenate([[0.0], np.cumsum(step)])
    n = int(round(out[-1] * SR))
    tail = int(0.3 * SR)
    pos = lambda f: float(np.interp(f * beats, k, out)) / float(out[-1])   # moment of the transition, 0..1, of a beat
    stop, start = pos(stop), pos(start)

    pieces_a, pieces_b = pieces_of(-10 ** 6, ba.solid, qa), pieces_of(bb.first, 10 ** 6, qb)
    straight = lambda q: [(q[0], q[-1], 0)]
    beat_b, lent = with_drums(bb, qb, pieces_b)
    jobs = []
    for name, g, parts, pieces, q in (("a", ga, pa, pieces_a, qa), ("b", gb, pb, pieces_b, qb)):
        for w in range(4):
            y, t = lay(lambda i, j, w=w, parts=parts: parts.cut(w, i, j), g, straight(q) if w == VOICE else beat_b if name == "b" and w == DRUMS else pieces, q, tail)
            jobs.append((y, t, out, n, wd, f"{name}{w}"))
    with ThreadPoolExecutor(4) as ex:
        res = list(ex.map(lambda j: bend(*j), jobs))
    sa, sb = res[:4], res[4:]
    band = sa[DRUMS] + sa[BASS] + sa[OTHER], sb[DRUMS] + sb[BASS] + sb[OTHER]
    info.update(style="glide", bars=bars, keysAgree=agree, sync_ms=[sync_error(y, out) for y in band],
                looped=[round(max(0, ka + beats - ba.solid) / 4), round(max(0, bb.first - kb) / 4 / mult, 1)])

    # Same loudness while they are together; B is back to its own at the end,
    # not before A's singer has finished: a quiet record's voice would drown under a loud one
    i0, j1 = int(round(float(ga.time(ka)) * SR)), int(round(float(gb.time(qb[-1])) * SR))
    apart_by = level(a[:, max(0, i0 - 8 * SR):i0 + 8 * SR]) - level(b[:, j1: j1 + 20 * SR])
    gain = float(np.clip(apart_by, -9, 6))
    info["gain_db"] = round(gain, 1)
    lift = (10 ** (gain * curve(n, [(float(np.clip(stop - 0.15, 0.45, 0.75)), 1), (1, 0)]) / 20)).astype(np.float32)
    sb = [y * lift for y in sb]
    if apart_by > 3:   # a loud modern record into a quiet old one: A comes down on the way, or the change would be a step
        down = (10 ** (-min(10, apart_by - 3) * curve(n, [(0.15, 0), (0.85, 1)]) / 20)).astype(np.float32)
        sa = [y * down for y in sa]

    beat = float(step.mean() / out[-1])
    half = pos(0.5)
    kick, low = (None if v is None else pos(v) for v in (kick, low))
    turn = half if low is None else low

    def hand_over(when, short):
        """(A's fader, B's fader); without a moment for the change, A's part leaves little by little."""
        if when is None:
            return power(curve(n, [(half, 1), (0.98, 0)])), curve(n, [(half - beat / 4, 0), (half + beat / 8, 1)])
        return curve(n, [(when - short, 1), (when, 0)]), curve(n, [(when - beat / 4, 0), (when + beat / 8, 1)])

    info["swap"] = [None if v is None else round(v, 2) for v in (kick, low)]
    mix = np.zeros((2, n), dtype=np.float32)
    add = lambda y, g: np.add(mix, y * g, out=mix)
    # Drums: one kick at a time, hi-hats crossing around the middle (or around the moment B's drums come in)
    fa, fb = hand_over(kick, beat / 2)
    if lent and bb.bare(qb[-1]):   # lent to the end, and B goes on without: they leave over the last two bars
        away = curve(n, [(1 - 8 * beat, 1), (1, 0)])
        sb[DRUMS] = sb[DRUMS] * away
    info["lent"] = lent
    mid = half if kick is None else kick
    lo, mi, hi = bands(sa[DRUMS])
    add(lo, fa)
    add(mi, fa if kick is None else power(curve(n, [(mid - 0.12, 1), (min(0.97, mid + 0.16), 0)])))
    add(hi, power(curve(n, [(mid, 1), (max(0.95, mid + 0.01), 0)])))
    lo, mi, hi = bands(sb[DRUMS])
    add(lo, fb)
    add(mi, power(curve(n, [(mid - 0.22, 0), (mid + 0.06, 1)])))
    add(hi, power(curve(n, [(0.02, 0), (mid, 1)])))
    # Bass: its deep part changes hands at once, the rest of its sound (a synth goes far up) over two beats
    fa, fb = hand_over(low, beat / 2)
    deep, *rest = bands(sa[BASS])
    add(deep, fa)
    add(rest[0] + rest[1], fa if low is None else power(curve(n, [(low - 1.5 * beat, 1), (min(0.98, low + beat), 0)])))
    add(sb[BASS], fb)
    if agree:
        add(sa[OTHER], power(curve(n, [(turn - 0.2, 1), (min(0.98, turn + 0.35), 0)])))
        add(sb[OTHER], power(curve(n, [(max(0.0, half - 0.4), 0), (half + 0.1, 1)])))
    elif low is None:   # B's chords never settle: A's leave little by little, B's come in as they are
        add(sa[OTHER], power(curve(n, [(half, 1), (0.98, 0)])))
        add(sb[OTHER], power(curve(n, [(half - 2 * beat, 0), (half + beat, 1)])))
    else:
        add(sa[OTHER], power(curve(n, [(turn - 2 * beat, 1), (min(0.98, turn + beat), 0)])))
        add(sb[OTHER], power(curve(n, [(turn - 2 * beat, 0), (min(0.98, turn + beat), 1)])))

    # Voices
    ms = 0.001 / float(out[-1])
    va = sa[VOICE] * curve(n, [(0, 1), (max(beat, 40 * ms), 0)] if stop <= 0 else [(max(0, stop - 60 * ms), 1), (stop, 0)])
    vb = sb[VOICE] * curve(n, [(1 - beat, 0), (1, 1)] if start >= 1 else [(start, 0), (min(1, start + 40 * ms), 1)])
    mix += va + vb
    # A's last word rings away on the beat when nobody answers at once
    room = start - stop
    if stop > 0.03 and room > 2 * beat and stop < 0.97:
        mix += ring(va, int(stop * n), int(min(1.0, start - beat / 2) * n), int(0.75 * out[-1] * beat * SR))
    info["voice"] = [round(stop, 2), round(start, 2)]
    if os.environ.get("SILLON_DJ_KEEP"):   # tests: who sings when, in the finished transition
        said = lambda lines, g, q, lo, hi: [(round(max(lo, u), 2), round(min(hi, v), 2)) for u, v in (
            [float(np.interp((float(g.index(e)) - q[0]) / (q[1] - q[0]), k, out)) for e in l] for l in lines) if min(hi, v) - max(lo, u) > 0.05]
        whole = float(out[-1])
        info["said"] = [said(pa.lines, ga, qa, 0.0, stop * whole), said(pb.lines, gb, qb, start * whole, whole)]
    return finish(mix, a, i0, a0, b, j1 / SR)


def ring(v, at, until, d):
    """Echoes of what was just sung, each one thinner and quieter, gone before the next voice."""
    n = v.shape[1]
    src = v.copy()
    src[:, :max(0, at - int(1.2 * d))] = 0
    src = sg.sosfilt(sg.butter(2, [350, 5000], "band", fs=SR, output="sos"), src, axis=1).astype(np.float32)
    wet = np.zeros_like(v)
    for r in range(1, 6):
        if r * d >= n:
            break
        side = np.array([[1.0], [0.5]] if r % 2 else [[0.5], [1.0]], dtype=np.float32)
        wet[:, r * d:] += src[:, : n - r * d] * (0.42 * 0.55 ** (r - 1)) * side
    g = np.zeros(n, dtype=np.float32)
    until = max(at + 1, min(n, until))
    g[max(0, at - d // 2): at] = np.linspace(0, 1, at - max(0, at - d // 2))
    g[at: until] = np.cos(np.linspace(0, math.pi / 2, until - at))
    return wet * g


def glide(a, a0, ga, b, b_first, gb, mult, wd, info):
    """Both songs play together while the tempo goes from one to the other, the basses swapped on a bar."""
    agree = keys_agree(key_of(a[:, -int(40 * SR):]), key_of(b[:, int(b_first * SR):int((b_first + 40) * SR)]))
    ratio = gb.period * mult / ga.period
    bars = 8 if agree or max(ratio, 1 / ratio) > 1.06 else 4
    while bars >= 4:
        beats = bars * 4
        bb = int(round(beats * mult))
        ka = leave_a(a, ga, beats)
        kb = enter_b(b, gb, b_first, bb)
        if ka is not None and (float(gb.time(kb + bb)) + 1) * SR < b.shape[1]:
            break
        bars //= 2
    else:
        return None
    k = np.arange(beats + 1)
    ta, tb = ga.time(ka + k), gb.time(kb + k * mult)
    i0, j0 = int(round(ta[0] * SR)), int(round(tb[0] * SR))
    if i0 < 0 or j0 < 0:
        return None
    pa, pb = float(ta[-1] - ta[0]) / beats, float(tb[-1] - tb[0]) / beats
    info.update(style="glide", bars=bars, keysAgree=agree)

    # The tempo eases from A's to B's: hardly moving at both ends, so the joins are at the songs' own speed
    s = np.linspace(0, 1, beats)
    ease = s * s * (3 - 2 * s)
    step = 60 / (60 / pa * (pb / pa) ** -ease)
    out = np.concatenate([[0.0], np.cumsum(step)])
    n = int(round(out[-1] * SR))
    tail = int(0.3 * SR)
    j1 = int(round(tb[-1] * SR))
    sa = bend(a[:, i0: int(ta[-1] * SR) + tail], ta - ta[0], out, n, wd, "a")
    sb = bend(b[:, j0: j1 + tail], tb - tb[0], out, n, wd, "b")
    info["sync_ms"] = [sync_error(sa, out), sync_error(sb, out)]

    # Same loudness while they are together; B is back to its own at the end
    gain = float(np.clip(level(a[:, i0:i0 + n]) - level(b[:, j1: j1 + 20 * SR]), -5, 5))
    info["gain_db"] = round(gain, 1)
    sb = sb * (10 ** (gain * curve(n, [(0.45, 1), (1, 0)]) / 20)).astype(np.float32)

    half = float(out[beats // 2] / out[-1])
    beat = float(step[beats // 2] / out[-1])
    al, am, ah = bands(sa)
    bl, bm, bh = bands(sb)
    mix = (al * curve(n, [(half - beat / 2, 1), (half, 0)]) + bl * curve(n, [(half - beat / 4, 0), (half + beat / 8, 1)])
           + am * power(curve(n, [(half - 0.22, 1), (half + 0.26, 0)])) + bm * power(curve(n, [(half - 0.30, 0), (half + 0.16, 1)]))
           + ah * power(curve(n, [(half, 1), (0.97, 0)])) + bh * power(curve(n, [(0.02, 0), (half, 1)])))
    return finish(mix, a, i0, a0, b, j1 / SR)


def echo(a, a0, ga, voice_a, b, b_first, gb, voice_b, info):
    """Tempos too far apart: A stops on a bar and rings away in echoes on its own beat while B starts."""
    bars = 2
    ka = leave_a(a, ga, (bars + 1) * 4)
    if voice_a and ka is not None:
        # The bar nearest to that place where A's singer has ended the sentence
        near = [k for k in range(ka - 16, ka + 17, 4) if float(ga.time(k)) > voice_a.start / SR and float(ga.time(k + bars * 4 + 4)) < a.shape[1] / SR]
        ka = min(near, key=lambda k: voice_a.pause(float(ga.time(k + bars * 4))) + 0.12 * abs(k - ka), default=ka)
    if ka is None:
        return None
    cue, stop_at = float(ga.time(ka)), float(ga.time(ka + bars * 4))
    pa = (stop_at - cue) / (bars * 4)
    # B from the first beat of a bar when it has one early, else from its very start
    start = b_first
    if gb and float(gb.time(gb.bar_at(b_first))) - b_first < 0.35:
        start = max(0.0, float(gb.time(gb.bar_at(b_first))))
        # A faint opening after a full stop would sound like a breakdown: in at the first strong part then
        ph = phrases(b, gb)
        for p, q in zip(ph, ph[1:]):
            if q[3] - p[3] > 7 and q[1] - b_first <= MAX_INTRO and not (voice_b and voice_b.sings(b_first, float(gb.time(q[0])) + 0.1) > 0.3):
                start = float(gb.time(q[0]))
                break
    i0, j0 = int(round(cue * SR)), int(round(start * SR))
    bar = int(round(4 * pa * SR))
    stop = bars * bar
    ring = int(6 * pa * SR)
    n = stop + max(ring, bar * 2)
    if j0 + n - stop + SR > b.shape[1]:
        return None
    info.update(style="echo", bars=bars)
    dry = np.zeros((2, n), dtype=np.float32)
    seg = a[:, i0: i0 + stop]
    dry[:, :seg.shape[1]] = seg
    # The bass leaves first, over the last bar
    low, mid, high = bands(dry)
    g = np.ones(n, dtype=np.float32)
    g[stop - bar: stop] = np.linspace(1, 0.15, bar)
    dry = low * g + mid + high
    dry[:, stop - 220: stop] *= np.linspace(1, 0, 220)
    dry[:, stop:] = 0
    # Echoes of the last beat, thinner and quieter each time, 3/4 of a beat apart, side to side
    d = int(round(0.75 * pa * SR))
    src = np.zeros((2, n), dtype=np.float32)
    beat = int(round(pa * SR))
    last = dry[:, stop - beat: stop]
    if voice_b and voice_b.sings(start, start + (n - stop) / SR) > 0.2:   # B sings at once: only A's instruments ring
        last = last - voice_a.cut(VOICE, i0 + stop - beat, i0 + stop)
    src[:, stop - beat: stop] = last * np.sin(np.linspace(0, math.pi / 2, beat))
    src = sg.sosfilt(sg.butter(2, [300, 6000], "band", fs=SR, output="sos"), src, axis=1).astype(np.float32)
    wet = np.zeros_like(src)
    for r in range(1, 8):
        if r * d >= n:
            break
        t = src[:, : n - r * d] * (0.62 ** r)
        t = t * np.array([[1.0], [0.55]] if r % 2 else [[0.55], [1.0]], dtype=np.float32)
        wet[:, r * d:] += t
    fadeout = np.ones(n, dtype=np.float32)
    fadeout[-bar // 2:] = np.linspace(1, 0, len(fadeout[-bar // 2:]))
    mix = dry + wet * fadeout
    sb = b[:, j0: j0 + n - stop].copy()
    sb[:, :88] *= np.linspace(0, 1, 88)
    mix[:, stop:] += sb
    return finish(mix, a, i0, a0, b, start + (n - stop) / SR)


def fade(a, a0, pa, b, b_first, pb, info):
    """No beat to hold on to: A's real end melts into B's real start."""
    info.update(style="fade")
    n = int(min(7.0, a.shape[1] / SR / 3, (b.shape[1] / SR - b_first) / 3) * SR)
    if pa:   # B's singer does not start before A's has finished
        end = a.shape[1] / SR
        sung_to = max((e for _, e in pa.lines if e > end - n / SR), default=None)
        sung_from = min((s for s, _ in pb.lines), default=1e9) - b_first
        if sung_to is not None:
            n = int(max(0.4, min(n / SR, sung_from + end - sung_to)) * SR)
    f = np.linspace(0, 1, n, dtype=np.float32)
    j0 = int(b_first * SR)
    i0 = a.shape[1] - n
    mix = a[:, i0:] * np.cos(f * math.pi / 2) + b[:, j0: j0 + n] * np.sin(np.minimum(1, f * 1.6) * math.pi / 2)
    return finish(mix, a, i0, a0, b, (j0 + n) / SR)


def finish(mix, a, i0, a0, b, b_in):
    """Joins with the untouched songs, peaks under control. Gives (sound, aOut, bIn)."""
    mix = limit(mix.astype(np.float32))
    x = int(JOIN * SR)
    w = np.sin(np.linspace(0, math.pi / 2, x, dtype=np.float32)) ** 2
    mix[:, :x] = a[:, i0: i0 + x] * (1 - w) + mix[:, :x] * w
    j = int(round(b_in * SR))
    mix[:, -x:] = mix[:, -x:] * (1 - w) + b[:, j - x: j] * w
    return mix, a0 + i0 / SR, j / SR


def main():
    if len(sys.argv) != 5 or sys.argv[1] != "render":
        sys.exit(__doc__)
    t0 = time.time()
    with tempfile.TemporaryDirectory() as wd:
        mix, a_out, b_in, info = render(sys.argv[2], sys.argv[3], wd)
    if not np.isfinite(mix).all():
        sys.exit("bad samples")
    tell(95)
    encode(mix, sys.argv[4], ["-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24", "-f", "flac"])
    info.update(aOut=round(a_out, 5), bIn=round(b_in, 5), length=round(mix.shape[1] / SR, 5) + REVISION * 1e-6, seconds=round(time.time() - t0, 1))
    print(json.dumps(info))


if __name__ == "__main__":
    main()
