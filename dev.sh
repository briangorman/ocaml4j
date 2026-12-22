#!/usr/bin/env bash
# Developer helper: rebuild and run an OCaml file on ocamlj.
#   ./dev.sh build            rebuild the runtime
#   ./dev.sh run file.ml ...  compile with ocamlc and run on ocamlj (and on ocamlrun with --ref)
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$root/env.sh"
case "${1:-}" in
  build)
    mvn -q -o -DskipTests package -pl core,runtime,launcher 2>&1 | grep -E 'ERROR' | head -30 || true ;;
  run)
    shift
    src="$1"; shift
    out="${TMPDIR:-/tmp}/ocamlj-dev/$(basename "${src%.ml}").byte"
    mkdir -p "$(dirname "$out")"
    ocamlc -o "$out" "$src"
    OCAMLJ_JAVA_OPTS="-Docamlj.debug=true ${OCAMLJ_JAVA_OPTS:-}" "$root/scripts/capped.sh" -m 6G -t 600 "$root/bin/ocamlj" "$out" "$@" ;;
  *) echo "usage: dev.sh build | run file.ml [args]" >&2; exit 2 ;;
esac
