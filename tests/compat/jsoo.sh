#!/usr/bin/env bash
# js_of_ocaml on ocaml4j: builds the js_of_ocaml compiler from source as bytecode (its dune
# file declares a byte mode), then compiles programs to JavaScript with it under ocamlrun and
# under ocamlj. The JavaScript must be byte-for-byte identical; node then runs it.
# Usage: tests/compat/jsoo.sh [--self]   (--self also compiles js_of_ocaml.bc itself, ~36 MB)
# Needs js_of_ocaml-compiler, js_of_ocaml and js_of_ocaml-ppx in the ocamlj-compat switch, and node.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(cd "$here/../.." && pwd)"
source "$root/env.sh" >/dev/null
sw="${OCAMLJ_COMPAT_SWITCH:-ocamlj-compat}"; pre="$(opam var --switch="$sw" prefix)"
export CAML_LD_LIBRARY_PATH="$pre/lib/stublibs"
work="${TMPDIR:-/tmp}/ocamlj-jsoo"; mkdir -p "$work"; cd "$work"
ver=$(opam list --switch="$sw" --installed --short --columns=version js_of_ocaml-compiler)
[[ -d src ]] || opam source --switch="$sw" "js_of_ocaml-compiler.$ver" --dir src >/dev/null
(cd src && "$root/scripts/capped.sh" -m 16G -t 3600 opam exec --switch="$sw" -- \
  dune build compiler/bin-js_of_ocaml/js_of_ocaml.bc --profile release 2>&1 | grep -v 'not a git repository')
jsoo="$work/src/_build/default/compiler/bin-js_of_ocaml/js_of_ocaml.bc"
[[ -f "$jsoo" ]] || { echo "js_of_ocaml.bc did not build"; exit 1; }
for p in effects jslib; do
  opam exec --switch="$sw" -- ocamlfind ocamlc -package js_of_ocaml,js_of_ocaml-ppx -linkpkg \
    "$here/jsoo/$p.ml" -o "$p.byte" || exit 1
done
fail=0
# compare NAME NODE? ARGS...: compile under both runtimes into r/ and j/ (same file names)
compare() {
  local name=$1 node=$2; shift 2; mkdir -p r j
  (cd r && "$root/scripts/capped.sh" -m 8G -t 3000 "$pre/bin/ocamlrun" "$jsoo" "$@" > "$name.log" 2>&1); local a=$?
  local t0=$SECONDS
  (cd j && "$root/scripts/capped.sh" -m 12G -t 3000 "$root/bin/ocamlj" "$jsoo" "$@" > "$name.log" 2>&1); local b=$?
  if [[ $a == "$b" ]] && diff -rq r j >/dev/null; then
    local out=""; [[ $node == node ]] && out=" | node: $(node "j/$name.js" 2>&1 | tr '\n' ' ')"
    echo "$name: identical (exit $a, ocamlj $((SECONDS - t0))s)$out"
  else
    echo "$name: DIFFERS (exit $a vs $b)"; diff -r r j | head -5; fail=1
  fi
  rm -rf r j
}
compare effects node --effects=cps ../effects.byte -o effects.js
compare effects-direct node ../effects.byte -o effects-direct.js # warns; effects raise at run time
compare jslib node ../jslib.byte -o jslib.js
compare sourcemap - --pretty --opt 3 --source-map --effects=cps ../effects.byte -o sourcemap.js
compare runtime - build-runtime -o runtime.js
compare stdlib - "$pre/lib/ocaml/stdlib.cma" -o stdlib.js
[[ "${1:-}" == --self ]] && compare self - "$jsoo" -o self.js
exit $fail
