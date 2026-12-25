#!/usr/bin/env bash
# Self-hosts ocamljc on the JVM from the toolchain bootstrapped from source (toolchain/bootstrap):
# no native OCaml, no opam, only a JDK (and Maven for ocaml4j itself).
#
#   1. DIR/byte: ocamljc.byte, compiled by the bootstrapped ocamlc against compiler-libs' common
#      and middle-end libraries. It runs on the interpreter, and compiles the standard library
#      (and unix, str, threads, runtime_events, dynlink) to classes: DIR/jstd1.
#   2. DIR/jvm: ocamljc.byte compiles compiler-libs (from the build's .cmt files) and ocamljc
#      to Java classes. That ocamljc compiles the standard library again: DIR/jstd.
#   3. DIR/jvm3: stage 2 compiles compiler-libs and ocamljc against DIR/jstd. This is the
#      result: DIR/jvm3/ocamljc, a JVM program, takes ocamljc.exe's flags; DIR/jstd is its
#      standard library (as backend/_build/jstd for ocamljc.exe). Both are byte for byte what the
#      native ocamljc.exe produces.
#   4. --fixpoint: stage 3 compiles compiler-libs and itself again (DIR/jvm4), which must be
#      identical to stage 3.
#
# Stages 1 and 2 differ from the others in sharing only: ocamlopt and ocamljc share equal string
# literals within a unit and bytecode does not, so the .cmx files a bytecode ocamljc writes
# marshal copies where the others write back-references. Their CRCs differ, not the classes.
#
# Usage: backend/selfhost.sh [--fixpoint] [DIR]     (default: backend/_build/selfhost)
#   --release uses the installed 5.5.2 compiler-libs, native backend and built jstd for stage 1.
#   OCAMLJC_STAGE1=native  use the native ocamljc.exe for stage 1 (to work on the later stages)
# Needs: ocamlj toolchain bootstrap (toolchain/target/ocaml-5.5.2 and its build tree) and the
# runtime's core jar. About 15 minutes.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
zstd=false
release=0
fixpoint=0
while [[ ${1:-} == --* ]]; do
  case "$1" in
    --release) release=1 ;;
    --fixpoint) fixpoint=1 ;;
    *) echo "selfhost: unknown option $1" >&2; exit 2 ;;
  esac
  shift
done
out=$(mkdir -p "${1:-$here/_build/selfhost}" && cd "${1:-$here/_build/selfhost}" && pwd)
T=$root/toolchain/target/ocaml-5.5.2
B=$root/toolchain/target/build/ocaml-5.5.2
CORE=$root/core/target/ocaml4j-core-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar
CAP=$root/scripts/capped.sh
if [ "$release" = 0 ]; then
  [ -x "$T/bin/ocamlc" ] && [ -f "$B/stdlib/sys.ml" ] && [ -d "$B/middle_end" ] ||
    { echo "selfhost: run 'ocamlj toolchain bootstrap' first" >&2; exit 3; }
else
  [ "$(ocamlc -version)" = 5.5.2 ] || { echo "release requires OCaml 5.5.2" >&2; exit 3; }
  if [ -n "$(ocamlc -config-var compression_c_libraries)" ]; then zstd=true; fi
  T=$(dirname "$(dirname "$(ocamlc -where)")")
  B=$T/lib/ocaml/compiler-libs
fi
[ -f "$CORE" ] || { echo "selfhost: build the core first (./dev.sh build)" >&2; exit 3; }
"$here/prims.sh"
export PATH=$T/bin:$PATH
# the installed compiler-libs has no interfaces for the middle end (the build's directories do)
MI="-I $T/lib/ocaml/compiler-libs -I $B/middle_end -I $B/middle_end/closure -I $B/middle_end/flambda -I $B/middle_end/flambda/base_types"
cp_run="$CORE"
for j in "$root"/launcher/target/lib/aircompressor-*.jar; do [ -f "$j" ] && cp_run="$cp_run:$j"; done
t0=$SECONDS
step() { echo "selfhost: [$((SECONDS - t0))s] $*"; }

# Every directory is fresh. With the default emitter ocamljc writes every class itself; only
# the java emitter leaves sources for javac.
finish_classes() {
  local dir=$1 cp=$2 memory=$3
  shift 3
  if compgen -G "$dir/*.java" >/dev/null; then
    if [[ ${OCAMLJ_EMITTER:-direct} == direct ]]; then
      echo "selfhost: unexpected Java source in $dir" >&2
      exit 1
    fi
    step "javac"
    $CAP -m "$memory" -t 3600 javac "$@" -nowarn -encoding UTF-8 -d "$dir/classes" -cp "$dir/classes:$cp" "$dir"/*.java
  fi
  for dep in "$dir"/M_*.jdeps; do
    local unit=${dep##*/}
    test -s "$dir/classes/${unit%.jdeps}.class" || { echo "missing class for $unit" >&2; exit 1; }
  done
}

# jstd DIR OCAMLJC: the standard library compiled by OCAMLJC (as backend/jstd.sh)
jstd() {
  rm -rf "$1"
  OCAMLJC=$2 "$here/stdlib.sh" "$1" > "$1.log" 2>&1 || { tail -20 "$1.log" >&2; exit 1; }
  mkdir -p "$1/classes"
  finish_classes "$1" "$cp_run" 6G
  touch "$1/classes/.done"
}

# ---- stage 1: ocamljc.byte and the standard library it compiles
if [ "$release" = 1 ]; then
  jc1=$here/_build/default/ocamljc.exe
  first_std=$here/_build/jstd
  MI="-I $B"
else
  first_std=$out/jstd1
  s1=$out/byte
  mkdir -p "$s1"
  cp "$here/jvm_java.ml" "$here/vector_opt.ml" "$here/raw_storage.ml" "$here/option_fields.ml" "$here/option_return.ml" "$here/functor_inline.ml" "$here/trec_layout.ml" "$here/ocamljc.ml" "$s1/"
  step "stage 1: ocamljc.byte (the bootstrapped ocamlc)"
  (cd "$s1" && $CAP -m 8G -t 1800 "$T/bin/ocamlc" -w -a $MI \
    ocamlcommon.cma ocamlmiddleend.cma jvm_java.ml vector_opt.ml raw_storage.ml option_fields.ml option_return.ml functor_inline.ml trec_layout.ml ocamljc.ml -o ocamljc.byte)
  if [ "${OCAMLJC_STAGE1:-}" = native ]; then
    jc1=$here/_build/default/ocamljc.exe
  else
    # the toolchain's ocamlrun runs bytecode on ocamlj without zstd, as this OCaml is configured:
    # compressed .cmi files would change the interfaces' CRCs
    jc1=$s1/ocamljc
    printf '#!/bin/sh\nexec "%s" "%s" "$@"\n' "$T/bin/ocamlrun" "$s1/ocamljc.byte" > "$jc1"
    chmod +x "$jc1"
  fi
  step "stage 1: the standard library, by $jc1"
  jstd "$first_std" "$jc1"
fi

# ---- the units of compiler-libs' common and middle-end libraries, in link order, and their .cmt
# files, from the compiler's own directories: otherlibs/dynlink has copies of some units, and
# lex/ has ocamllex's Parser and Lexer
libdirs="utils parsing typing lambda file_formats bytecomp driver middle_end"
if [ "$release" = 1 ]; then libdirs=.; fi
units=()
cmts=()
for c in ocamlcommon ocamlmiddleend; do
  while read -r u; do
    units+=("$u")
    lu="$(printf %s "${u:0:1}" | tr '[:upper:]' '[:lower:]')${u:1}"   # (bash 3.2 has no ${u,})
    f=$(cd "$B" && find $libdirs -name "$lu.cmt")
    [ "$(echo "$f" | wc -w)" -eq 1 ] || { echo "selfhost: not one $lu.cmt in $B: $f" >&2; exit 3; }
    cmts+=("$B/$f")
  done < <($CAP -m 4G -t 300 "$T/bin/ocamlobjinfo" "$T/lib/ocaml/compiler-libs/$c.cma" | awk '/^Unit name/{print $3}')
done

# compile_to DIR STD OCAMLJC: compiler-libs and ocamljc to Java classes in DIR, by OCAMLJC against
# the standard library STD, and DIR/ocamljc to run them
compile_to() {
  local d=$1 std=$2 jc=$3
  local order
  order="$(sed 's/,Std_exit$//' "$std/stdlib.units"),$(IFS=,; echo "${units[*]}"),Jvm_java,Vector_opt,Raw_storage,Option_fields,Option_return,Functor_inline,Trec_layout,Ocamljc,Std_exit"
  rm -rf "$d"
  mkdir -p "$d/classes"
  cp "$here/jvm_java.ml" "$here/vector_opt.ml" "$here/raw_storage.ml" "$here/option_fields.ml" "$here/option_return.ml" "$here/functor_inline.ml" "$here/trec_layout.ml" "$here/ocamljc.ml" "$d/"
  step "${#cmts[@]} compiler-libs units and ocamljc to classes in $d, by $jc"
  (cd "$d" && $CAP -m 12G -t 7200 "$jc" -d . -I "$std" -I . $MI -prims "$here/_build/prims.tsv" \
    -nostdlib -nocwd -w -a "${cmts[@]}" jvm_java.ml vector_opt.ml raw_storage.ml option_fields.ml option_return.ml functor_inline.ml trec_layout.ml ocamljc.ml -main "$order")
  finish_classes "$d" "$CORE:$std/classes" 12G -J-Xmx8g
  test -s "$d/classes/Main.class"
  {
    echo '#!/usr/bin/env bash'
    echo '# ocamljc compiled to Java classes (backend/selfhost.sh); flags as ocamljc.exe'"'"'s.'
    echo "exec java \${OCAMLJ_JAVA_OPTS:--Xmx4g} -Docamlj.zstd=$zstd --sun-misc-unsafe-memory-access=allow \\"
    echo '  --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --add-exports=java.base/jdk.internal.access=ALL-UNNAMED \'
    echo "  --enable-native-access=ALL-UNNAMED -cp \"$cp_run:$std/classes:$d/classes\" Main \"\$@\""
  } > "$d/ocamljc"
  chmod +x "$d/ocamljc"
}

# ---- stage 2: ocamljc on the JVM, and the standard library it compiles
compile_to "$out/jvm" "$first_std" "$jc1"
if [ "$release" = 1 ]; then
  # Compressed .cmi files carry checksums of the encoded bytes. Keep the
  # standard library built with the same compressor as installed compiler-libs.
  rm -rf "$out/jstd"
  mkdir "$out/jstd"
  cp -R "$first_std/." "$out/jstd/"
else
  step "stage 2: the standard library, by $out/jvm/ocamljc"
  jstd "$out/jstd" "$out/jvm/ocamljc"
fi

# ---- stage 3: the result
compile_to "$out/jvm3" "$out/jstd" "$out/jvm/ocamljc"
step "ocamljc: $out/jvm3/ocamljc, standard library: $out/jstd"

# ---- stage 4: the fixpoint
if [ "$fixpoint" = 1 ]; then
  compile_to "$out/jvm4" "$out/jstd" "$out/jvm3/ocamljc"
  exclude=(--exclude=ocamljc)
  if [[ ${OCAMLJ_EMITTER:-direct} != direct ]]; then exclude+=(--exclude=classes); fi
  if diff -r -q "${exclude[@]}" "$out/jvm3" "$out/jvm4"; then
    step "fixpoint reached: stage 4 matches stage 3"
  else
    echo "selfhost: no fixpoint" >&2
    exit 1
  fi
fi
