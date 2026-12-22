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
grep -q '(modes byte exe)' "$work/dune/bin/dune" \
  || sed -i 's/^ (root_module root)/ (modes byte exe)\n (root_module root)/' "$work/dune/bin/dune"
(cd "$work/dune" && cap opam exec --switch="$sw" -- dune build --profile release bin/main.bc)
cp "$work/dune/_build/default/bin/main.bc" "$out/libexec/dune.bc"
grep -q '(modes byte exe)' "$work/menhir/executable/stage2/dune" \
  || sed -i '0,/  (name main)/s//  (name main)\n  (modes byte exe)/' "$work/menhir/executable/stage2/dune"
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

# 4. wrappers
cat > "$out/bin/env.sh" <<'EOF'
# Sourced by the toolchain wrappers: where the toolchain and ocaml4j are.
tc="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ocamlj="${OCAMLJ:-$(command -v ocamlj || true)}"
[[ -n "$ocamlj" ]] || { echo "toolchain: set OCAMLJ to ocaml4j's bin/ocamlj" >&2; exit 2; }
export OCAMLLIB="$tc/lib/ocaml" OCAMLPATH="$tc/lib:$tc/lib/ocaml" CAML_LD_LIBRARY_PATH="$tc/stublibs:$tc/lib/ocaml/stublibs"
# each tool run is its own JVM: keep heaps modest (override with OCAMLJ_HEAP)
export OCAMLJ_HEAP="${OCAMLJ_HEAP:-1500m}"
EOF
for t in ocamldep ocamllex ocamlobjinfo ocaml; do
  cat > "$out/bin/$t" <<EOF
#!/usr/bin/env bash
source "\$(dirname "\${BASH_SOURCE[0]}")/env.sh"
exec "\$ocamlj" "\$tc/libexec/$t.byte" "\$@"
EOF
done
cat > "$out/bin/ocamlc" <<'EOF'
#!/usr/bin/env bash
# ocamlc.byte on ocaml4j. Linked executables start with #!ocamlj (-use-runtime), so they run on
# the JVM too; -custom and -output-complete-exe (which need a C toolchain) are replaced by it.
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
args=(); link=1
for a in "$@"; do
  case "$a" in
    -c|-a|-i|-pack|-config|-where|-version|-vnum|-output-obj|-output-complete-obj|-config-var|-just-print) link=0 ;;
  esac
done
for a in "$@"; do
  case "$a" in
    -custom|-output-complete-exe) ;;  # dropped: the runtime is ocamlj
    *) args+=("$a") ;;
  esac
done
if [[ $link == 1 && $# -gt 0 ]]; then args=(-use-runtime "$ocamlj" "${args[@]}"); fi
exec "$ocamlj" "$tc/libexec/ocamlc.byte" "${args[@]}"
EOF
cat > "$out/bin/menhir" <<'EOF'
#!/usr/bin/env bash
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
exec "$ocamlj" "$tc/libexec/menhir.bc" "$@"
EOF
cat > "$out/bin/dune" <<'EOF'
#!/usr/bin/env bash
# dune (bytecode) on ocaml4j, with this toolchain first in PATH. Jobs default to 2: every
# compiler invocation is a JVM.
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
export PATH="$tc/bin:$PATH"
case "${1:-}" in
  build|exec|runtest|test|install) jobs=(-j "${DUNE_JOBS:-2}") ;;
  *) jobs=() ;;
esac
OCAMLJ_HEAP="${OCAMLJ_DUNE_HEAP:-3g}" exec "$ocamlj" "$tc/libexec/dune.bc" "$@" "${jobs[@]}"
EOF
chmod +x "$out"/bin/*
du -sh "$out" | cut -f1
echo "toolchain: $out (put $out/bin first in PATH; OCAMLJ=<ocaml4j>/bin/ocamlj)"
