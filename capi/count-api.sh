#!/usr/bin/env bash
# Counts the public OCaml C API that the shim lacks, for MISSING-API.md: the caml_* names that an
# installed caml/*.h header declares when preprocessed without CAML_INTERNALS and that
# libcamlrun_shared.so, dllunixbyt or dllthreads export, against libocaml4j_capi.so's exports.
# Run after `make` here, with the OCaml switch on PATH (source env.sh).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
L=$(ocamlc -where)
shim=$here/target/native/linux-$(uname -m)/libocaml4j_capi.so
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

for h in "$L"/caml/*.h; do
  printf '#include <caml/mlvalues.h>\n#include <caml/%s>\n' "$(basename "$h")" > "$tmp/t.c"
  cc -E -I"$L" "$tmp/t.c" 2>/dev/null | grep -v '^#' | grep -oE '\bcaml_[A-Za-z0-9_]+' || true
done | sort -u > "$tmp/declared"

for f in "$L"/libcamlrun_shared.so "$L"/stublibs/dllunixbyt*.so "$L"/stublibs/dllthreads*.so; do
  lib=$(basename "$f" | sed 's/[-.].*//')
  nm -D --defined-only "$f" | awk -v lib="$lib" '{print lib, $3}'
done | sort -u | awk 'NR==FNR {d[$1]=1; next} ($2 in d)' "$tmp/declared" - > "$tmp/public"
nm -D --defined-only "$shim" | awk '{print $3}' | sort -u > "$tmp/shim"

echo "public API per library:"; awk '{print $1}' "$tmp/public" | sort | uniq -c
echo "not in the shim:"; awk 'NR==FNR {s[$1]=1; next} !($2 in s)' "$tmp/shim" "$tmp/public"
