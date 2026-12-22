"""Cost of abstraction: generic OCaml against the same algorithm written for its types.

Each family runs one workload in several variants (abstraction/): polymorphic folds with known or
hidden callbacks, a user-defined heap functor and the standard library's, a user-defined map
functor and Map.Make. The last variant of a family is the hand-specialized one, the reference of
its ratios. Every variant is compiled by the current ocamljc with the direct emitter, checked
against native OCaml, and run in fresh processes, rotating their order.

  python3 backend/bench/functors/abstraction.py [--only heap,map] [--forks 4] [--iters 32] \
      [--vms hotspot] [--csv FILE]

Prints a table of median steady-state ms (range over forks), allocated MB per iteration and the
ratios to the specialized variant, also for native OCaml (ocamlopt, one process)."""
import argparse
import csv
import os
from pathlib import Path
import statistics
import subprocess
import sys
import tempfile

from probe import HERE, bench, compile_units, measure

SRC = HERE / "abstraction"

# family: [(variant, library units, main unit)], the specialized variant last
FAMILIES = {
    "fold": [("local", [], "fold_local.ml"), ("other unit", ["poly.ml"], "fold_sep.ml"),
             ("hidden callback", [], "fold_dyn.ml"), ("specialized", [], "fold_spec.ml")],
    "heap": [("functor here", [], "heap_local.ml"), ("functor elsewhere", ["heap.ml"], "heap_sep.ml"),
             ("Pqueue.MakeMin", [], "heap_stdlib.ml"), ("specialized", [], "heap_spec.ml")],
    "map": [("user functor", ["avl.ml"], "map_user.ml"), ("Map.Make", [], "map_stdlib.ml"),
            ("specialized", [], "map_spec.ml")],
}


def native(work, units, iters):
    names = [u.name for u in units]
    for u in units:
        (work / u.name).write_text(u.read_text())
    subprocess.run(["ocamlfind", "ocamlopt", "-package", "unix", "-linkpkg", *names, "-o", "native"],
                   cwd=work, check=True, capture_output=True)
    r = subprocess.run([*bench.CAP, work / "native"], cwd=work, env=dict(os.environ, BENCH_ITERS=str(iters)),
                       capture_output=True, text=True, check=True)
    return r.stdout, bench.steady(bench.timings(r.stderr, iters, workload=work.name, language="native"))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--only", default=",".join(FAMILIES))
    ap.add_argument("--forks", type=int, default=4)
    ap.add_argument("--iters", type=int, default=32)
    ap.add_argument("--vms", default="hotspot")
    ap.add_argument("--csv", type=Path)
    a = ap.parse_args()
    vms = a.vms.split(",")
    rows = []
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        for family in a.only.split(","):
            variants = FAMILIES[family]
            builds, natives, expected = {}, {}, None
            for name, libs, main_unit in variants:
                units = [HERE.parent / "bench.ml", *[SRC / l for l in libs], SRC / main_unit]
                key = f"{family}-{len(builds)}"
                work = tmp / ("native-" + key)
                work.mkdir()
                out, natives[name] = native(work, units, a.iters)
                if expected is None:
                    expected = out
                elif out != expected:
                    raise RuntimeError(f"{family}/{name}: native output differs: {out!r} {expected!r}")
                _, builds[name] = compile_units(tmp / key, units, emitter="direct")
            log = tmp / f"{family}.csv"
            with log.open("w") as f:
                measure(family, builds, a.forks, a.iters, expected, vms=vms, out=f)
            with log.open() as f:
                rows += list(csv.DictReader(f))
            report(family, [n for n, _, _ in variants], rows, natives, vms)
    if a.csv:
        with a.csv.open("w", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0]), lineterminator="\n")
            w.writeheader()
            w.writerows(rows)


def report(family, names, rows, natives, vms):
    spec = names[-1]
    for vm in vms:
        def times(n):
            return [float(r["ms"]) for r in rows if r["workload"] == family and r["vm"] == vm and r["variant"] == n]
        def mb(n):
            return statistics.median(int(r["bytes_per_iter"]) for r in rows
                                     if r["workload"] == family and r["vm"] == vm and r["variant"] == n) / 1e6
        ref, ref_mb = statistics.median(times(spec)), mb(spec)
        print(f"\n{family} on {vm}: ms (range), MB/iteration, ratio to {spec}; native ms and ratio")
        for n in names:
            t = times(n)
            m = statistics.median(t)
            print(f"  {n:<18} {m:8.2f} ({min(t):.2f}-{max(t):.2f})  {mb(n):8.1f} MB  {m / ref:5.2f}x time"
                  f"  {mb(n) / ref_mb if ref_mb else float('nan'):5.2f}x bytes"
                  f"   native {natives[n]:7.2f}  {natives[n] / natives[spec]:5.2f}x", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, subprocess.CalledProcessError) as e:
        sys.exit(str(e))
