#!/usr/bin/env bash
# Differential tests for ocamljc (M15/M16): compiles each tests/ocaml/**/*.ml with ocamljc, runs
# it on the JVM, and compares stdout, stderr and exit status with ocamlopt's (ocamlrun's when
# ocamlopt cannot build the test).
#   backend/difftest.sh [pattern]
set -uo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
case "$(ocamlc -version 2>/dev/null)" in
  5.5.*) command -v javac >/dev/null || source "$root/env.sh" >/dev/null 2>&1 ;;
  *) source "$root/env.sh" >/dev/null 2>&1 ;;
esac
std="$("$root/backend/jstd.sh")" || exit 1   # JSTD: a stdlib built elsewhere
CORE="$("$root/backend/corecp.sh")"
# Known differences from ocamlopt, by design (space-separated test names; none at present).
known=""
work="$root/backend/_build/diff${DIFF_TAG:+-$DIFF_TAG}"
mkdir -p "$work"
pass=0; fail=0; knownf=0
for src in $(find "$root/tests/ocaml" -name '*.ml' | sort); do
  name="${src#$root/tests/ocaml/}"; name="${name%.ml}"
  [[ -n "${1:-}" && "$name" != *"$1"* ]] && continue
  d="$work/${name//\//_}"; rm -rf "$d"; mkdir -p "$d"
  flags=$(sed -n '1s/^(\* ocamlc-flags: \(.*\) \*)$/\1/p' "$src")
  m="$(basename "$name")"; cp "$src" "$d/$m.ml"
  # the reference is ocamlopt (compiled code implements native semantics: shared constants,
  # native linking), else ocamlrun for tests ocamlopt cannot build
  pkgs=""   # only the libraries the test uses: linking more changes object ids
  grep -q "Unix\." "$src" && pkgs="$pkgs,unix"
  grep -q "Str\." "$src" && pkgs="$pkgs,str"
  grep -qE "Thread\.|Event\." "$src" && pkgs="$pkgs,threads.posix"
  oflags=$(sed -E 's/\.cma([^[:alnum:]_]|$)/.cmxa\1/g' <<<"$flags")   # (BSD sed has no \b)
  if (cd "$d" && ocamlfind ocamlopt ${pkgs:+-package ${pkgs#,} -linkpkg} $oflags -o "$d/p.exe" "$m.ml") >"$d/native.log" 2>&1; then
    OCAMLRUNPARAM= "$root/scripts/capped.sh" -m 4G -t 120 "$d/p.exe" >"$d/exp.out" 2>"$d/exp.err" </dev/null; exp=$?
  elif (cd "$d" && ocamlc $flags -o "$d/p.byte" "$m.ml") >"$d/bytecode.log" 2>&1; then
    OCAMLRUNPARAM= "$root/scripts/capped.sh" -m 4G -t 120 ocamlrun "$d/p.byte" >"$d/exp.out" 2>"$d/exp.err" </dev/null; exp=$?
  else
    fail=$((fail+1))
    echo "REFERENCE COMPILE FAIL $name (see $d/native.log and $d/bytecode.log)"
    continue
  fi
  g=$(grep -qw -- -g <<<"$flags" && echo -g || true)
  if ! (cd "$d" && OCAMLJC_FLAGS="${OCAMLJC_FLAGS:-} $g" "$root/backend/jc.sh" "$std" "$d/jvm" "$m.ml") >"$d/jc.log" 2>&1; then
    fail=$((fail+1)); echo "COMPILE FAIL $name: $(grep -m1 -iE 'error|exception' "$d/jc.log")"; continue
  fi
  "$root/scripts/capped.sh" -m 6G -t 120 java --enable-native-access=ALL-UNNAMED --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --add-exports=java.base/jdk.internal.access=ALL-UNNAMED -Xmx3g \
    -cp "$CORE:$std/classes:$d/jvm/classes" Main >"$d/act.out" 2>"$d/act.err" </dev/null; act=$?
  grep -v "^WARNING" "$d/act.err" > "$d/act.err2"
  if cmp -s "$d/exp.out" "$d/act.out" && cmp -s "$d/exp.err" "$d/act.err2" && [[ $exp == $act ]]; then
    pass=$((pass+1)); echo "ok   $name"
  elif [[ " $known " == *" $name "* ]]; then
    knownf=$((knownf+1)); echo "KNOWN $name (a known difference, see the top of this script)"
  else
    fail=$((fail+1)); echo "FAIL $name (exit expected $exp, got $act): $(diff "$d/exp.out" "$d/act.out" | head -3 | tr '\n' ' ') $(diff "$d/exp.err" "$d/act.err2" | head -3 | tr '\n' ' ')" | cut -c1-400
  fi
done
echo "passed $pass, failed $fail, known differences $knownf"
if (( pass + knownf == 0 )); then
  echo "No differential tests completed" >&2
  exit 1
fi
[[ $fail == 0 ]]
