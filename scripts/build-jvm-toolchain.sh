#!/usr/bin/env bash
# Builds the OCaml toolchain that runs on ocaml4j: ocamlc, ocamldep, ocamllex,
# menhir and dune as bytecode programs run by bin/ocamlj, with the standard library and a set of
# findlib packages, so that an OCaml project (with ppx and menhir) builds on a machine that has
# only a JDK.
#
#   scripts/build-jvm-toolchain.sh [OUT]       (default: toolchain/target/ocaml-5.5.2-jvm)
#
# Runs where opam is available: needs the opam switch OCAMLJ_TOOLCHAIN_SWITCH (default
# ocamlj-compat) with dune, menhir, spawn, pp, ppx_expect and the packages listed in PACKAGES.
# dune and menhir are built from source as bytecode (their releases are native executables).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/.."
sw="${OCAMLJ_TOOLCHAIN_SWITCH:-ocamlj-compat}"
out="${1:-$root/toolchain/target/ocaml-5.5.2-jvm}"
work="${TMPDIR:-/tmp}/ocamlj-toolchain-build"
# ppx_sexp_conv's main package has an optional ppx_deriving part: name the subpackages used
PACKAGES="${OCAMLJ_TOOLCHAIN_PACKAGES:-ppxlib sexplib0 menhirLib ppx_sexp_conv.expander ppx_sexp_conv.runtime-lib}"
prefix="$(opam var --switch="$sw" prefix)"
oexec() { opam exec --switch="$sw" -- "$@"; }
cap() { "$root/scripts/capped.sh" -m 12G -t 3600 "$@"; }

rm -rf "$out"; mkdir -p "$out"/{bin,libexec,lib,stublibs} "$work"

# 1. dune and menhir from source, as bytecode
for p in dune menhir; do
  [[ -d "$work/$p" ]] || oexec opam source "$p" --dir "$work/$p" >/dev/null
done
# Add bytecode mode once, using the same edit on macOS and Linux.
enable_bytecode() {
  python3 - "$1" "$2" <<'PYTHON'
from pathlib import Path
import sys
path, field = Path(sys.argv[1]), sys.argv[2]
text = path.read_text()
if "(modes byte exe)" not in text:
    if field not in text:
        sys.exit(f"cannot locate {field} in {path}")
    path.write_text(text.replace(field, field + "\n (modes byte exe)", 1))
PYTHON
}
enable_bytecode "$work/dune/bin/dune" '(root_module root)'
(cd "$work/dune" && cap opam exec --switch="$sw" -- dune build --profile release bin/main.bc)
cp "$work/dune/_build/default/bin/main.bc" "$out/libexec/dune.bc"
enable_bytecode "$work/menhir/executable/stage2/dune" '(name main)'
(cd "$work/menhir" && cap opam exec --switch="$sw" -- dune build --profile release executable/stage2/main.bc)
cp "$work/menhir/_build/default/executable/stage2/main.bc" "$out/libexec/menhir.bc"

# stub libraries the bytecode programs need (their DLLS sections), from the builds or the switch;
# OCaml's own (unix, threads, str) are implemented by ocaml4j
for prog in "$out/libexec/dune.bc" "$out/libexec/menhir.bc"; do
  for dll in $(oexec ocamlobjinfo "$prog" | sed -n '/^Used DLLs/,/^Primitives/p' | grep -o 'dll[A-Za-z0-9_]*'); do
    case "$dll" in dllunixbyt|dllthreads|dllcamlstrbyt|dllcamlruntime_eventsbyt) continue ;; esac
    f=$(find "$work/dune/_build/default" "$work/menhir/_build/default" "$prefix/lib/stublibs" -name "$dll.so" | head -1)
    [[ -n "$f" ]] || { echo "toolchain: $dll.so not found" >&2; exit 1; }
    cp "$f" "$out/stublibs/"
  done
done

mkdir -p "$out/licenses"
cp "$work/dune/LICENSE.md" "$out/licenses/Dune.md"
cp "$work/menhir"/LICENSE* "$out/licenses/"

# 2. the compiler's own bytecode tools and the standard library
for t in ocamlc ocamldep ocamllex ocamlobjinfo; do cp "$prefix/bin/$t.byte" "$out/libexec/"; done
cp "$prefix/bin/ocaml" "$out/libexec/ocaml.byte"   # the toplevel (a bytecode program)
cp -r "$prefix/lib/ocaml" "$out/lib/ocaml"

# 3. findlib packages and everything they require (whole top-level package directories)
for d in $(oexec ocamlfind query -recursive $PACKAGES); do
  rel="${d#$prefix/lib/}"
  top="${rel%%/*}"
  [[ "$top" == ocaml || -d "$out/lib/$top" ]] && continue   # standard library, or already copied
  cp -r "$prefix/lib/$top" "$out/lib/$top"
done

# Record only packages represented in this bundle. Consumers have no switch to query.
opam list --switch="$sw" --installed --short --color=never --columns=name,version,license: --separator='|' |
  awk -F ' *[|] *' 'BEGIN {OFS="|"} {print $1, $2, $3}' |
  while IFS='|' read -r name version license; do
    if [[ -d "$out/lib/$name" ]]; then
      printf '%s|%s|%s\n' "$name" "$version" "$license"
    fi
  done > "$out/packages.txt"

# Share the relocatable tool wrappers with the smaller platform SDK.
"$here/toolchain-wrappers.sh" "$out"
du -sh "$out" | cut -f1
echo "toolchain: $out (put $out/bin first in PATH; OCAMLJ=<ocaml4j>/bin/ocamlj)"
