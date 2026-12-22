#!/usr/bin/env bash
# Writes backend/_build/prims.tsv, the primitives ocamljc calls directly (core's PrimitiveTable),
# when core's jar is newer; atomically, since builds run in parallel.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
CORE=$root/core/target/ocaml4j-core-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar
out=$here/_build/prims.tsv
mkdir -p "$here/_build"
if [ ! -s "$out" ] || [ "$CORE" -nt "$out" ]; then
  tmp=$(mktemp "$out.XXXXXX")
  "$root/scripts/capped.sh" -m 2G -t 120 java -cp "$CORE" org.ocaml4j.core.PrimitiveTable > "$tmp"
  mv "$tmp" "$out"
fi
