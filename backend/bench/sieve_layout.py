"""Isolate representation costs in AWFY Sieve. Requires an existing awfy/run.py build.

These rewrites are valid ONLY for this closed workload. The benchmark flag array
never escapes. No production compiler or benchmark source is modified.
"""
import csv
import os
from pathlib import Path
import re
import statistics
import subprocess
import sys
import tempfile

from awfy import run as suite


def specialize(source, kind):
    if kind == "control":
        return source
    literal = "true" if kind == "boolean" else "1L"
    zero = "false" if kind == "boolean" else "0L"
    suffix = "" if kind == "boolean" else " != 0L"
    source, gets = re.subn(r"Rt.(?:ageti|getFlag)\(flags_1, (.*)\) != 0L",
                           rf"(({kind}[])flags_1)[\1]{suffix}", source)
    source, sets = re.subn(r"Rt.(?:aseti|setFlag)\(flags_1, (.*), 0L\);",
                           rf"(({kind}[])flags_1)[\1] = {zero};", source)
    make = "org.ocaml4j.core.prims.ArrayPrims.makeVect(LC_5000, Long.valueOf(1L))"
    if "Rt.makeFlags(" in source:
        make = "Rt.makeFlags(LC_5000, Long.valueOf(1L))"
    if gets != 2 or sets != 2 or source.count(make) != 1:
        raise ValueError("generated Sieve changed, check the rewrites")
    return source.replace(make, "flags()").rstrip()[:-1] + f"""
private static {kind}[] flags() {{
    {kind}[] a = new {kind}[5000];
    java.util.Arrays.fill(a, {literal});
    return a;
}}
}}
"""


def main(work):
    std = suite.base.standard_library(None)
    jvm = suite.OUT / "ocaml/jvm"
    cp = os.pathsep.join([suite.base.core_classpath(), str(std / "classes"), str(jvm / "classes")])
    backend = suite.ROOT / "backend"
    subprocess.run([backend / "_build/default/ocamljc.exe", "-jvm-emitter", "java",
                    "-nostdlib", "-nocwd", "-w", "-a", "-I", std, "-I", jvm, "-d", work,
                    "-prims", backend / "_build/prims.tsv", suite.HERE / "ocaml/sieve.ml"], check=True)
    src = work / "M_Sieve.java"
    source = src.read_text()
    modes = ["control", "long", "boolean"]
    for mode in modes:
        src.write_text(specialize(source, mode))
        subprocess.run(["javac", "-cp", cp, "-d", work / mode, src,
                        backend / "bench/EmitterProbe.java"], check=True)
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["vm", "fork", "layout", "median_ms", "allocated_bytes", "gc_ms"])
    for vm in ("graalvm", "hotspot"):
        var, default = suite.JDKS[vm]
        java = Path(os.environ.get(var, default)).expanduser() / "bin/java"
        for fork in range(3):
            for mode in modes[fork:] + modes[:fork]:
                p = subprocess.run([java, *suite.JVM_FLAGS, "-cp", str(work / mode) + os.pathsep + cp,
                                    "EmitterProbe", "Sieve", "40", "3000"],
                                   capture_output=True, text=True, check=True)
                times = list(map(int, re.findall(r"runtime: (\d+)us", p.stdout)))
                metrics = re.search(r"METRICS (\d+) (\d+)", p.stderr)
                if len(times) != 40 or not metrics:
                    raise RuntimeError(p.stdout[-500:] + p.stderr)
                out.writerow([vm, fork, mode, statistics.median(times[20:]) / 1000, *metrics.groups()])
                sys.stdout.flush()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        main(Path(tmp))
