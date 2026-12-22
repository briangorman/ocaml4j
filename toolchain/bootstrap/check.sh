#!/usr/bin/env bash
# Checks a bootstrapped toolchain (bootstrap.sh) by using it: ocamlyacc and ocamllex generate a
# calculator's parser and lexer, ocamldep and ocamlc build it with the str library, the program
# runs (its #! line names PREFIX/bin/ocamlrun, which runs ocaml4j), the toplevel runs a script,
# ocamldoc writes HTML and the tools report the installation. Every command runs capped.
#
#   toolchain/bootstrap/check.sh [PREFIX]     (default toolchain/target/ocaml-5.5.2)
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; root="$(cd "$here/../.." && pwd)"
prefix="$(cd "${1:-$root/toolchain/target/ocaml-5.5.2}" && pwd)"
bin="$prefix/bin"
work="$(mktemp -d "${TMPDIR:-/tmp}/ocaml4j-check.XXXXXX")"
trap 'rm -rf "$work"' EXIT
cd "$work"
c() { "$root/scripts/capped.sh" -m 4G -t 600 "$@"; }
failed=0
check() { local what="$1"; shift; if "$@"; then echo "ok   $what"; else echo "FAIL $what"; failed=$((failed+1)); fi; }

cat > calc.mly <<'EOF'
%token <int> INT
%token PLUS TIMES EOL
%left PLUS
%left TIMES
%start main
%type <int> main
%%
main: expr EOL { $1 };
expr: INT { $1 } | expr PLUS expr { $1 + $3 } | expr TIMES expr { $1 * $3 };
EOF
cat > lexer.mll <<'EOF'
{ open Calc }
rule token = parse
  | [' ' '\t'] { token lexbuf } | '\n' { EOL } | ['0'-'9']+ as n { INT (int_of_string n) }
  | '+' { PLUS } | '*' { TIMES }
EOF
cat > main.ml <<'EOF'
(** A calculator built and run with the toolchain on the JVM. *)
let () =
  let r = Calc.main Lexer.token (Lexing.from_string "2 + 3 * 4\n") in
  Printf.printf "%d %s\n" r (String.concat "+" (Str.split (Str.regexp ",") "a,b"))
EOF
echo 'let xs = List.map succ [1; 2; 3];; Printf.printf "%d\n" (List.fold_left (+) 0 xs);;' > top.ml

check "ocamlyacc (WebAssembly)" c "$bin/ocamlyacc" calc.mly
check "ocamllex" c "$bin/ocamllex" -q lexer.mll
check "ocamldep" sh -c "'$root/scripts/capped.sh' -m 4G -t 600 '$bin/ocamldep' -sort calc.mli calc.ml lexer.ml main.ml > order.txt"
check "ocamlc" c "$bin/ocamlc" -I +str str.cma calc.mli calc.ml lexer.ml main.ml -o calc.byte
check "the program runs (#! ocamlrun)" sh -c "[ \"\$('$root/scripts/capped.sh' -m 4G -t 600 ./calc.byte)\" = '14 a+b' ]"
check "ocamlrun" sh -c "[ \"\$('$root/scripts/capped.sh' -m 4G -t 600 '$bin/ocamlrun' ./calc.byte)\" = '14 a+b' ]"
check "toplevel (ocaml)" sh -c "[ \"\$('$root/scripts/capped.sh' -m 4G -t 600 '$bin/ocaml' top.ml)\" = 9 ]"
check "ocamldoc" sh -c "'$root/scripts/capped.sh' -m 4G -t 600 '$bin/ocamldoc' -html -d . calc.mli 2>/dev/null && [ -f Calc.html ]"
check "ocamlobjinfo" sh -c "'$root/scripts/capped.sh' -m 4G -t 600 '$bin/ocamlobjinfo' calc.cmo | grep -q 'Unit name: Calc'"
check "ocamlc -where" sh -c "[ \"\$('$root/scripts/capped.sh' -m 4G -t 600 '$bin/ocamlc' -where)\" = '$prefix/lib/ocaml' ]"
check "ocamlrun -version" sh -c "'$bin/ocamlrun' -version | grep -q ocaml4j"
echo "toolchain check: $failed failed"
exit $(( failed > 0 ))
