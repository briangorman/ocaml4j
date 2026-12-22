"""Helpers for closed-workload functor layout experiments."""
import csv
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import run as bench
from awfy.run import BENCHMARKS, JDKS


def compile_units(root, files, transform=None, *, compiler=None, emitter="java"):
    root.mkdir()
    units = []
    for path in files:
        unit = root / path.name
        shutil.copy(path, unit)
        if transform:
            unit.write_text(transform(unit.name, unit.read_text()))
        units.append(unit)
    std = bench.standard_library(None)
    gen = root / "jvm"
    subprocess.run([bench.ROOT / "backend/jc.sh", std, gen, *units], check=True,
                   env=dict(os.environ, OCAMLJC_FLAGS="-jvm-emitter " + emitter,
                            **({"OCAMLJC": str(compiler)} if compiler else {})))
    cp = f"{gen}/classes:{bench.core_classpath()}:{std}/classes"
    subprocess.run(["javac", "-cp", cp, "-d", gen / "classes", HERE / "Measure.java",
                    HERE / "PersistentMap.java"], check=True)
    return gen, cp


def recompile(gen, cp, version, filename, source):
    out = gen / version
    out.mkdir(exist_ok=True)
    java = out / filename
    java.write_text(source)
    subprocess.run(["javac", "-d", out, "-cp", cp, java], check=True)
    return f"{out}:{cp}"


def measure(name, builds, forks, iters, expected=None, vms=("graalvm", "hotspot"), out=None):
    if min(forks, iters) < 1:
        raise ValueError("forks and iterations must be positive")
    out = out or sys.stdout
    writer = csv.writer(out, lineterminator="\n")
    writer.writerow(["workload", "vm", "fork", "variant", "ms", "bytes_per_iter", "gc_ms"])
    for vm in vms:
        var, default = JDKS[vm]
        java = Path(os.getenv(var, default)).expanduser() / "bin/java"
        for fork in range(forks):
            variants = list(builds)
            start = fork % len(variants)
            for version in variants[start:] + variants[:start]:
                cmd = [*bench.CAP, java, *bench.JAVA_FLAGS[:-1], "-Xms2g", "-Xmx2g",
                       "-cp", builds[version], "Measure"]
                label = dict(workload=name, language=f"{vm}/{version}")
                if name in BENCHMARKS:
                    cmd += [name, str(iters), str(BENCHMARKS[name])]
                r = bench.checked(cmd, env=dict(os.environ, BENCH_ITERS=str(iters)), stage="run", **label)
                if name in BENCHMARKS:
                    times = [int(t) / 1000 for t in re.findall(
                        rf"^{name}: iterations=1 runtime: (\d+)us$", r.stdout, re.M)]
                    if len(times) != iters:
                        raise ValueError(r.stdout[-500:])
                else:
                    bench.check_output(r.stdout, expected, **label)
                    times = bench.timings(r.stderr, iters, **label)
                allocated = int(re.search(r"bytes (\d+)", r.stderr)[1])
                gc = int(re.search(r"gc \d+ (\d+)", r.stderr)[1])
                writer.writerow([name, vm, fork, version, round(bench.steady(times), 4), allocated // iters, gc])
                out.flush()


def reference(root, source):
    """Use native OCaml and the unmodified library as the output oracle."""
    shutil.copy(HERE.parent / "bench.ml", root)
    (root / "work.ml").write_text(source)
    subprocess.run(["ocamlopt", "-I", "+unix", "unix.cmxa", "bench.ml", "work.ml", "-o", "oracle"],
                   cwd=root, check=True)
    return subprocess.run([root / "oracle"], env=dict(os.environ, BENCH_ITERS="1"), cwd=root,
                          capture_output=True, text=True, check=True).stdout
