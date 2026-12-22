#!/usr/bin/env bash
# Differential test runner: compile each tests/ocaml/**/*.ml with ocamlc, run it
# under ocamlrun and under ocamlj, and compare stdout, stderr and exit status.
# Every run is memory-capped (scripts/capped.sh) so a runaway test cannot take down the terminal.
#   tests/run-diff.sh [pattern]
set -uo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$root/env.sh"
work="${TMPDIR:-/tmp}/ocamlj-diff"
mkdir -p "$work"
limit="${OCAMLJ_TEST_TIMEOUT:-300}"
pass=0; fail=0; failed=()
for src in $(find "$root/tests/ocaml" -name '*.ml' | sort); do
  name="${src#$root/tests/ocaml/}"; name="${name%.ml}"
  [[ -n "${1:-}" && "$name" != *"$1"* ]] && continue
  out="$work/${name//\//_}"
  flags=$(sed -n '1s/^(\* ocamlc-flags: \(.*\) \*)$/\1/p' "$src")
  cp "$src" "$out.ml"
  ocamlc $flags -o "$out.byte" "$out.ml" 2>"$out.cerr" || { echo "COMPILE FAIL $name"; cat "$out.cerr"; fail=$((fail+1)); failed+=("$name"); continue; }
  OCAMLRUNPARAM= "$root/scripts/capped.sh" -m 4G -t "$limit" ocamlrun "$out.byte" >"$out.exp.out" 2>"$out.exp.err" </dev/null; exp=$?
  "$root/scripts/capped.sh" -m 6G -t "$limit" "$root/bin/ocamlj" "$out.byte" >"$out.act.out" 2>"$out.act.err" </dev/null; act=$?
  if cmp -s "$out.exp.out" "$out.act.out" && cmp -s "$out.exp.err" "$out.act.err" && [[ $exp == $act ]]; then
    pass=$((pass+1)); echo "ok   $name"
  else
    fail=$((fail+1)); failed+=("$name"); echo "FAIL $name (exit expected $exp, got $act)"
    diff "$out.exp.out" "$out.act.out" | head -10
    diff "$out.exp.err" "$out.act.err" | head -10
  fi
done
echo "passed $pass, failed $fail"
[[ $fail -eq 0 ]]
