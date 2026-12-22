#!/usr/bin/env python3
"""Summarizes Renaissance's CSV results (run.sh run) as a Markdown table.

   summarize.py RESULTS_DIR      reads RESULTS_DIR/<jvm>/*.csv, writes RESULTS_DIR/summary.md

For each benchmark and JVM: the median and the minimum of the repetitions' durations after
warm-up (the second half of the repetitions; Renaissance's own default counts are 16 or more for
these benchmarks), in milliseconds. Rows are workloads, columns languages, one table per JVM.
"""
import csv
import json
import statistics
import sys
from pathlib import Path

JVMS = ["graalvm", "hotspot", "openj9"]
LANGS = [("ocaml", "OCaml (ocamljc)"), ("java", "Java"), ("scala", "Scala 3"), ("clojure", "Clojure")]


def load(directory):
    runs = {}
    for path in sorted(directory.glob("*.csv")):
        with open(path, newline="") as f:
            for row in csv.DictReader(f):
                runs.setdefault(row["benchmark"], []).append(int(row["duration_ns"]) / 1e6)
    return runs


def steady(times):
    tail = times[len(times) // 2:] or times
    return statistics.median(tail), min(tail), len(times)


def split(name):
    """mnemonics-ocaml -> (mnemonics, ocaml); an original Renaissance benchmark -> (name, None)."""
    for lang, _ in LANGS:
        if name.endswith("-" + lang):
            return name[: -len(lang) - 1], lang
    return name, None


def vm_line(results, jvm):
    for j in sorted((results / jvm).glob("*.json")):
        try:
            vm = json.loads(j.read_text())["environment"]["vm"]
            return f"{vm['name']} {vm['version']}"
        except (OSError, KeyError, ValueError):
            continue
    return jvm


def main():
    results = Path(sys.argv[1])
    out = []
    for jvm in JVMS:
        if not (results / jvm).is_dir():
            continue
        runs = load(results / jvm)
        if not runs:
            continue
        workloads = {}
        originals = {}
        for name, times in runs.items():
            w, lang = split(name)
            if lang is None:
                originals[w] = steady(times)
            else:
                workloads.setdefault(w, {})[lang] = steady(times)
        out.append(f"### {jvm}: {vm_line(results, jvm)}\n")
        out.append("median ms after warm-up (min); lower is better\n")
        out.append("| workload | " + " | ".join(label for _, label in LANGS) + " | Renaissance's original |")
        out.append("|---|" + "---:|" * (len(LANGS) + 1))
        for w in sorted(set(workloads) | set(originals)):
            cells = []
            for lang, _ in LANGS:
                r = workloads.get(w, {}).get(lang)
                cells.append(f"{r[0]:.0f} ({r[1]:.0f})" if r else "–")
            o = originals.get(w)
            cells.append(f"{o[0]:.0f} ({o[1]:.0f})" if o else "–")
            out.append(f"| {w} | " + " | ".join(cells) + " |")
        out.append("")
    text = "\n".join(out)
    (results / "summary.md").write_text(text)
    print(text)


if __name__ == "__main__":
    main()
