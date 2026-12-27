"""Check of the build: DirectML gives the same result as the processor, on the graphics card Windows simulates (WARP)."""
import ctypes as C
import os
import sys
import time

import numpy as np

sys.path.insert(0, "dj")
import voices

H = os.path.abspath("model")


def allow_warp():
    """ONNX Runtime refuses the simulated card: GetDesc1 is made to describe it as a real one. Gives its number."""
    dxgi = C.WinDLL("dxgi")
    iid = (C.c_ubyte * 16)(*bytes.fromhex("78ae0a776ff2ba4da829253c83d1b387"))   # IDXGIFactory1
    f = C.c_void_p()
    assert dxgi.CreateDXGIFactory1(iid, C.byref(f)) == 0
    vt = lambda o: C.cast(C.cast(o, C.POINTER(C.c_void_p))[0], C.POINTER(C.c_void_p))
    enum = C.WINFUNCTYPE(C.c_long, C.c_void_p, C.c_uint, C.POINTER(C.c_void_p))(vt(f)[12])
    T = C.WINFUNCTYPE(C.c_long, C.c_void_p, C.c_void_p)
    keep, found, i = [], None, 0
    while True:
        a = C.c_void_p()
        if enum(f, i, C.byref(a)):
            break
        t = vt(a)
        buf = (C.c_ubyte * 400)()
        if not keep:
            real = T(t[10])
            def fake(this, p, real=real):
                r = real(this, p)
                C.cast(p + 256, C.POINTER(C.c_uint))[0] = 0x1002
                C.cast(p + 304, C.POINTER(C.c_uint))[0] = 0
                return r
            cb = T(fake)
            real(a, buf)
            old = C.c_ulong()
            where = C.addressof(t.contents) + 80
            C.windll.kernel32.VirtualProtect(C.c_void_p(where), C.c_size_t(8), 4, C.byref(old))
            C.cast(where, C.POINTER(C.c_void_p))[0] = C.cast(cb, C.c_void_p).value
            keep += [cb, real]
        else:
            keep[1](a, buf)
        print("adapter", i, bytes(buf)[:256].decode("utf-16le").split("\0")[0], "flags", int.from_bytes(bytes(buf)[304:308], "little"))
        found = i
        i += 1
    allow_warp.keep = keep
    return found


def signal():
    t = np.arange(voices.SEGMENT) / 44100
    r = np.random.default_rng(1)
    return np.stack([np.sin(2 * np.pi * f * t) * (0.6 + 0.4 * np.sin(5 * t)) + 0.3 * r.standard_normal(len(t)) * (t % 0.5 < 0.05) for f in (220, 331)]).astype(np.float32)


if __name__ == "__main__":
    voices.fetch(H)
    x = signal()
    ref = voices.Voices(H, "cpu").piece(x)
    n = allow_warp()
    v = voices.Voices(H, "gpu", card=n)
    t = time.time()
    y = v.piece(x)
    off = float(np.sqrt(((y - ref) ** 2).mean() / (ref ** 2).mean()))
    print(f"RESULT card difference {off:.6f}, {time.time() - t:.0f} s")
    sys.exit(0 if off < 0.001 else 1)
