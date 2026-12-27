"""DirectML against the processor, on Windows' simulated card (WARP)."""
import ctypes as C, os, sys, time, subprocess, json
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

def session(card, level="all", nofuse=False, nometa=False, graph=None):
    import onnxruntime as ort
    o = ort.SessionOptions(); o.log_severity_level = 3
    L = ort.GraphOptimizationLevel
    o.graph_optimization_level = {"all": L.ORT_ENABLE_ALL, "basic": L.ORT_ENABLE_BASIC, "ext": L.ORT_ENABLE_EXTENDED, "off": L.ORT_DISABLE_ALL}[level]
    p = ["CPUExecutionProvider"]
    if card is not None:
        o.enable_mem_pattern = False
        if nofuse: o.add_session_config_entry("ep.dml.disable_graph_fusion", "1")
        p = [("DmlExecutionProvider", {"device_id": str(card), "disable_metacommands": "true" if nometa else "false"})] + p
    s = ort.InferenceSession(graph or voices.install(H), o, providers=p)
    assert card is None or "DmlExecutionProvider" in s.get_providers(), "no card"
    return s

def feeds():
    x = signal(); return {"mix": x[None], "mag": voices._spectrum(x)[None]}

off = lambda a, b: float(np.sqrt(((a.astype(np.float64) - b) ** 2).mean() / ((b.astype(np.float64) ** 2).mean() + 1e-30)))

def one(kw):
    g = kw.pop("g", None)
    if g:
        import shutil, onnx
        voices.install(H)
        p = os.path.join(H, "folded.onnx"); shutil.copyfile("lab/folded.onnx", p)
        if g == "inside":
            m = onnx.load(p); p = os.path.join(H, "inside.onnx"); onnx.save(m, p)
        kw["graph"] = p
    ref = [np.load("ref0.npy"), np.load("ref1.npy")]
    n = allow_warp()
    t = time.time(); s = session(n, **kw); t1 = time.time()
    r = s.run(None, feeds()); t2 = time.time()
    print("RESULT", kw, "diff spec %.6f wave %.6f" % (off(r[0], ref[0]), off(r[1], ref[1])), "nan", [int((~np.isfinite(v)).sum()) for v in r], "open %.0f run %.0f s" % (t1 - t, t2 - t1), flush=True)

def nodes():
    """Which step goes wrong first, everything looked at."""
    import onnx
    g = voices.install(H); m = onnx.load(g, load_external_data=False)
    m = onnx.shape_inference.infer_shapes(m)
    kinds = ("Conv", "ConvTranspose", "InstanceNormalization", "LayerNormalization", "MatMul", "Gemm", "Softmax", "Erf", "Sigmoid", "Add", "Sin", "Cos", "ReduceMean", "Mul", "Div", "Sqrt", "Concat", "Slice", "ScatterND", "Pad", "Tile", "Transpose", "Reshape", "Split")
    fl = {v.name for v in m.graph.value_info if v.type.tensor_type.elem_type == 1}
    pick = [(n.op_type, n.name, o) for n in m.graph.node if n.op_type in kinds for o in n.output if o in fl and not o in ("spec", "wave")]
    half = pick[::3]
    for _, _, o in half: m.graph.output.append(onnx.helper.make_tensor_value_info(o, 1, None))
    p = os.path.join(H, "spy.onnx"); onnx.save(m, p)
    names = [o.name for o in m.graph.output]
    a = session(None, graph=p).run(None, feeds())
    n = allow_warp(); b = session(n, graph=p).run(None, feeds())
    k = {o: (t, q) for t, q, o in pick}; shown = 0
    for name, x, y in zip(names, a, b):
        d = off(y, x) if x.dtype == np.float32 else 0
        if (d > 0.002 or not np.isfinite(y).all()) and shown < 25:
            shown += 1; print("NODE", k.get(name), name, x.shape, "%.5f" % d, "size %.2e" % float(np.abs(x).max()))
    print("NODES", len(names), "looked at,", shown, "wrong shown", flush=True)

if __name__ == "__main__":
    if sys.argv[1] == "one": one(json.loads(sys.argv[2]))
    elif sys.argv[1] == "nodes": nodes()
    else:
        voices.fetch(H); t = time.time()
        r = session(None).run(None, feeds()); np.save("ref0.npy", r[0]); np.save("ref1.npy", r[1]); print("cpu %.0f s" % (time.time() - t), flush=True)
        for kw in [json.loads(sys.argv[2])]:
            try: q = subprocess.run([sys.executable, "-u", __file__, "one", json.dumps(kw)], timeout=600, capture_output=True, text=True); print(q.stdout[-600:], q.stderr[-900:] if q.returncode else "", "exit", q.returncode, flush=True)
            except subprocess.TimeoutExpired as e: print("RESULT", kw, "too long", str(e.stdout)[-300:], flush=True)
