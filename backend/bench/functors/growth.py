"""Code growth from functor expansion: one and five applications of Map.Make, used for two
operations each, as plain modules, escaped as first-class modules, hidden by an interface, and of
a stateful generative functor. Reports the program's class bytes and methods, the compile time,
and a fresh process's latency and peak RSS (median of runs), against [@inlined never]."""
import argparse
import os
from pathlib import Path
import re
import statistics
import subprocess
import tempfile
import time

from probe import HERE
import run as bench

KEYS = "struct type t = int let compare (a : int) b = compare a b end"


def program(kind, n):
    lines, uses = [], []
    for i in range(1, n + 1):
        if kind == "stateful":
            lines.append(f"module C{i} = Counter ()")
            uses.append(f"C{i}.next () + (try C{i}.fail () with C{i}.E k -> k)")
        else:
            lines.append(f"module M{i} = Map.Make ({KEYS})")
            uses.append(f"M{i}.find {i} (M{i}.add {i} {i} M{i}.empty)")
            if kind == "escaped":
                lines.append(f"let e{i} = (module M{i} : Map.S with type key = int)")
                uses.append(f"(let module E = (val e{i}) in E.cardinal (E.singleton 1 1))")
    head = ("module Counter () = struct\n  let n = ref 0\n  exception E of int\n"
            "  let next () = incr n; !n\n  let fail () = raise (E !n)\nend\n") if kind == "stateful" else ""
    body = head + "\n".join(lines) + "\nlet run () = " + " + ".join(uses) + "\n"
    return body + "let () = Printf.printf \"%d\\n\" (run ())\n"


def measure(root, kind, n, never, runs):
    d = root / f"{kind}-{n}-{'never' if never else 'expanded'}"
    d.mkdir()
    src = program(kind, n)
    if never:
        src = re.sub(r"= (Map\.Make|Counter) \(", r"= \1 [@inlined never] (", src)
    (d / "prog.ml").write_text(src)
    files = [d / "prog.ml"]
    if kind == "hidden":
        (d / "prog.mli").write_text("val run : unit -> int\n")
        files.insert(0, d / "prog.mli")
    std = bench.standard_library(None)
    gen = d / "jvm"
    start = time.perf_counter()
    subprocess.run([bench.ROOT / "backend/jc.sh", std, gen, *files], check=True, capture_output=True,
                   env=dict(os.environ, OCAMLJC_FLAGS="-jvm-emitter java"))
    compile_s = time.perf_counter() - start
    classes = [p for p in (gen / "classes").rglob("*.class") if not p.name.startswith("Main")]
    size = sum(p.stat().st_size for p in classes)
    out = subprocess.run(["javap", "-p", *map(str, classes)], check=True, capture_output=True, text=True).stdout
    methods = len(re.findall(r"^\s+.*\(.*\);$", out, re.M))
    cp = f"{gen}/classes:{bench.core_classpath()}:{std}/classes"
    java = Path(os.getenv("HOTSPOT_HOME", "~/.local/opt/jdk-25.0.5.1+2")).expanduser() / "bin/java"
    lat, rss = [], []
    for _ in range(runs):
        t = time.perf_counter()
        r = subprocess.run(["/usr/bin/time", "-f", "RSS %M", *bench.CAP, java, *bench.JAVA_FLAGS, "-cp", cp,
                            "Main"], check=True, capture_output=True, text=True)
        lat.append(time.perf_counter() - t)
        rss.append(int(re.search(r"RSS (\d+)", r.stderr)[1]))
    return dict(kind=kind, n=n, mode="never" if never else "expanded", bytes=size, classes=len(classes),
                methods=methods, compile_s=round(compile_s, 2), latency_ms=round(1000 * statistics.median(lat), 1),
                rss_mb=round(statistics.median(rss) / 1024, 1), output=r.stdout.strip())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--runs", type=int, default=5)
    parser.add_argument("--kinds", default="plain,escaped,hidden,stateful")
    args = parser.parse_args()
    print("kind,n,mode,bytes,classes,methods,compile_s,latency_ms,rss_mb,output")
    with tempfile.TemporaryDirectory() as tmp:
        for kind in args.kinds.split(","):
            for n in (1, 5):
                for never in (True, False):
                    m = measure(Path(tmp), kind, n, never, args.runs)
                    print(",".join(str(m[k]) for k in
                                   "kind n mode bytes classes methods compile_s latency_ms rss_mb output".split()),
                          flush=True)
