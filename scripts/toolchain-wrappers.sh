#!/usr/bin/env bash
# Install relocatable launchers for bytecode tools in a toolchain prefix.
set -eu
out=$1
cat > "$out/bin/env.sh" <<'EOF'
# Sourced by the toolchain wrappers: where the toolchain and ocaml4j are.
tc="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ocamlj="${OCAMLJ:-$tc/../bin/ocamlj}"
[[ -x "$ocamlj" ]] || ocamlj="$(command -v ocamlj || true)"
[[ -n "$ocamlj" ]] || { echo "toolchain: set OCAMLJ to ocaml4j's bin/ocamlj" >&2; exit 2; }
export OCAMLLIB="$tc/lib/ocaml" OCAMLPATH="${OCAMLJ_FINDLIB:+$OCAMLJ_FINDLIB:}$tc/lib:$tc/lib/ocaml" CAML_LD_LIBRARY_PATH="$tc/stublibs:$tc/lib/ocaml/stublibs"
# each tool run is its own JVM: keep heaps modest (override with OCAMLJ_HEAP)
export OCAMLJ_HEAP="${OCAMLJ_HEAP:-1500m}"
EOF
for t in ocamldep ocamllex ocamlobjinfo ocaml; do
  cat > "$out/bin/$t" <<EOF
#!/usr/bin/env bash
source "\$(dirname "\${BASH_SOURCE[0]}")/env.sh" || exit 1
exec "\$ocamlj" "\$tc/libexec/$t.byte" "\$@"
EOF
done
cat > "$out/bin/ocamlc" <<'EOF'
#!/usr/bin/env bash
# ocamlc.byte on ocaml4j. Linked executables start with #!ocamlj (-use-runtime), so they run on
# the JVM too; -custom and -output-complete-exe (which need a C toolchain) are replaced by it.
source "$(dirname "${BASH_SOURCE[0]}")/env.sh" || exit 1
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
cat > "$out/bin/ocamlrun" <<'EOF'
#!/usr/bin/env bash
source "$(dirname "${BASH_SOURCE[0]}")/env.sh" || exit 1
exec "$ocamlj" "$@"
EOF
# OCaml 5.5 bytecode launchers look for this ABI-specific runtime name.
cp "$out/bin/ocamlrun" "$out/bin/ocamlrun-a100"
if [[ -f "$out/libexec/menhir.bc" ]]; then
cat > "$out/bin/menhir" <<'EOF'
#!/usr/bin/env bash
source "$(dirname "${BASH_SOURCE[0]}")/env.sh" || exit 1
exec "$ocamlj" "$tc/libexec/menhir.bc" "$@"
EOF
fi
if [[ -f "$out/libexec/dune" || -f "$out/libexec/dune.bc" ]]; then
cat > "$out/bin/dune" <<'EOF'
#!/usr/bin/env bash
# dune (bytecode) on ocaml4j, with this toolchain first in PATH. Jobs default to 2: every
# compiler invocation is a JVM.
source "$(dirname "${BASH_SOURCE[0]}")/env.sh" || exit 1
export PATH="$tc/bin:$PATH"
case "${1:-}" in
  build|exec|runtest|test|install) jobs=(-j "${DUNE_JOBS:-2}") ;;
  *) jobs=() ;;
esac
if [[ -x "$tc/libexec/dune" ]]; then
  exec "$tc/libexec/dune" "$@" ${jobs[@]+"${jobs[@]}"}
fi
OCAMLJ_HEAP="${OCAMLJ_DUNE_HEAP:-3g}" exec "$ocamlj" "$tc/libexec/dune.bc" "$@" ${jobs[@]+"${jobs[@]}"}
EOF
fi
chmod +x "$out"/bin/*
