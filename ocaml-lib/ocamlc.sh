#!/usr/bin/env bash
# ocamlj ocamlc: compile OCaml programs to bytecode for ocamlj (the interpreter).
#
# Runs ocamlc with the ocaml4j runtime (so externals such as caml_jvm_* link,
# and the output's #! line points at ocamlj) and with the Jvm library available.
#   ocamlj ocamlc app.ml -o app.byte
# (To compile to Java classes instead, see bin/ocamljc.)
# The OCaml compiler must be version 5.5 (set OCAMLJ_OCAMLC to choose one).
set -euo pipefail
self="$(readlink -f "${BASH_SOURCE[0]}")"
root="$(cd "$(dirname "$self")/.." && pwd)"  # ocaml-lib/..
lib="$root/ocaml-lib/_build"

tc=${OCAMLJ_TOOLCHAIN:-$root/toolchain}
if [[ -z "${OCAMLJ_OCAMLC:-}" && -x "$tc/bin/ocamlc" && -f "$lib/jvm.cma" ]]; then
  export OCAMLJ="$root/bin/ocamlj"
  exec "$tc/bin/ocamlc" -I "$lib" jvm.cma "$@"
fi
ocamlc=(${OCAMLJ_OCAMLC:-ocamlc})
if ! "${ocamlc[@]}" -version 2>/dev/null | grep -q '^5\.5\.'; then
  echo "ocamlj ocamlc: OCaml 5.5 ocamlc not found; use the SDK or set OCAMLJ_OCAMLC" >&2
  exit 2
fi
# rebuilt when its source changes or another compiler release would read it (.cmi files are
# specific to an OCaml release)
version="$("${ocamlc[@]}" -version)"
if [[ ! -f "$lib/jvm.cma" || "$root/ocaml-lib/jvm/jvm.ml" -nt "$lib/jvm.cma" \
      || "$(cat "$lib/ocaml-version" 2>/dev/null)" != "$version" ]]; then
  [[ -f "$lib/jvm.cma" ]] && make -s -C "$root/ocaml-lib" clean >&2
  make -s -C "$root/ocaml-lib" OCAMLC="${ocamlc[*]}" >&2
  printf '%s\n' "$version" > "$lib/ocaml-version"
fi
exec "${ocamlc[@]}" -use-runtime "$root/bin/ocamlj" -I "$lib" jvm.cma "$@"
