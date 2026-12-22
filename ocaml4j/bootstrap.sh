#!/usr/bin/env bash
# Stage 0: builds ocaml4j.byte and its tests with an existing ocamlc (the ocamlj-compat opam
# switch), for development before the tool can build itself.
# Usage: ocaml4j/bootstrap.sh [test]
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(cd "$here/.." && pwd)"
source "$root/env.sh" >/dev/null
sw="${OCAMLJ_COMPAT_SWITCH:-ocamlj-compat}"
out="$here/_bootstrap"; rm -rf "$out"; mkdir -p "$out"
make -s -C "$root/ocaml-lib" >/dev/null
# Modules in dependency order.
MODULES=(edn project host compiler build mvn lock fetch opamdeps pkgs deps)
for m in "${MODULES[@]}"; do cp "$here/src/$m.ml" "$out/"; [[ -f "$here/src/$m.mli" ]] && cp "$here/src/$m.mli" "$out/"; done
cd "$out"
ocamlc() {
  OCAMLFIND_IGNORE_DUPS_IN="$(opam var --switch="$sw" lib)/checkseum" opam exec --switch="$sw" -- ocamlfind ocamlc -g -w +a-4-9-40-41-42-44-45-70 \
    -package compiler-libs.bytecomp,unix,opam-0install,opam-format,fmt,findlib -I "$root/ocaml-lib/_build" "$@"
}
objs=()
for m in "${MODULES[@]}"; do
  [[ -f $m.mli ]] && ocamlc -c "$m.mli"
  ocamlc -c "$m.ml"; objs+=("$m.cmo")
done
link() { ocamlc -linkpkg -use-runtime "$root/bin/ocamlj" jvm.cma "${objs[@]}" "$@"; }
if [[ -f "$here/src/main.ml" ]]; then cp "$here/src/main.ml" .; link main.ml -o ocaml4j.byte; fi
if [[ "${1:-}" == test ]]; then
  status=0
  for t in "$here"/test/test_*.ml; do
    n=$(basename "$t" .ml); cp "$t" .
    link "$n.ml" -o "$n.byte"
    OCAML4J_PROGRAM="$out/$n.byte" "$root/scripts/capped.sh" -m 4G -t 600 "$root/bin/ocaml4j" || status=1
  done
  exit $status
fi
