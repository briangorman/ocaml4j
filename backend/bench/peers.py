#!/usr/bin/env python3
"""OCaml on the JVM (ocamljc) against the JVM's other languages: the same programs in Java,
Scala 3 and Clojure (java/, scala/, clojure/ here), and ocamlopt for reference. All JVM programs
run on the same JDK with the same heap; every output is checked against ocamlopt's.

Usage: backend/bench/peers.py [--iters 12] [--forks 1] [--cold-runs 0] [--only a,b]
       [--md FILE] [--java PATH] [--std DIR] [--tag NAME]
--java runs the JVM programs on another JDK (e.g. a stock OpenJDK with HotSpot's C2 compiler);
they are compiled on the JDK on PATH either way.
The Scala 3 compiler and Clojure come from Maven Central (peers-pom.xml). Every process runs
under scripts/capped.sh."""
import argparse
import os
import shutil
import sys
from pathlib import Path
from statistics import median

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run as base  # noqa: E402

HERE, ROOT, SUITE = base.HERE, base.ROOT, base.SUITE
PROGRAMS = ["fib", "binarytrees", "nbody", "spectralnorm", "fannkuch", "mapfunctor", "hashtbl", "polylist",
            "knucleotide", "boyer", "parallelwordcount", "higherorder", "jsoncli"]
WHAT = {
    "fib": "recursive calls",
    "binarytrees": "allocation, GC",
    "nbody": "float arithmetic, mutable records",
    "spectralnorm": "float arrays, small calls",
    "fannkuch": "int arrays",
    "mapfunctor": "persistent balanced-tree map",
    "hashtbl": "hash table with int keys",
    "polylist": "map/filter/fold over lists",
    "knucleotide": "byte strings and hash-table updates",
    "boyer": "symbolic term rewriting",
    "parallelwordcount": "worker-local maps and merge",
    "higherorder": "function dispatch and closure allocation",
    "jsoncli": "parse, filter, and aggregate JSON lines",
}
VARIANTS = {
    "parallelwordcount": ("BENCH_WORKERS", ("1", "2", "4")),
    "higherorder": ("BENCH_CALL_MODE", ("known", "dynamic", "escaping")),
}
JVM = ["java", "-Xmx4g"]


def peers_cp(out):
    cpfile = out / "peers.cp"
    if not cpfile.exists():
        base.checked(base.CAP + ["mvn", "-q", "-f", str(HERE / "peers-pom.xml"), "dependency:build-classpath",
                                 f"-Dmdep.outputFile={cpfile}"],
                     workload="benchmark suite", language="Scala 3 and Clojure", stage="resolve dependencies")
    return cpfile.read_text().strip()


def measure(cmd, iters, forks, *, workload, language, environment=None, reference=None):
    samples = []
    for _ in range(forks):
        output, timings, _ = base.run(cmd, iters, workload=workload, language=language,
                                      environment=environment)
        if reference is None:
            reference = output
        base.check_output(output, reference, workload=workload, language=language)
        samples.append(base.steady(timings))
    return reference, (median(samples), min(samples), max(samples))


def measure_cold(cmd, runs, *, workload, language, environment, reference):
    samples = []
    memory = []
    for _ in range(runs):
        result = base.checked(
            base.CAP + [sys.executable, str(HERE / "cold.py"), *cmd],
            workload=workload, language=language, stage="cold run",
            env=dict(os.environ, **environment, BENCH_ITERS="1", LC_ALL="C"),
        )
        base.check_output(result.stdout, reference, workload=workload, language=language)
        metrics = [line.split()[1:] for line in result.stderr.splitlines() if line.startswith("peer-cold ")]
        if len(metrics) != 1 or len(metrics[0]) != 2:
            raise RuntimeError(f"{workload} ({language}): missing cold-process metrics")
        elapsed, rss = map(float, metrics[0])
        samples.append(elapsed)
        memory.append(rss)
    return median(samples), min(samples), max(samples), median(memory)


def timing_cell(timing, forks):
    middle, low, high = timing
    return f"{middle:.1f}" if forks == 1 else f"{middle:.1f} [{low:.1f}–{high:.1f}]"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--iters", type=int, default=12)
    ap.add_argument("--forks", type=int, default=1, help="independent processes per steady-state result")
    ap.add_argument("--cold-runs", type=int, default=0, help="fresh JSON CLI processes (Linux and macOS)")
    ap.add_argument("--only", default="")
    ap.add_argument("--md", default="", help="also write the table to this markdown file")
    ap.add_argument("--java", default="java", help="the java that runs the JVM programs")
    ap.add_argument("--std", type=Path, help="compiled OCaml standard library directory")
    ap.add_argument("--tag", default="", help="name of this configuration's build directory")
    a = ap.parse_args()
    names = base.selected_programs(ap, PROGRAMS, a.only, a.iters)
    if a.forks < 1 or a.cold_runs < 0:
        ap.error("--forks must be positive and --cold-runs must be nonnegative")
    if a.cold_runs and ("jsoncli" not in names or sys.platform not in ("linux", "darwin")
                        or not Path("/usr/bin/time").is_file()):
        ap.error("--cold-runs requires jsoncli and /usr/bin/time on Linux or macOS")
    out = ROOT / ("backend/_build/bench-peers" + (f"-{a.tag}" if a.tag else ""))
    out.mkdir(parents=True, exist_ok=True)
    std = base.standard_library(a.std)
    core = base.core_classpath()
    cp = peers_cp(out)

    # the Scala programs, compiled once
    sc = out / "scala-classes"
    if sc.exists():
        shutil.rmtree(sc)
    sc.mkdir()
    base.checked(base.CAP + ["java", "-cp", cp, "dotty.tools.dotc.Main", "-color:never", "-d", str(sc),
                             "-classpath", cp, *map(str, sorted((HERE / "scala").glob("*.scala")))],
                 workload="benchmark suite", language="Scala 3", stage="compile")
    base.checked(base.CAP + base.opam("ocamlopt", "-c", "-I", "+unix", "-o", str(out / "bench.cmx"),
                                      str(SUITE / "bench.ml")),
                 workload="benchmark suite", language="ocamlopt", stage="compile driver")

    rows = []
    cold_rows = []
    for n in names:
        src_ml = next(p for p in [HERE / "programs" / f"{n}.ml", SUITE / "programs" / f"{n}.ml"] if p.exists())
        d = out / n
        if d.exists():
            shutil.rmtree(d)
        d.mkdir()
        src = d / f"b_{n}.ml"
        shutil.copyfile(src_ml, src)
        nat = d / f"{n}.exe"
        base.checked(base.CAP + base.opam("ocamlopt", "-I", str(out), "-I", "+unix", "unix.cmxa",
                                          str(out / "bench.cmx"), str(src), "-o", str(nat)),
                     cwd=d, workload=n, language="ocamlopt", stage="compile")
        shutil.copyfile(HERE / "bench.ml", d / "bench.ml")
        base.checked([str(ROOT / "backend/jc.sh"), str(std), str(d / "jvm"), str(d / "bench.ml"), str(src)],
                     workload=n, language="ocamljc", stage="compile")
        jd = d / "java"
        jd.mkdir()
        base.checked(base.CAP + ["javac", "-d", str(jd), str(HERE / "java" / f"{n}.java")],
                     workload=n, language="Java", stage="compile")

        cmds = {
            "ocamlopt": [str(nat)],
            "ocamljc": ["java", *base.JAVA_FLAGS, "-cp", f"{core}:{std / 'classes'}:{d / 'jvm/classes'}", "Main"],
            "java": [*JVM, "-cp", str(jd), n],
            "scala 3": [*JVM, "-cp", f"{cp}:{sc}", n],
            "clojure": [*JVM, "-cp", cp, "clojure.main", "-i", str(HERE / "clojure/bench.clj"),
                        str(HERE / "clojure" / f"{n}.clj")],
        }
        cmds = {l: ([a.java, *c[1:]] if c[0] == "java" else c) for l, c in cmds.items()}
        if n in VARIANTS:
            key, values = VARIANTS[n]
            variants = [(f"{n}/{value}", {key: value}) for value in values]
        else:
            variants = [(n, base.fixture_environment(n, d))]

        for label, environment in variants:
            reference = None
            timings = {}
            for lang, cmd in cmds.items():
                reference, timings[lang] = measure(cmd, a.iters, a.forks, workload=label,
                                                   language=lang, environment=environment, reference=reference)
            rows.append((label, WHAT[n], timings))
            if n == "jsoncli" and a.cold_runs:
                for lang, cmd in cmds.items():
                    timing = measure_cold(cmd, a.cold_runs, workload=label, language=lang,
                                          environment=environment, reference=reference)
                    cold_rows.append((lang, timing))

    langs = ["ocamlopt", "ocamljc", "java", "scala 3", "clojure"]
    width = 25 if a.forks > 1 else 9
    print(f"{'program':<23} " + " ".join(f"{lang:>{width}}" for lang in langs) + "   (ms, steady state)")
    for label, _, res in rows:
        print(f"{label:<23} " + " ".join(f"{timing_cell(res[lang], a.forks):>{width}}" for lang in langs))

    cold_table = []
    if cold_rows:
        cold_table = ["## JSON CLI, fresh process", "",
                      "| language | wall time (ms) | peak RSS (MiB) |", "|---|---:|---:|"]
        for lang, (middle, low, high, rss) in cold_rows:
            cold_table.append(f"| {lang} | {timing_cell((middle, low, high), a.cold_runs)} | {rss:.1f} |")
        print("\n" + "\n".join(cold_table))

    if a.md:
        langs = ["ocamljc", "java", "scala 3", "clojure", "ocamlopt"]
        lines = ["| program | measures | " + " | ".join(langs) + " | ocamljc ÷ java |",
                 "|---|---|" + "---:|" * (len(langs) + 1)]
        for label, description, res in rows:
            best = min(res[lang][0] for lang in langs if lang != "ocamlopt")
            cells = [timing_cell(res[lang], a.forks) for lang in langs]
            cells = [f"**{cell}**" if res[lang][0] == best else cell for lang, cell in zip(langs, cells)]
            ratio = base.ratio(res["ocamljc"][0], res["java"][0]).replace("x", "×")
            lines.append(f"| {label} | {description} | " + " | ".join(cells) + f" | {ratio} |")
        if cold_table:
            lines += ["", *cold_table]
        Path(a.md).write_text("\n".join(lines) + "\n")
        print(f"wrote {a.md}")


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as error:
        raise SystemExit(str(error)) from None
