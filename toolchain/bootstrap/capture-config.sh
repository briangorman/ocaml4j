#!/usr/bin/env bash
# Maintainer script: regenerates the files under toolchain/bootstrap/ocaml-VERSION/ that the
# bootstrap uses in place of running configure and a C compiler.
#
#   toolchain/bootstrap/capture-config.sh [--no-wasm] SOURCE.tar.gz
#
# Run it on each supported platform: the configuration is per platform (C compiler, flags and
# names for the stub libraries the bootstrap builds), in config/ for Linux x86_64 and
# config-PLATFORM/ for the others (config-macos-aarch64, ...); bootstrap.sh uses config-PLATFORM/
# where it exists, else config/. ocamlyacc.wasm is the same on every platform: --no-wasm keeps
# the checked-in one (for a host without a wasm32-wasi clang, such as macOS's).
#
# Needs what OCaml's configure needs (sh, a C compiler) and, for ocamlyacc, clang with the
# wasm32 target, wasm-ld and wasi-libc. The results are checked in;
# bootstrap.sh itself needs only a JDK, make and sh.
#
# 1. config/: the files configure generates for a bytecode-only build (no native compiler,
#    debugger, ocamltest or zstd), with the install prefix left as /@OCAMLJ_PREFIX@ and the
#    source directory as /@OCAMLJ_BUILD@.
# 2. ocamlyacc.wasm: the distribution's yacc/ sources (C) compiled to a WASI command, with
#    ocamlyacc/wasi_main.c (working directory from $PWD, mkstemp).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
wasm=true
[[ "${1:-}" != --no-wasm ]] || { wasm=false; shift; }
[[ $# == 1 ]] || { echo "usage: capture-config.sh [--no-wasm] SOURCE.tar.gz" >&2; exit 2; }
tarball="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
# GNU tar needs --wildcards for the pattern; bsdtar (macOS) matches patterns without it
version="$( (tar xzOf "$tarball" --wildcards '*/VERSION' 2>/dev/null || tar xzOf "$tarball" '*/VERSION') | head -1)"
out="$here/ocaml-$version"
platform="$("$here/platform.sh")"
config_dir=config
[[ "$platform" == linux-x86_64 ]] || config_dir="config-$platform"
work="$(mktemp -d "${TMPDIR:-/tmp}/ocaml-capture.XXXXXX")"
trap 'rm -rf "$work"' EXIT
work="$(cd "$work" && pwd)"   # macOS's TMPDIR ends with a slash: no // in the recorded paths
tar xzf "$tarball" -C "$work"
src="$work/ocaml-$version"

(cd "$src" && ./configure --prefix=/@OCAMLJ_PREFIX@ --disable-native-compiler --disable-debugger \
   --disable-ocamltest --without-zstd --disable-instrumented-runtime --disable-debug-runtime > "$work/configure.log")
rm -rf "$out/$config_dir"
for f in $(cat "$here/config-files.txt"); do
  mkdir -p "$out/$config_dir/$(dirname "$f")"
  cp "$src/$f" "$out/$config_dir/$f"
done
# OCaml 5.4+ records the source directory (SRCDIR_ABS, BUILD_PATH_LOGICAL): bootstrap.sh puts
# its build directory in place of /@OCAMLJ_BUILD@
src_real="$(cd "$src" && pwd -P)"
# (sed to a temporary file: GNU and BSD sed spell -i differently)
find "$out/$config_dir" -type f | while read -r f; do
  sed -e "s|$src_real|/@OCAMLJ_BUILD@|g" -e "s|$src|/@OCAMLJ_BUILD@|g" "$f" > "$f.tmp" && mv "$f.tmp" "$f"
done
if grep -rlF -e "$work" -e "$(cd "$work" && pwd -P)" -e "ocaml-capture." "$out/$config_dir" >/dev/null; then echo "capture: build paths leaked into $config_dir/" >&2; exit 1; fi
if ! $wasm; then
  echo "captured $out/$config_dir (ocamlyacc.wasm kept)"
  exit 0
fi

flags=(--target=wasm32-wasi -O2 -DNDEBUG -D_WASI_EMULATED_SIGNAL -D_WASI_EMULATED_MMAN
       -I "$here/ocamlyacc" -I "$src/runtime" -include "$here/ocamlyacc/wasi_compat.h")
objs=()
for c in "$src"/yacc/*.c; do
  o="$work/$(basename "$c" .c).o"
  case "$(basename "$c")" in
    main.c) clang "${flags[@]}" -Dmain=ocamlyacc_main -c "$c" -o "$o" ;;
    wstr.c) continue ;;   # Windows only
    *) clang "${flags[@]}" -c "$c" -o "$o" ;;
  esac
  objs+=("$o")
done
clang --target=wasm32-wasi -O2 "${objs[@]}" "$here/ocamlyacc/wasi_main.c" \
  -lwasi-emulated-signal -lwasi-emulated-mman -o "$out/ocamlyacc.wasm"
echo "captured $out/$config_dir and $out/ocamlyacc.wasm"
