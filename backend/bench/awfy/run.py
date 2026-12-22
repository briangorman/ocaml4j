#!/usr/bin/env python3
"""Are We Fast Yet? (https://github.com/smarr/are-we-fast-yet): its 14 benchmarks in OCaml
(compiled to JVM classes by ocamljc), Java (upstream's, at a pinned commit), Scala 3 and
Clojure, on GraalVM, HotSpot and OpenJ9; ocamlopt runs the OCaml for reference.

Usage: backend/bench/awfy/run.py [--jvms graalvm,hotspot,openj9] [--langs ocaml,java,scala,clojure,native]
       [--only DeltaBlue,Json] [--iterations 100] [--forks 1] [--quick] [--results DIR]

Every port has upstream's harness: `harness BENCHMARK ITERATIONS INNER-ITERATIONS` prints each
iteration's time in microseconds, and the benchmark checks its own result. The inner iterations
are ReBench's (upstream's rebench.conf); the steady state is the median of the second half of
the iterations. Results: results/awfy.csv (every iteration) and results/summary.md, with the
geometric mean of each language's time over Java's, AWFY's usual summary. Every process runs
under scripts/capped.sh.
"""
import argparse
import csv
import math
import os
import shutil
import statistics
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import run as base  # noqa: E402

ROOT = base.ROOT
AWFY_COMMIT = "715573ac44d59a449eea593ceb3709fcb6b0cbf1"
AWFY_DIR = Path(os.environ.get("AWFY_DIR", Path.home() / ".cache/ocaml4j/are-we-fast-yet"))
OUT = ROOT / "backend/_build/awfy"
RESULTS = HERE / "results"

# upstream's rebench.conf: benchmark -> inner iterations ("extra_args")
BENCHMARKS = {
    "DeltaBlue": 12000, "Richards": 100, "Json": 100, "CD": 250, "Havlak": 1500,
    "Bounce": 1500, "List": 1500, "Mandelbrot": 500, "NBody": 250000, "Permute": 1000,
    "Queens": 1000, "Sieve": 3000, "Storage": 1000, "Towers": 600,
}
# --quick: small sizes that the benchmarks still verify (Mandelbrot, NBody, CD and Havlak only
# know the results of some sizes)
QUICK = {
    "DeltaBlue": 100, "Richards": 1, "Json": 1, "CD": 10, "Havlak": 15, "Bounce": 1, "List": 1,
    "Mandelbrot": 30, "NBody": 1, "Permute": 1, "Queens": 1, "Sieve": 1, "Storage": 1, "Towers": 1,
}

JDKS = {
    "graalvm": ("GRAALVM_HOME", "~/.local/opt/graalvm-community-openjdk-25.0.2+10.1"),
    "hotspot": ("HOTSPOT_HOME", "~/.local/opt/jdk-25.0.5.1+2"),
    "openj9": ("OPENJ9_HOME", "~/.local/opt/semeru/jdk-25.0.5.0"),
}
# the same flags for every language: a fixed heap and the three ocaml4j's runtime needs
JVM_FLAGS = ["-Xms2g", "-Xmx2g", "--enable-native-access=ALL-UNNAMED",
             "--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow"]
LANGS = ["ocaml", "java", "scala", "clojure", "native"]
LABELS = {"ocaml": "OCaml (ocamljc)", "java": "Java", "scala": "Scala 3", "clojure": "Clojure",
          "native": "OCaml (ocamlopt)"}
OCAML_UNITS = ["som", "benchmark", "bounce", "lists", "mandelbrot", "permute", "queens", "sieve", "storage",
               "towers", "nbody", "richards", "deltablue", "json_data", "json", "cd", "havlak", "harness"]
CAP = [str(ROOT / "scripts/capped.sh"), "-m", "6G", "-t", "1800"]


def sh(cmd, stage, **kw):
    return base.checked(cmd, workload="AWFY", language=stage, stage="build", **kw)


def jdk(name):
    var, default = JDKS[name]
    home = Path(os.environ.get(var, os.path.expanduser(default)))
    if not (home / "bin/java").exists():
        raise RuntimeError(f"{name}: no JDK at {home} (set {var})")
    return home


def fetch_awfy():
    if not (AWFY_DIR / ".git").exists():
        sh(["git", "clone", "-q", "https://github.com/smarr/are-we-fast-yet.git", str(AWFY_DIR)], "fetch")
    head = sh(["git", "-C", str(AWFY_DIR), "rev-parse", "HEAD"], "fetch").stdout.strip()
    if head != AWFY_COMMIT:
        sh(["git", "-C", str(AWFY_DIR), "fetch", "-q", "origin"], "fetch")
        sh(["git", "-C", str(AWFY_DIR), "checkout", "-q", AWFY_COMMIT], "fetch")


def peers_classpath():
    cpfile = OUT / "peers.cp"
    if not cpfile.exists():
        sh(CAP + ["mvn", "-q", "-f", str(HERE.parent / "peers-pom.xml"), "dependency:build-classpath",
                  f"-Dmdep.outputFile={cpfile}"], "Scala 3 and Clojure")
    return cpfile.read_text().strip()


def build(langs):
    """Builds each language's harness; returns the commands that run it, by language, without the JVM."""
    OUT.mkdir(parents=True, exist_ok=True)
    cmds = {}
    if "java" in langs:
        fetch_awfy()
        d = OUT / "java"
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir()
        sources = sorted(map(str, (AWFY_DIR / "benchmarks/Java/src").rglob("*.java")))
        sh(CAP + ["javac", "--release", "21", "-nowarn", "-d", str(d), *sources], "Java")
        cmds["java"] = ["-cp", str(d), "Harness"]
    if "scala" in langs or "clojure" in langs:
        cp = peers_classpath()
    if "scala" in langs:
        d = OUT / "scala"
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir()
        sh(CAP + ["java", "-cp", cp, "dotty.tools.dotc.Main", "-color:never", "-java-output-version", "21",
                  "-d", str(d), "-classpath", cp, *map(str, sorted((HERE / "scala").glob("*.scala")))], "Scala 3")
        cmds["scala"] = ["-cp", f"{cp}:{d}", "awfy.Harness"]
    if "clojure" in langs:
        cmds["clojure"] = ["-cp", f"{cp}:{HERE / 'clojure'}", "clojure.main", "-m", "awfy.harness"]
    if "ocaml" in langs or "native" in langs:
        d = OUT / "ocaml"
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir()
        for u in OCAML_UNITS:
            shutil.copyfile(HERE / "ocaml" / f"{u}.ml", d / f"{u}.ml")
        files = [str(d / f"{u}.ml") for u in OCAML_UNITS]
        if "native" in langs:
            sh(CAP + base.opam("ocamlfind", "ocamlopt", "-package", "unix", "-linkpkg", *files,
                               "-o", str(d / "harness.exe")), "ocamlopt", cwd=d)
            cmds["native"] = [str(d / "harness.exe")]
        if "ocaml" in langs:
            std = base.standard_library(None)
            sh([str(ROOT / "backend/jc.sh"), str(std), str(d / "jvm"), *files], "ocamljc")
            cmds["ocaml"] = ["-cp", f"{base.core_classpath()}:{std / 'classes'}:{d / 'jvm/classes'}", "Main"]
    return cmds


def run_one(cmd, bench, iterations, inner, label):
    result = subprocess.run(CAP + cmd + [bench, str(iterations), str(inner)], capture_output=True, text=True)
    prefix = f"{bench}: iterations=1 runtime: "
    times = [int(line[len(prefix):-2]) for line in result.stdout.splitlines()
             if line.startswith(prefix) and line.endswith("us")]
    if result.returncode != 0 or len(times) != iterations:
        tail = (result.stdout + result.stderr).strip()[-1500:]
        raise RuntimeError(f"{bench} ({label}): status {result.returncode}, {len(times)} of {iterations} "
                           f"iterations\n{tail}")
    return times


def steady(times):
    return statistics.median(times[len(times) // 2:])


def geomean(xs):
    return math.exp(sum(map(math.log, xs)) / len(xs)) if xs else float("nan")


def summarize(rows, jvms, langs, benches):
    """rows: (jvm, lang, bench, fork, iteration, us). Markdown tables, one per JVM, in ms."""
    samples = {}
    for jvm, lang, bench, fork, _, us in rows:
        samples.setdefault((jvm, lang, bench), {}).setdefault(fork, []).append(us)
    st = {k: statistics.median(steady(t) for t in forks.values()) / 1000 for k, forks in samples.items()}
    out = []
    jvm_langs = [l for l in langs if l != "native"]
    for jvm in jvms:
        cols = jvm_langs + (["native"] if "native" in langs else [])
        out.append(f"### {jvm}\n")
        out.append("median ms per iteration after warm-up (the second half of the iterations); lower is better\n")
        out.append("| benchmark | " + " | ".join(LABELS[l] for l in cols) + " |")
        out.append("|---|" + "---:|" * len(cols))
        for b in benches:
            jvm_times = [st.get((jvm, l, b)) for l in jvm_langs]
            best = min((t for t in jvm_times if t is not None), default=None)
            cells = []
            for l in cols:
                t = st.get((jvm if l != "native" else "native", l, b))
                cell = "–" if t is None else f"{t:.2f}"
                cells.append(f"**{cell}**" if t is not None and t == best and l != "native" else cell)
            out.append(f"| {b} | " + " | ".join(cells) + " |")
        if "java" in langs:
            out.append("| **geometric mean, ÷ Java** | " + " | ".join(
                ratio_cell(st, jvm, l, benches) for l in cols) + " |")
        out.append("")
    return "\n".join(out)


def ratio_cell(st, jvm, lang, benches):
    src = "native" if lang == "native" else jvm
    rs = [st[(src, lang, b)] / st[(jvm, "java", b)] for b in benches
          if (src, lang, b) in st and (jvm, "java", b) in st]
    return f"{geomean(rs):.2f}×" if len(rs) == len(benches) else "–"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--jvms", default="graalvm,hotspot")  # openj9: opt-in, not a target
    ap.add_argument("--langs", default=",".join(LANGS))
    ap.add_argument("--only", default="", help="benchmarks, comma-separated (default: all 14)")
    ap.add_argument("--iterations", type=int, default=100, help="iterations per process (ReBench's for fast VMs)")
    ap.add_argument("--forks", type=int, default=1, help="processes per benchmark, language and JVM")
    ap.add_argument("--quick", action="store_true", help="small inner iterations, to check the ports")
    ap.add_argument("--results", type=Path, default=RESULTS)
    a = ap.parse_args()
    jvms = [j for j in a.jvms.split(",") if j]
    langs = [l for l in a.langs.split(",") if l]
    benches = [b for b in BENCHMARKS if not a.only or b in a.only.split(",")]
    for l in langs:
        if l not in LANGS:
            ap.error(f"unknown language {l}")
    homes = {j: jdk(j) for j in jvms}
    cmds = build(langs)
    a.results.mkdir(parents=True, exist_ok=True)
    rows = []

    def record(jvm, lang, bench, fork, times):
        rows.extend((jvm, lang, bench, fork, i + 1, us) for i, us in enumerate(times))
        print(f"  {bench:<11} {LABELS[lang]:<17} {steady(times) / 1000:9.2f} ms", flush=True)

    for bench in benches:
        inner = (QUICK if a.quick else BENCHMARKS)[bench]
        if "native" in langs:
            for fork in range(a.forks):
                record("native", "native", bench, fork, run_one(cmds["native"], bench, a.iterations, inner, "ocamlopt"))
    for jvm in jvms:
        java = str(homes[jvm] / "bin/java")
        print(f"== {jvm}: {subprocess.run([java, '-version'], capture_output=True, text=True).stderr.splitlines()[1]}")
        for bench in benches:
            inner = (QUICK if a.quick else BENCHMARKS)[bench]
            for lang in langs:
                if lang == "native":
                    continue
                for fork in range(a.forks):
                    record(jvm, lang, bench, fork,
                           run_one([java, *JVM_FLAGS, *cmds[lang]], bench, a.iterations, inner, f"{lang}, {jvm}"))
    with open(a.results / "awfy.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["jvm", "language", "benchmark", "fork", "iteration", "microseconds"])
        w.writerows(rows)
    text = summarize(rows, jvms, langs, benches)
    (a.results / "summary.md").write_text(text)
    print(text)


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as error:
        raise SystemExit(str(error)) from None
