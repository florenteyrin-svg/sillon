#!/usr/bin/env python3
"""Sillon DJ: the transition between two songs, the way a DJ (or Apple's AutoMix) does it.

    sillon_dj.py render A B OUT.flac     -> writes the transition, prints its description as JSON

The transition replaces the end of A from "aOut" and the start of B up to "bIn" (seconds). Its first and last
samples are the songs' own, so the joins cannot be heard. Only numpy, scipy, ffmpeg and rubberband are needed.
"""
import json
import math
import os
import subprocess
import sys
import tempfile
import time

import numpy as np
import scipy.signal as sg

SR = 44100
WINDOW = 110.0       # seconds looked at: the end of A, the start of B
JOIN = 0.03          # crossfade into the untouched songs at both ends
MAX_GLIDE = 1.30     # largest tempo change glided through (after half / double time)
MIN_STEADY = 0.7     # share of the excerpt where the beat must be found to be followed
CLEAR = 2.75         # how sharply the hits gather on the beat (random notes: about 1.7)
MIN_SHARP = 2.2      # under this, no beat at all
MIN_OVER = 1.5       # a bending beat must be this much better than the same hits in disorder
MAX_CUT = 32.0       # seconds of A that may go unheard (up to twice that when it ends nearly silent)
MAX_INTRO = 32.0     # seconds of B's opening at most that are skipped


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

    ga, gb = find_beat(a), find_beat(b[:, int(b_first * SR):])
    if gb:
        gb.shift = b_first
    steady_a, steady_b = (g is not None and g.steady >= MIN_STEADY for g in (ga, gb))
    if steady_a:
        info["bpmFrom"] = round(ga.bpm, 1)
    if steady_b:
        info["bpmTo"] = round(gb.bpm, 1)
    info["steady"] = [round(g.steady, 2) if g else 0 for g in (ga, gb)]
    if min(a_dur, b_dur) < 45:
        return *fade(a, a0, b, b_first, info), info
    if steady_a and steady_b:
        # A 70 BPM rap over a 140 BPM track: one beat for two, as a DJ counts it
        mult = min((0.5, 1.0, 2.0), key=lambda m: abs(math.log(gb.period * m / ga.period)))
        ratio = gb.period * mult / ga.period
        if max(ratio, 1 / ratio) <= MAX_GLIDE:
            r = glide(a, a0, ga, b, b_first, gb, mult, wd, info)
            if r:
                return *r, info
    if steady_a:
        r = echo(a, a0, ga, b, b_first, gb if steady_b else None, info)
        if r:
            return *r, info
    return *fade(a, a0, b, b_first, info), info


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


def echo(a, a0, ga, b, b_first, gb, info):
    """Tempos too far apart: A stops on a bar and rings away in echoes on its own beat while B starts."""
    bars = 2
    ka = leave_a(a, ga, (bars + 1) * 4)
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
            if q[3] - p[3] > 7 and q[1] - b_first <= MAX_INTRO:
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
    src[:, stop - beat: stop] = dry[:, stop - beat: stop] * np.sin(np.linspace(0, math.pi / 2, beat))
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


def fade(a, a0, b, b_first, info):
    """No beat to hold on to: A's real end melts into B's real start."""
    info.update(style="fade")
    n = int(min(7.0, a.shape[1] / SR / 3, (b.shape[1] / SR - b_first) / 3) * SR)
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
    encode(mix, sys.argv[4], ["-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24", "-f", "flac"])
    info.update(aOut=round(a_out, 5), bIn=round(b_in, 5), length=round(mix.shape[1] / SR, 5), seconds=round(time.time() - t0, 1))
    print(json.dumps(info))


if __name__ == "__main__":
    main()
