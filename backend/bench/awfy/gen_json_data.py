#!/usr/bin/env python3
"""Writes Are We Fast Yet's Json input (the rapBenchmarkMinified string of Json.java) as
ocaml/json_data.ml, scala/JsonData.scala and clojure/awfy/json_data.clj.

    gen_json_data.py [JSON_JAVA]

JSON_JAVA defaults to the checkout run.py makes (~/.cache/ocaml4j/are-we-fast-yet)."""
import os
import re
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
awfy = Path(os.environ.get("AWFY_DIR", Path.home() / ".cache/ocaml4j/are-we-fast-yet"))
json_java = Path(sys.argv[1]) if len(sys.argv) > 1 else awfy / "benchmarks/Java/src/Json.java"

src = json_java.read_text()
lit = re.search(r'rapBenchmarkMinified\s*=\s*"((?:[^"\\]|\\.)*)"\s*;', src, re.S).group(1)
unescape = {'"': '"', '\\': '\\', 'n': '\n', 't': '\t', '/': '/'}
s = re.sub(r'\\(.)', lambda m: unescape[m.group(1)], lit)
assert '|}' not in s and '"""' not in s

hdr = "Are We Fast Yet's Json input (benchmarks/Java/src/Json.java), written by gen_json_data.py"
(here / "ocaml/json_data.ml").write_text(f"(* {hdr} *)\nlet rap_benchmark_minified = {{|{s}|}}\n")
(here / "scala/JsonData.scala").write_text(
    f'package awfy.json\n\n// {hdr}\nobject JsonData {{\n  final val rapBenchmarkMinified = """{s}"""\n}}\n')
clj = s.replace('\\', '\\\\').replace('"', '\\"')
(here / "clojure/awfy/json_data.clj").write_text(
    f";; {hdr}\n(ns awfy.json-data)\n\n(def ^String rap-benchmark-minified \"{clj}\")\n")
print(f"{len(s)} characters")
