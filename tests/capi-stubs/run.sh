#!/usr/bin/env bash
# C API conformance: the same bytecode program, with this project's C stubs, on ocamlrun and on
# ocaml4j through the C API bridge; the outputs must be identical.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/../.."
source "$root/env.sh" >/dev/null
cap() { "$root/scripts/capped.sh" -m 6G -t 600 "$@"; }
cd "$here"
stubs="$here/_build/default/src"   # the project's own stub library, which no opam package installs
CAML_LD_LIBRARY_PATH="$stubs" cap "$root/bin/ocamlj" build >/dev/null
out="$here/target/capi-test"; mkdir -p "$out"
prog="$here/_build/default/src/main.bc"
cap opam exec --switch="${OCAMLJ_OPAM_SWITCH:-ocamlj-compat}" -- env CAML_LD_LIBRARY_PATH="$stubs" ocamlrun "$prog" > "$out/ocamlrun.txt"
CAML_LD_LIBRARY_PATH="$stubs" cap "$root/bin/ocamlj" "$prog" > "$out/ocamlj.txt"
diff "$out/ocamlrun.txt" "$out/ocamlj.txt"
echo "capi-stubs: identical output on ocamlrun and ocaml4j ($(wc -l < "$out/ocamlj.txt" | tr -d ' ') lines)"
