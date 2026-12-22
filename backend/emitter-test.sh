#!/usr/bin/env bash
# Verify ocamljc's class files: against javac's for the same Java text, by the JDK's verifier, and
# without javac on the machine.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
cat > kernels.ml <<'ML'
let rec fib n = if n < 2 then 1 else fib (n - 1) + fib (n - 2)
let [@inline never] twice x = x + x
let plus x = twice x + 1
let choose b x y = if b then x else y
let boxed x : Obj.t = Obj.repr (x + 1)
let captured x = fun y -> x + y
let counter n =
  let cell = ref n in
  fun () -> incr cell; !cell
let arithmetic x y = (x + y) * (x - y) lxor (x lsl 2)
let less x y = x < y +. 0.
let rec countdown n acc = if n <= 0 then acc else countdown (n-1) (acc+1)
let slots a n =
  for i = 0 to n do a.(i) <- i * 3 done;
  a.(n)
let fallback n = try string_of_int (fib n) with Invalid_argument _ -> "bad"
let () =
  let next = Sys.opaque_identity (counter 10000) in
  for _ = 1 to 3 do Printf.printf "%d " (next ()) done;
  let f = Sys.opaque_identity (captured 7) in
  Printf.printf "%d %s %d %d\n" (plus 11) (choose true "yes" "no") (Obj.obj (boxed 42) : int) (f 9);
  Printf.printf "%s %d %d %d %b %b\n" (fallback 20) (arithmetic max_int 7)
    (countdown 100000 0) (slots (Array.make 2001 0) 2000)
    (less nan 2.) (less (-1.) 0.);
  try ignore (slots [||] 0) with Invalid_argument _ -> print_endline "bounds"
ML
ocamlopt -o reference kernels.ml
./reference >expected
for mode in direct java; do
  "$root/bin/ocamljc" -jvm-emitter "$mode" kernels.ml -o "$mode"
  OCAMLJ_JAVA_OPTS="-Xverify:all" "$mode/run" >actual
  diff -u expected actual
done
test -z "$(find direct -name '*.java')"
verify() { java -cp "$("$root/backend/corecp.sh")" "$root/backend/VerifyClasses.java" "$@"; }
verify direct/classes "$("$root/backend/jstd.sh")/classes"
# The same members, flags, exception tables and call lines as javac's, here and in the standard library.
"$root/backend/classdiff.py" direct/classes java/classes
OCAMLJ_EMITTER=java OCAMLJC_FLAGS= "$root/backend/stdlib.sh" jstd-java >/dev/null
OCAMLJ_EMITTER=direct OCAMLJC_FLAGS= "$root/backend/stdlib.sh" jstd-direct >/dev/null
mkdir -p jstd-java/classes
javac -nowarn -encoding UTF-8 -d jstd-java/classes -cp "$("$root/backend/corecp.sh")" jstd-java/*.java
"$root/backend/classdiff.py" jstd-direct/classes jstd-java/classes
# Reuse a Java build's directory: its stale sources must not be compiled.
echo 'let rec fib n = if n < 2 then 1 else fib (n-1) + fib (n-2)' >mathlib.ml
echo 'let () = print_int (Mathlib.fib 10)' >use.ml
"$root/bin/ocamljc" -jvm-emitter java mathlib.ml use.ml -o reused
mkdir -p blocked/bin
std=$("$root/backend/jstd.sh")
cat >hello.ml <<'ML'
let rec swap n a b = if n <= 0 then a else swap (n - 1) b a
let len a = -(Array.length a)
let () = print_endline "héllo"; print_int (swap 100001 2 3)
ML
echo invalid >reused/Main.java
printf '#!/bin/sh\necho unexpected javac >&2\nexit 1\n' >blocked/bin/javac
chmod +x blocked/bin/javac
OCAMLJ_JAVA_HOME="$work/blocked" \
  OCAMLJ_EMITTER= OCAMLJC_FLAGS= "$root/backend/jc.sh" "$std" reused hello.ml mathlib.ml use.ml
test ! -s reused/.java-sources
test "$(OCAMLJ_JAVA_OPTS=-Xverify:all reused/run)" = $'héllo\n389'
# With and without debug information.
for flags in "" -g; do
  rm -rf nojavac
  OCAMLJ_JAVA_HOME="$work/blocked" PATH="$work/blocked/bin:$PATH" \
    OCAMLJ_EMITTER= OCAMLJC_FLAGS="$flags" "$root/backend/jc.sh" "$std" nojavac kernels.ml
  java -Xverify:all --enable-native-access=ALL-UNNAMED --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
    -cp "$("$root/backend/corecp.sh"):$std/classes:nojavac/classes" Main >actual
  diff -u expected actual
done
echo 'Emitter verification passed'
