#!/usr/bin/env python3
"""Compares two builds of ocamljc (compiler, runtime and standard library together) on the bench
suite's programs and Are We Fast Yet, on GraalVM and HotSpot, alternating them in fresh JVMs.

  backend/bench/compare.py --save DIR                     # keep the current build as a baseline
  backend/bench/compare.py --base DIR [--only a,b] [--vms hotspot] [--forks 3] [--iters 60] [--csv FILE]

A name is a program of the bench suite (polylist) or an AWFY benchmark (Queens); `suite` and
`awfy` (both by default) select all of either. A fork's time is the median of the second half of
its iterations. The table gives the median and range over forks, and `*` where the two builds'
ranges do not overlap. Allocation is the heap that collections reclaimed, per iteration (from the
GC log: approximate, and 0 without a collection). Run it on a quiet machine."""
import argparse, csv, math, os, re, shutil, statistics, subprocess, sys
from pathlib import Path

import run as base
from awfy.run import BENCHMARKS, OCAML_UNITS

HERE, ROOT = base.HERE, base.ROOT
OCAMLJC = ROOT / "backend/_build/default/ocamljc.exe"
OUT = ROOT / "backend/_build/compare"
JVM_FLAGS = [*base.JAVA_FLAGS[:-1], "-Xms2g", "-Xmx2g"]


def core_jar():
    version = (ROOT / "core/target/classes/META-INF/ocaml4j/version").read_text().strip()
    return ROOT / f"core/target/ocaml4j-core-{version}.jar"


def programs():
    found = {p.stem: p for p in (base.SUITE / "programs").glob("*.ml")}
    found.update({p.stem: p for p in (HERE / "programs").glob("*.ml")})
    return found


def save(directory):
    directory.mkdir(parents=True)
    shutil.copy(OCAMLJC, directory / "ocamljc.exe")
    shutil.copy(core_jar(), directory / "core.jar")
    shutil.copytree(base.standard_library(None), directory / "std")  # (writes prims.tsv first)
    shutil.copy(ROOT / "backend/_build/prims.tsv", directory / "prims.tsv")


def compile_(build, name, sources):
    d = OUT / build.name / name
    shutil.rmtree(d, ignore_errors=True)
    d.mkdir(parents=True)
    files = [shutil.copy(src, d / dst) for src, dst in sources]
    base.checked([str(ROOT / "backend/jc.sh"), str(build / "std"), str(d / "jvm"), *map(str, files)],
                 env=dict(os.environ, OCAMLJC=str(build / "ocamljc.exe"), OCAMLJC_PRIMS=str(build / "prims.tsv")),
                 workload=name, language=build.name, stage="compile")
    return d / "jvm/classes"


def run_one(java, build, classes, name, iters, cpus, environment):
    log = OUT / "gc.log"
    cp = base.core_classpath().replace(str(core_jar()), str(build / "core.jar"))
    awfy = name in BENCHMARKS
    cmd = [*base.CAP, *(["taskset", "-c", cpus] if cpus else []), java, *JVM_FLAGS, f"-Xlog:gc:file={log}",
           "-cp", f"{cp}:{build / 'std/classes'}:{classes}", "Main",
           *([name, str(iters), str(BENCHMARKS[name])] if awfy else [])]
    r = base.checked(cmd, env=dict(os.environ, BENCH_ITERS=str(iters), **environment),
                     workload=name, language=build.name, stage="run")
    if awfy:
        times = [int(t) / 1000 for t in re.findall(r": iterations=1 runtime: (\d+)us", r.stdout)]
        output = None
    else:
        times = [float(line.split()[2]) for line in r.stderr.splitlines() if line.startswith("iter ")]
        output = r.stdout
    if len(times) != iters:
        raise RuntimeError(f"{name} ({build.name}): {len(times)} of {iters} iterations")
    reclaimed = sum(int(a) - int(b) for a, b in re.findall(r"(\d+)M->(\d+)M", log.read_text()))
    return statistics.median(times[len(times) // 2:]), reclaimed / iters, output


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--save", type=Path, metavar="DIR")
    ap.add_argument("--base", type=Path, metavar="DIR")
    ap.add_argument("--only", default="suite,awfy")
    ap.add_argument("--forks", type=int, default=3)
    ap.add_argument("--iters", type=int, default=60)
    ap.add_argument("--cpus", default="0-5", help="CPU set for taskset; empty for none")
    ap.add_argument("--vms", default="graal,hotspot", help="JVMs to run on: graal, hotspot or both")
    ap.add_argument("--csv", type=Path)
    a = ap.parse_args()
    if a.save:
        return save(a.save)
    if not a.base:
        ap.error("give --base (see --save)")
    progs = programs()
    names = []
    for n in a.only.split(","):
        names += sorted(progs) if n == "suite" else list(BENCHMARKS) if n == "awfy" else [n]
    unknown = [n for n in names if n not in progs and n not in BENCHMARKS]
    if unknown:
        ap.error("unknown benchmark: " + ", ".join(unknown))
    shutil.rmtree(OUT, ignore_errors=True)
    candidate = OUT / "candidate-build"
    save(candidate)
    builds = {"base": a.base.resolve(), "new": candidate}
    vms = {"graal": os.environ.get("GRAALVM_HOME") or os.environ["JAVA_HOME"],
           "hotspot": os.environ.get("HOTSPOT_HOME", os.path.expanduser("~/.local/opt/jdk-25.0.5.1+2"))}
    vms = {vm: vms[vm] for vm in a.vms.split(",")}
    awfy = {}
    if any(n in BENCHMARKS for n in names):
        sources = [(HERE / "awfy/ocaml" / f"{u}.ml", f"{u}.ml") for u in OCAML_UNITS]
        awfy = {k: compile_(b, "awfy", sources) for k, b in builds.items()}
    rows, ratios = [], {}
    for n in names:
        environment = {}
        classes = awfy
        if n in progs:
            classes = {k: compile_(b, n, [(HERE / "bench.ml", "bench.ml"), (progs[n], f"b_{n}.ml")])
                       for k, b in builds.items()}
            environment = base.fixture_environment(n, OUT)
        for vm, home in vms.items():
            got, outputs = {"base": [], "new": []}, set()
            for fork in range(a.forks):
                for k in ("base", "new") if fork % 2 == 0 else ("new", "base"):
                    ms, mb, output = run_one(f"{home}/bin/java", builds[k], classes[k], n, a.iters, a.cpus, environment)
                    got[k].append((ms, mb))
                    outputs.add(output)
                    rows.append((n, vm, k, fork, f"{ms:.3f}", f"{mb:.1f}"))
            if len(outputs) != 1:
                raise RuntimeError(f"{n} ({vm}): the builds' outputs differ")
            old, new = ([x for x, _ in got[k]] for k in ("base", "new"))
            ratio = statistics.median(new) / statistics.median(old)
            ratios.setdefault(vm, []).append(ratio)
            show = lambda xs: f"{statistics.median(xs):8.2f} ({min(xs):.2f}-{max(xs):.2f})"
            mb = [statistics.median(x for _, x in got[k]) for k in ("base", "new")]
            apart = max(new) < min(old) or max(old) < min(new)
            print(f"{n:<18}{vm:<8}{show(old)} -> {show(new)}  {ratio:.3f}{'*' if apart else ' '}"
                  f"  {mb[0]:.1f} -> {mb[1]:.1f} MB", flush=True)
            if a.csv:
                with a.csv.open("w", newline="") as f:
                    w = csv.writer(f, lineterminator="\n")
                    w.writerow(["benchmark", "jvm", "build", "fork", "ms", "reclaimed_mb_per_iteration"])
                    w.writerows(rows)
    for vm, rs in ratios.items():
        print(f"{vm} geometric mean {math.exp(sum(map(math.log, rs)) / len(rs)):.3f}")


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as error:
        sys.exit(str(error))
