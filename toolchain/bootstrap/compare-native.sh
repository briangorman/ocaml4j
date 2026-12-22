#!/usr/bin/env bash
# Maintainer check: the toolchain built on the JVM (bootstrap.sh) must be byte-identical to the
# same source and configuration built natively (C runtime, ocamlrun). Needs a C compiler.
#
#   toolchain/bootstrap/compare-native.sh
#
# Builds the native reference serially (`make world` with -j1: with -j, ocamldoc's rules can
# compile otherlibs/str/str.cmi from the top directory before the library's own Makefile does,
# which records a different source path) at the path of the bootstrap's build tree, which moves
# aside meanwhile (.cmt files and debug information record the build directory). Compares every
# .cmi/.cmo/.cma/.cmt/.cmti and the executables.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(cd "$here/../.." && pwd)"
version=5.5.2
config="$here/ocaml-$version/config-$("$here/platform.sh")"
[[ -d "$config" ]] || config="$here/ocaml-$version/config"
build="$root/toolchain/target/build/ocaml-$version"
prefix="$(sed -n 's/^prefix=//p' "$build/Makefile.config")"
[[ -d "$build" && -f "$build/ocamlc" ]] || { echo "compare: run bootstrap.sh first" >&2; exit 2; }
ref="$root/toolchain/target/build/native-reference"
tarball="${1:-$HOME/.opam/download-cache/sha256/2d/2d0f8090951a97a2c0e5b8a11e90096c0e1791d2e471e4a67f87e3b974044cd0}"
[[ -f "$tarball" ]] || tarball="$root/toolchain/target/ocaml-$version.tar.gz"

rm -rf "$ref"
mv "$build" "$build.jvm"
restore() { rm -rf "$build"; mv "$build.jvm" "$build"; }
trap restore EXIT
tar xzf "$tarball" -C "$(dirname "$build")"
(
  cd "$build"
  while read -r f; do sed "s|/@OCAMLJ_PREFIX@|$prefix|g" "$config/$f" > "$f"; done < "$here/config-files.txt"
  cp otherlibs/unix/unix_unix.ml otherlibs/unix/unix.ml
  printf '#!/bin/sh\nexit 0\n' > config.status; chmod +x config.status; touch -t 200001010000 config.status
  "$root/scripts/capped.sh" -m 8G -t 3600 make world > "$root/toolchain/target/build/native-reference.log" 2>&1
)
mv "$build" "$ref"
trap - EXIT; restore

cd "$build"
same=0; differ=0
while IFS= read -r f; do
  if cmp -s "$f" "$ref/$f"; then same=$((same+1)); else differ=$((differ+1)); echo "differs: $f"; fi
done < <(find . \( -name '*.cm[ioa]' -o -name '*.cmt' -o -name '*.cmti' -o -path ./ocamlc -o -path ./ocaml \
                   -o -path ./lex/ocamllex -o -path ./ocamldoc/ocamldoc -o -path ./expunge \
                   -o \( -path './tools/*' -perm -u+x -type f \) \) -not -path './boot/*' | sed 's|^\./||')
echo "compare-native: $same identical, $differ different"
exit $(( differ > 0 ))
