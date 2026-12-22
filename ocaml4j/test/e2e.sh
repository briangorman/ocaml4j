#!/usr/bin/env bash
# End-to-end checks of bin/ocaml4j on scratch projects: new, build, run, test, incremental
# rebuilds and error reporting. Usage: ocaml4j/test/e2e.sh
set -uo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
work="$(mktemp -d "${TMPDIR:-/tmp}/ocaml4j-e2e.XXXXXX")"
trap 'rm -rf "$work"' EXIT
J() { "$root/scripts/capped.sh" -m 6G -t 900 "$root/bin/ocaml4j" "$@"; }
fails=0
expect() { # name expected actual
  if [[ "$2" == "$3" ]]; then echo "ok   $1"; else echo "FAIL $1: expected [$2], got [$3]"; fails=$((fails + 1)); fi
}
counts() { grep -o '[0-9]* compiled, [0-9]* up to date' <<<"$1" | tail -1; }

cd "$work"
J new hello >/dev/null
cd hello
out=$(J build 2>&1); expect "first build" "7 compiled, 0 up to date" "$(counts "$out")"
expect "run" "Hello, hello!" "$(J run 2>/dev/null)"
out=$(J test 2>&1); expect "test passes" "ocaml4j: tests passed" "$(tail -1 <<<"$out")"
out=$(J build 2>&1); expect "no-op rebuild" "0 compiled, 7 up to date" "$(counts "$out")"
# an implementation change behind an unchanged interface: dependents are not recompiled
echo 'let message name = "Hi, " ^ name ^ "!"' > src/greeting.ml
out=$(J build -v 2>&1)
expect "impl change recompiles one module" "impl src/greeting.ml" "$(grep -o 'impl .*' <<<"$out" | tr '\n' ' ' | sed 's/ $//')"
expect "run after change" "Hi, hello!" "$(J run 2>/dev/null)"
# an interface change recompiles its users
printf 'val message : string -> string\nval shout : string -> string\n' > src/greeting.mli
echo 'let message name = "Hi, " ^ name ^ "!" let shout = String.uppercase_ascii' > src/greeting.ml
out=$(J build -v 2>&1)
expect "intf change recompiles users" "intf src/greeting.mli impl src/greeting.ml impl src/main.ml impl test/test_greeting.ml" \
  "$(grep -oE '(intf|impl) .*' <<<"$out" | tr '\n' ' ' | sed 's/ $//')"
# type errors are reported with the file name and fail the build
echo 'let message name = name + 1 let shout = String.uppercase_ascii' > src/greeting.ml
out=$(J build 2>&1); status=$?
expect "type error exit status" 1 "$status"
expect "type error location" 'File "src/greeting.ml", line 1:' "$(grep -m1 '^File' <<<"$out")"
# the fix is picked up (the failed task was not recorded as done)
echo 'let message name = "Hey, " ^ name ^ "!" let shout = String.uppercase_ascii' > src/greeting.ml
expect "fixed" "Hey, hello!" "$(J run 2>/dev/null)"
# a failing test fails ocaml4j test
echo 'let () = assert (Greeting.message "x" = "nope")' > test/test_greeting.ml
J test >/dev/null 2>&1; expect "failing test exit status" 1 "$?"
# module cycles are reported
echo 'let x = B.y' > src/a.ml; echo 'let y = A.x' > src/b.ml
out=$(J build 2>&1)
expect "cycle" "ocaml4j: modules depend on each other in a cycle: A -> B -> A" "$(grep -m1 cycle <<<"$out")"
rm src/a.ml src/b.ml
# project.edn errors name the key
cp project.edn project.edn.bak
sed -i 's/:type :executable/:type :binary/' project.edn
expect "project error" "ocaml4j: ./project.edn: :targets :app :type must be one of :executable, :library, :test" "$(J build 2>&1)"
mv project.edn.bak project.edn
J clean; expect "clean" "no" "$([[ -d _build ]] && echo yes || echo no)"
echo "$fails failed"
exit $((fails > 0))
