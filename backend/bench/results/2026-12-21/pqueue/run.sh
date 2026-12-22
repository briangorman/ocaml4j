#!/usr/bin/env bash
# Usage: run.sh ITERS RUNS file.ml...
# Compiles each program with ocamljc (direct emitter) and ocamlopt, requires the same output, and
# prints the median of the second half of the iterations for each HotSpot run and for native.
set -euo pipefail
root=$(cd "$(dirname "$0")/../../../../.." && pwd)
iters=$1 runs=$2; shift 2
files=(); for f in "$@"; do files+=("$(cd "$(dirname "$f")" && pwd)/$(basename "$f")"); done
cd "$root"; source env.sh >/dev/null 2>&1
java=${HOTSPOT_HOME:-$HOME/.local/opt/jdk-25.0.5.1+2}/bin/java
std=$(backend/jstd.sh); core=$(backend/corecp.sh)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
median() { grep '^iter' "$1" | tail -n $((iters / 2)) | awk '{print $3}' | sort -n | awk '{a[NR]=$1} END{print a[int((NR+1)/2)]}'; }
for f in "${files[@]}"; do
  n=$(basename "$f" .ml); w=$work/$n; mkdir -p "$w"
  cp backend/bench/bench.ml "$w"/; cp "$f" "$w"/main.ml
  (cd "$w" && ocamlfind ocamlopt -package unix -linkpkg bench.ml main.ml -o native 2>/dev/null)
  expected=$(cd "$w" && BENCH_ITERS=$iters "$root"/scripts/capped.sh -m 4G -t 300 ./native 2>native.err)
  scripts/capped.sh -m 6G -t 300 backend/jc.sh "$std" "$w"/jvm "$w"/bench.ml "$w"/main.ml >/dev/null
  times=()
  for _ in $(seq "$runs"); do
    out=$(BENCH_ITERS=$iters scripts/capped.sh -m 6G -t 300 "$java" -Xms2g -Xmx2g \
      -cp "$core:$std/classes:$w/jvm/classes" Main 2>"$w"/jvm.err)
    [[ $out == "$expected" ]] || { echo "$n: output differs: $out, native $expected" >&2; exit 1; }
    times+=("$(median "$w"/jvm.err)")
  done
  printf '%-22s hotspot %s  native %s  output %s\n' "$n" "${times[*]}" "$(median "$w"/native.err)" "$(echo $expected)"
done
