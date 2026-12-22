"""Measure upper bounds only. Removing polls and exception tests is unsafe in general."""
import argparse
import csv
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import tempfile

import run as bench
from awfy.run import BENCHMARKS, JDKS, OCAML_UNITS, run_one


def variant(src, version):
    if version == "control":
        return src
    if version == "countdown":
        src, counters = re.subn(r"int (poll\d+) = 0;", r"int \1 = 1024;", src)
        src, count = re.subn(r"if \(\(\+\+(poll\d+) & 1023\) == 0\) Rt.poll\(\);",
                             r"if (--\1 == 0) { \1 = 1024; Rt.poll(); }", src)
        if count != counters:
            raise ValueError("unexpected poll counter")
    elif version == "poll":
        src, count = re.subn(r"if \(\(\+\+poll\d+ & 1023\) == 0\) Rt.poll\(\);", "", src)
    else:
        src, count = re.subn(r"if \(r\d+ instanceof OCamlException\) return [^;]+;", "", src)
        src = re.sub(r"if \(r\d+ == Rt.RAISED\) \{\nObject x\d+ = Rt.takeRaised\(\);\n"
                     r"if \(x\d+ != null\) return Rt.raiseLong\(x\d+\);\n\}", "", src)
        if "Rt.RAISED" in src:
            raise ValueError("unrecognized sentinel test")
    if not count:
        raise ValueError("no " + version + " sites")
    return src


def run(tmp, countdown):
    std = bench.standard_library(None)
    gen = tmp / "jvm"
    files = [shutil.copy(bench.HERE / "awfy/ocaml" / (name + ".ml"), tmp) for name in OCAML_UNITS]
    subprocess.run([bench.ROOT / "backend/jc.sh", std, gen, *files], check=True,
                   env=dict(os.environ, OCAMLJC_FLAGS="-jvm-emitter java"))
    cp = f"{bench.core_classpath()}:{std}/classes:{gen}/classes"
    writer = csv.writer(sys.stdout, lineterminator="\n")
    writer.writerow(["benchmark", "vm", "fork", "version", "ms"])
    for name in ["List", "Towers", "Queens"]:
        filename = "M_Lists.java" if name == "List" else f"M_{name}.java"
        versions = ["control", "poll"]
        if name != "Queens":  # no exception-result checks in Queens
            versions.append("exception")
        if countdown:
            versions = ["control", "countdown"]
        for version in versions:
            out = tmp / version
            out.mkdir(exist_ok=True)
            src = out / filename
            src.write_text(variant((gen / filename).read_text(), version))
            subprocess.run(["javac", "-cp", cp, "-d", out, src], check=True)
        for vm in ("graalvm", "hotspot"):
            var, default = JDKS[vm]
            java = Path(os.getenv(var, default)).expanduser() / "bin/java"
            for fork in range(3):
                offset = fork % len(versions)
                for version in versions[offset:] + versions[:offset]:
                    cmd = [java, *bench.JAVA_FLAGS[:-1], "-Xms2g", "-Xmx2g",
                           "-cp", f"{tmp/version}:{cp}", "Main"]
                    times = run_one(cmd, name, 100, BENCHMARKS[name], f"{vm}/{version}")
                    writer.writerow([name, vm, fork, version, statistics.median(times[50:]) / 1000])
                    sys.stdout.flush()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--countdown", action="store_true", help="preserve poll frequency using a countdown")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        run(Path(directory), args.countdown)
