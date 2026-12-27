"""Takes a song apart (drums, bass, other instruments, voice) with ONNX Runtime: no torch, and any graphics card on Windows.

The model is htdemucs (Demucs, by Meta). htdemucs.onnx, next to this file, holds how it works but not what it learned:
these weights are read from the file its authors publish, fetched once on the computer that uses them.
"""
import hashlib
import io
import os
import pickle
import shutil
import urllib.request
import zipfile

import numpy as np
import scipy.fft as sf

HERE = os.path.dirname(os.path.abspath(__file__))
MODEL_FILE = "955717e8-8726e21a.th"
MODEL_URL = "https://dl.fbaipublicfiles.com/demucs/hybrid_transformer/" + MODEL_FILE
MODEL_SUM = "8726e21a993978c7ba086d3872e7608d7d5bfca646ca4aca459ffda844faa8b4"
SEGMENT, NFFT, HOP = 343980, 4096, 1024
FRAMES = -(-SEGMENT // HOP)
OVERLAP = 0.15
_window = np.hanning(NFFT + 1)[:-1].astype(np.float32)


def fetch(folder, told=lambda percent: None):
    """The model as its authors publish it (84 MB), checked."""
    os.makedirs(folder, exist_ok=True)
    p = os.path.join(folder, MODEL_FILE)
    if os.path.exists(p):
        return p
    h, got = hashlib.sha256(), 0
    with urllib.request.urlopen(MODEL_URL, timeout=60) as r, open(p + ".tmp", "wb") as f:
        size = int(r.headers.get("Content-Length") or 84_000_000)
        while True:
            b = r.read(1 << 18)
            if not b:
                break
            h.update(b)
            f.write(b)
            got += len(b)
            told(min(99, got * 100 // size))
    if h.hexdigest() != MODEL_SUM:
        os.remove(p + ".tmp")
        raise RuntimeError("the model fetched is not the expected file")
    os.replace(p + ".tmp", p)
    return p


class _Reader(pickle.Unpickler):
    """Reads the numbers of a torch file, and nothing else: no code of the file is ever run."""

    def __init__(self, z, root):
        super().__init__(io.BytesIO(z.read(root + "data.pkl")))
        self.z, self.root = z, root

    def persistent_load(self, pid):
        kind = {"HalfStorage": np.float16, "FloatStorage": np.float32}.get(pid[1])
        return None if kind is None else np.frombuffer(self.z.read(f"{self.root}data/{pid[2]}"), kind)

    def find_class(self, module, name):
        if (module, name) == ("torch._utils", "_rebuild_tensor_v2"):
            def rebuild(store, offset, size, stride, *_):
                x = store[offset:]
                return np.lib.stride_tricks.as_strided(x, size, [s * x.itemsize for s in stride]).astype(np.float32)
            return rebuild
        if (module, name) == ("collections", "OrderedDict"):
            return dict
        if module == "torch":
            return name   # HalfStorage...
        return type(name, (), {"__init__": lambda self, *a, **k: None, "__setstate__": lambda self, s: None})


def install(folder):
    """The graph with its weights beside it, as ONNX Runtime reads them. Gives the path of the graph."""
    graph, weights = os.path.join(folder, "htdemucs.onnx"), os.path.join(folder, "htdemucs.weights")
    here = os.path.join(HERE, "htdemucs.onnx")
    if not os.path.exists(weights):
        with zipfile.ZipFile(os.path.join(folder, MODEL_FILE)) as z:
            root = next(n for n in z.namelist() if n.endswith("data.pkl"))[:-8]
            state = _Reader(z, root).load()["state"]
        with open(os.path.join(HERE, "htdemucs.names"), encoding="ascii") as f, open(weights + ".tmp", "wb") as out:
            for name in f.read().split():
                b = np.ascontiguousarray(state[name]).tobytes()
                out.write(b + bytes(-len(b) % 64))
        os.replace(weights + ".tmp", weights)
    if not os.path.exists(graph) or os.path.getsize(graph) != os.path.getsize(here):
        shutil.copyfile(here, graph)
    return graph


class Voices:
    """device: "gpu" (DirectML, Windows) or "cpu". card: number of the graphics card, the best one if not given."""

    def __init__(self, folder, device="cpu", threads=0, card=None):
        import onnxruntime as ort
        o = ort.SessionOptions()
        o.log_severity_level = 3
        if threads:
            o.intra_op_num_threads = threads
        with_card = device == "gpu"
        if with_card:   # asked for by DirectML
            o.enable_mem_pattern = False
            o.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
            # Computed in one block, this model comes out wrong with DirectML, on any card; step by step it is exact
            o.add_session_config_entry("ep.dml.disable_graph_fusion", "1")
        dml = "DmlExecutionProvider"
        want = [dml if card is None else (dml, {"device_id": str(card)})] if with_card else []
        if with_card and dml not in ort.get_available_providers():
            raise RuntimeError("no DirectML")
        self.run = ort.InferenceSession(install(folder), o, providers=want + ["CPUExecutionProvider"])
        if with_card and dml not in self.run.get_providers():
            raise RuntimeError("the graphics card cannot be used")
        self.device = device

    def piece(self, x):
        """One piece of SEGMENT samples, taken apart: (4, 2, SEGMENT)."""
        spec, wave = self.run.run(None, {"mix": x[None], "mag": _spectrum(x)[None]})
        return _sound(spec[0]) + wave[0]

    def separate(self, x, told=lambda part: None):
        """The song in four (they add up to the song exactly)."""
        n = x.shape[1]
        mean, std = float(x.mean()), float(x.mean(axis=0).std()) + 1e-8
        w = (x - mean) / std
        half = SEGMENT // 2
        ramp = np.concatenate([np.arange(1, half + 1), np.arange(SEGMENT - half, 0, -1)]).astype(np.float32) / (SEGMENT - half)
        out, total = np.zeros((4, 2, n), np.float32), np.zeros(n, np.float32)
        step = int((1 - OVERLAP) * SEGMENT)
        for at in range(0, n, step):
            size = min(SEGMENT, n - at)
            # The last piece is short: completed with what comes before it (and silence outside of the song)
            left = at - (SEGMENT - size) // 2
            a, b = max(0, left), min(n, left + SEGMENT)
            y = self.piece(np.pad(w[:, a:b], ((0, 0), (a - left, left + SEGMENT - b))))[:, :, at - left: at - left + size]
            out[:, :, at: at + size] += y * ramp[:size]
            total[at: at + size] += ramp[:size]
            told(min(1.0, (at + step) / n))
        out *= std / total
        if not np.isfinite(out).all():
            raise RuntimeError("bad separation")
        out[2] += x - out.sum(axis=0)
        return out


def _spectrum(x):
    # As in Demucs: mirrored at both ends, twice (its own padding, then the one of the transform)
    y = np.pad(x, ((0, 0), (HOP // 2 * 3, HOP // 2 * 3 + FRAMES * HOP - SEGMENT)), mode="reflect")
    y = np.pad(y, ((0, 0), (NFFT // 2, NFFT // 2)), mode="reflect")
    f = np.lib.stride_tricks.sliding_window_view(y, NFFT, axis=1)[:, ::HOP] * _window
    z = sf.rfft(f, axis=2, workers=-1)[:, 2: 2 + FRAMES, :-1] / np.sqrt(NFFT)
    z = z.astype(np.complex64)
    return np.stack([z[0].real, z[0].imag, z[1].real, z[1].imag]).transpose(0, 2, 1).astype(np.float32)


def _sound(m):
    """m: (4 parts, left real / left imaginary / right real / right imaginary, frequencies, moments)."""
    z = (m[:, 0::2] + 1j * m[:, 1::2]).transpose(0, 1, 3, 2)
    z = np.pad(z, ((0, 0), (0, 0), (2, 2), (0, 1)))
    f = sf.irfft(z, NFFT, axis=3, workers=-1).astype(np.float32) * _window * np.sqrt(NFFT)
    k = f.shape[2]
    y = np.zeros((*m.shape[:1], 2, NFFT + HOP * (k - 1)), np.float32)
    g = np.zeros(y.shape[2], np.float32)
    for i in range(k):
        y[:, :, i * HOP: i * HOP + NFFT] += f[:, :, i]
        g[i * HOP: i * HOP + NFFT] += _window ** 2
    at = NFFT // 2 + HOP // 2 * 3
    return y[:, :, at: at + SEGMENT] / g[at: at + SEGMENT]
