#!/usr/bin/env bash
# Compiles a program with ocamljc against a stdlib compiled by backend/stdlib.sh (and with javac
# the sources, if the emitter leaves any).
# Usage: backend/jc.sh STDLIB-DIR OUT-DIR file.ml...   (the program's units, in link order)
# Run:   java -cp core.jar:STDLIB-DIR/classes:OUT-DIR/classes Main
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(dirname "$here")
std=$(cd "$1" && pwd -P); out=$2; shift 2
# OCAMLJC: an ocamljc build (default: this switch's); OCAMLJC_FLAGS: extra flags (-O3)
J=${OCAMLJC:-$here/_build/default/ocamljc.exe}
XF=${OCAMLJC_FLAGS:-}
# OCAMLJC_PRIMS: the primitive table of another build's runtime (bench/compare.py)
[ -n "${OCAMLJC_PRIMS:-}" ] || "$here/prims.sh"
CAP="$root/scripts/capped.sh -m 4G -t 600"
mkdir -p "$out/classes"
units=$(sed 's/,Std_exit$//' "$std/stdlib.units")
for f in "$@"; do
  case $f in *.ml) b=$(basename "${f%.*}"); units="$units,$(printf %s "${b:0:1}" | tr '[:lower:]' '[:upper:]')${b:1}" ;; esac
done
if [ -n "${JC_VIA_CMT:-}" ]; then
  # type with ocamlc and compile the .cmt files (the project tool's route)
  files=()
  for f in "$@"; do
    case $f in
      *.ml|*.mli)
        (cd "$(dirname "$f")" && $CAP ocamlc -bin-annot -c -nostdlib -nocwd -I "$std" -I . $XF -w -a "$(basename "$f")")
        case $f in *.ml) files+=("${f%.ml}.cmt") ;; esac
        cp "${f%.*}.cmi" "$out/" ;;
      *) files+=("$f") ;;
    esac
  done
  set -- "${files[@]}"
fi
OCAMLJC_LIST_JAVA=1 $CAP "$J" $XF -d "$out" -I "$std" -prims "${OCAMLJC_PRIMS:-$here/_build/prims.tsv}" -nostdlib -nocwd -w -a "$@" -main "$units,Std_exit"
CORE=$root/core/target/ocaml4j-core-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar
# Only the java emitter (for testing the compiler: emitter-test.sh) leaves sources for javac.
sources=()
if [[ -f "$out/.java-sources" ]]; then
  while IFS= read -r file; do sources+=("$out/$file"); done < "$out/.java-sources"
else
  sources=("$out"/*.java)
fi
if [[ -f "${sources[0]:-}" ]]; then
  $CAP javac -nowarn -d "$out/classes" -cp "$CORE:$std/classes:$out/classes" "${sources[@]}"
fi
