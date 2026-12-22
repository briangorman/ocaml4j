#!/usr/bin/env python3
"""Benchmark suite: ocaml4j (ocamlj, Truffle) against OCaml's bytecode interpreter (ocamlrun)
and native code (ocamlopt) on standard OCaml benchmark programs (programs/).

    source env.sh; python3 tests/bench/suite/run.py [--iters N] [--only NAME,...] [--compiler]

Each program runs its work N times in one process (bench.ml) and prints every iteration's time.
Reported per runtime: the steady state (median of the last half of the iterations) and, for
ocamlj, the first iteration (cold: interpreted, compiling) and the whole process. The outputs
of all runtimes must be equal. --compiler also times a real program: ocamlc compiling
typing/typecore.ml from the bootstrapped toolchain's build tree (toolchain/bootstrap).

Every process runs under scripts/capped.sh. Use a quiet machine.
"""
import argparse, os, shutil, statistics, subprocess, sys, time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
SWITCH = os.environ.get("OCAMLJ_BENCH_SWITCH", "ocamlj-compat")
CAP = [str(ROOT / "scripts/capped.sh"), "-m", "6G", "-t", "1800"]


def opam(*args):
    return ["opam", "exec", f"--switch={SWITCH}", "--", *args]


def build(name, out):
    # Compiled in out/, so that the compilers' outputs stay out of programs/, as b_NAME: a module
    # named after a benchmark (printf) must not shadow the standard library's.
    src = out / f"b_{name}.ml"
    shutil.copyfile(HERE / "programs" / f"{name}.ml", src)
    byte, nat = out / f"{name}.byte", out / f"{name}.exe"
    common = ["-I", str(out), "-I", "+unix"]
    subprocess.run(opam("ocamlc", *common, "unix.cma", str(out / "bench.cmo"), str(src), "-o", str(byte)),
                   check=True, cwd=out)
    subprocess.run(opam("ocamlopt", *common, "unix.cmxa", str(out / "bench.cmx"), str(src), "-o", str(nat)),
                   check=True, cwd=out)
    return byte, nat


def run(cmd, iters, env_extra=None):
    env = dict(os.environ, BENCH_ITERS=str(iters), **(env_extra or {}))
    t0 = time.monotonic()
    p = subprocess.run(CAP + cmd, capture_output=True, text=True, env=env)
    wall = time.monotonic() - t0
    if p.returncode != 0:
        raise RuntimeError(f"{cmd[0]} failed ({p.returncode}): {p.stderr[-2000:]}")
    times = [float(l.split()[2]) for l in p.stderr.splitlines() if l.startswith("iter ")]
    return p.stdout, times, wall


def steady(times):
    return statistics.median(times[len(times) // 2:])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--iters", type=int, default=12)
    ap.add_argument("--only", default="")
    ap.add_argument("--compiler", action="store_true")
    a = ap.parse_args()
    out = ROOT / "tests/bench/suite/target"
    out.mkdir(parents=True, exist_ok=True)
    subprocess.run(opam("ocamlc", "-c", "-I", "+unix", "-o", str(out / "bench.cmo"), str(HERE / "bench.ml")), check=True)
    subprocess.run(opam("ocamlopt", "-c", "-I", "+unix", "-o", str(out / "bench.cmx"), str(HERE / "bench.ml")), check=True)
    names = sorted(p.stem for p in (HERE / "programs").glob("*.ml"))
    if a.only:
        names = [n for n in names if n in a.only.split(",")]
    ocamlrun = subprocess.run(opam("sh", "-c", "command -v ocamlrun"), capture_output=True, text=True).stdout.strip()
    rows = []
    print(f"{'program':<13} {'ocamlopt':>9} {'ocamlrun':>9} {'ocamlj':>9} {'j/run':>6} {'j 1st':>9} "
          f"{'run proc':>9} {'j proc':>9} {'j/run proc':>10}   (ms; steady = median of last {a.iters - a.iters // 2})")
    for n in names:
        byte, nat = build(n, out)
        o_nat, t_nat, _ = run([str(nat)], a.iters)
        o_run, t_run, w_run = run([ocamlrun, str(byte)], a.iters)
        o_j, t_j, w_j = run([str(ROOT / "bin/ocamlj"), str(byte)], a.iters)
        ok = o_nat == o_run == o_j
        r = dict(name=n, nat=steady(t_nat), run=steady(t_run), j=steady(t_j), j1=t_j[0],
                 wrun=w_run * 1000, wj=w_j * 1000, ok=ok)
        rows.append(r)
        print(f"{n:<13} {r['nat']:9.1f} {r['run']:9.1f} {r['j']:9.1f} {r['j'] / r['run']:5.2f}x {r['j1']:9.1f} "
              f"{r['wrun']:9.0f} {r['wj']:9.0f} {r['wj'] / r['wrun']:9.2f}x{'' if ok else '  OUTPUT DIFFERS'}",
              flush=True)
    if rows:
        g = statistics.geometric_mean([r["j"] / r["run"] for r in rows])
        gp = statistics.geometric_mean([r["wj"] / r["wrun"] for r in rows])
        gn = statistics.geometric_mean([r["j"] / r["nat"] for r in rows])
        print(f"geometric mean: ocamlj steady / ocamlrun {g:.2f}x; whole process {gp:.2f}x; "
              f"ocamlj steady / ocamlopt {gn:.2f}x")
        if not all(r["ok"] for r in rows):
            sys.exit(1)
    if a.compiler:
        tree = ROOT / "toolchain/target/build/ocaml-5.5.2"
        inc = [x for d in ["utils", "parsing", "typing", "bytecomp", "file_formats", "lambda", "middle_end", "driver"]
               for x in ["-I", d]]
        args = ["./ocamlc", "-nostdlib", "-I", "stdlib", *inc, "-strict-sequence", "-principal", "-absname",
                "-w", "+a-4-9-40-41-42-44-45-48", "-warn-error", "+a", "-bin-annot", "-strict-formats",
                "-c", "-o", str(out / "typecore.cmo"), "typing/typecore.ml"]
        for label, cmd, env in [("ocamlrun", [ocamlrun], {}),
                                ("ocamlj", [str(ROOT / "bin/ocamlj")], {"OCAMLJ_JAVA_OPTS": "-Docamlj.zstd=false"}),
                                ("ocamlj 1 JIT thread", [str(ROOT / "bin/ocamlj")],
                                 {"OCAMLJ_JAVA_OPTS": "-Docamlj.zstd=false -Dpolyglot.engine.CompilerThreads=1"})]:
            walls = []
            for _ in range(3):
                t0 = time.monotonic()
                p = subprocess.run(CAP + cmd + args, cwd=tree, capture_output=True, text=True, env=dict(os.environ, **env))
                walls.append(time.monotonic() - t0)
                if p.returncode != 0:
                    raise RuntimeError(p.stderr[-2000:])
            print(f"compile typecore.ml with ocamlc, {label}: {statistics.median(walls) * 1000:.0f} ms (median of 3)")


if __name__ == "__main__":
    main()
