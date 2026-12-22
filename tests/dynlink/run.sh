#!/usr/bin/env bash
# Bytecode Dynlink: a program loads a .cmo and a .cma at run time; plugins use the
# program's modules and raise exceptions back; a missing file and an unresolved unit fail as they
# should. The output under ocamlj must equal ocamlrun's. Every run is memory-capped.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$here/../.."
work="${TMPDIR:-/tmp}/ocamlj-dynlink-test"; rm -rf "$work"; mkdir -p "$work"
cp "$here"/*.ml "$work"/ && cd "$work" || exit 2
ocamlc -c registry.ml \
  && ocamlc -I +dynlink dynlink.cma registry.cmo main.ml -o main.byte \
  && ocamlc -c plugin_a.ml && ocamlc -c plugin_b_util.ml plugin_b.ml \
  && ocamlc -a plugin_b_util.cmo plugin_b.cmo -o plugin_b.cma \
  && ocamlc -c registry_v2.ml && ocamlc -c bad.ml || { echo "build failed"; exit 2; }
"$root/scripts/capped.sh" -m 2G -t 120 ocamlrun main.byte > exp.txt 2>&1; exp=$?
"$root/scripts/capped.sh" -m 4G -t 300 "$root/bin/ocamlj" main.byte > act.txt 2>&1; act=$?
if [[ $exp == "$act" ]] && cmp -s exp.txt act.txt; then echo "ok   dynlink"; exit 0; fi
echo "FAIL dynlink (exit $exp vs $act)"; diff exp.txt act.txt | head -20; exit 1
