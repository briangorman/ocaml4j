#!/usr/bin/env bash
# Integration regressions for mixed compiler inputs and liveness across split Java methods.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
case "$(ocamlc -version 2>/dev/null)" in
  5.5.*) command -v javac >/dev/null || source "$root/env.sh" ;;
  *) source "$root/env.sh" ;;
esac
std=$(cd "${1:-$("$root/backend/jstd.sh")}" && pwd -P)
compiler=${OCAMLJC:-$root/backend/_build/default/ocamljc.exe}
cap=("$root/scripts/capped.sh" -m 4G -t 120)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"

cat > unchecked.ml <<'ML'
let check value = assert (Sys.opaque_identity value)
ML
cp unchecked.ml checked.ml
cp unchecked.ml source.ml
"${cap[@]}" ocamlc -bin-annot -noassert -c unchecked.ml
"${cap[@]}" ocamlc -bin-annot -c checked.ml
mkdir cmt
# The checks on generated code read the Java text, which the default emitter assembles itself.
"${cap[@]}" "$compiler" -jvm-emitter java -nostdlib -nocwd -I "$std" -I "$work" -d cmt checked.cmt unchecked.cmt source.ml
# A unit with assertions removed may be entirely direct. Inspect that output too.
assertion_output() {
  if [[ -f "$1/$2.java" ]]; then
    cat "$1/$2.java"
  else
    javap -classpath "$1/classes" -c "$2"
  fi
}
assertion_output cmt M_Unchecked >unchecked.txt
grep -q EXN_Assert_failure cmt/M_Checked.java
if grep -q EXN_Assert_failure unchecked.txt; then
  echo "The unchecked artifact emitted an assertion" >&2
  exit 1
fi
grep -q EXN_Assert_failure cmt/M_Source.java || {
  echo "The unchecked artifact disabled assertions in a later source unit" >&2
  exit 1
}

mkdir cli
"${cap[@]}" "$compiler" -jvm-emitter java -noassert -nostdlib -nocwd -I "$std" -I "$work" -d cli checked.cmt source.ml
grep -q EXN_Assert_failure cli/M_Checked.java
assertion_output cli M_Source >source.txt
if grep -q EXN_Assert_failure source.txt; then
  echo "The checked artifact overrode -noassert in a later source unit" >&2
  exit 1
fi

filler() {
  # enough calls for a split even when their call sites need no exception checks
  for ((i=0; i<640; i++)); do
    echo '  ignore (Sys.getenv_opt "OCAMLJ_SPLIT_TEST");'
  done
}
{
  cat <<'ML'
let [@inline never] check n =
  let weak = Weak.create 2 in
  let survivor = Bytes.make n 'l' in
  Weak.set weak 1 (Some survivor);
  let read = Sys.opaque_identity (fun () -> Bytes.get survivor 0) in
  let cell = Bytes.make n 'f' in
  Weak.set weak 0 (Some cell);
  Printf.printf "function length=%d\n" (Bytes.length cell);
ML
  filler
  cat <<'ML'
  Gc.full_major ();
  Printf.printf "function collected=%b\n" (not (Weak.check weak 0));
  Printf.printf "captured value live=%b\n" (Weak.check weak 1 && read () = 'l')

let () = check (Sys.opaque_identity 17)
let weak = Weak.create 2
;;
  try
    let cell = Bytes.make (Sys.opaque_identity 23) 'i' in
    Weak.set weak 0 (Some cell);
    Printf.printf "init length=%d\n" (Bytes.length cell);
ML
  filler
  cat <<'ML'
    Gc.full_major ();
    Printf.printf "init collected=%b\n" (not (Weak.check weak 0));
    let abandoned = Bytes.make (Sys.opaque_identity 27) 'e' in
    Weak.set weak 1 (Some abandoned);
    if Sys.opaque_identity true then raise Exit;
    Printf.printf "unreachable=%d\n" (Bytes.length abandoned)
  with Exit ->
    Gc.full_major ();
    Printf.printf "exception collected=%b\n" (not (Weak.check weak 1))
ML
} > split.ml

"${cap[@]}" ocamlopt -o native.exe split.ml
"${cap[@]}" ./native.exe > expected
OCAMLJC_FLAGS="-jvm-emitter java" "$root/backend/jc.sh" "$std" jvm split.ml
grep -q 'static Object .*\$p0(' jvm/M_Split.java
grep -q 'static void init\$' jvm/M_Split.java
OCAMLJC_FLAGS= "$root/backend/jc.sh" "$std" direct split.ml
for out in jvm direct; do
  "${cap[@]}" java -Xint -Xmx1g --enable-native-access=ALL-UNNAMED \
    --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
    --add-exports=java.base/jdk.internal.access=ALL-UNNAMED \
    -cp "$("$root/backend/corecp.sh"):$std/classes:$out/classes" Main > actual
  diff -u expected actual
done

# Typed records across units: code inlined from the unit that declares a record keeps that unit's
# record sites (exported in its .cmx), so its accesses test for the record's exact class (TRec).
mkdir trec
cat > trec/vec.ml <<'ML'
type 'a t = { mutable storage : 'a array; mutable first : int; mutable last : int; hint : int }
let make hint = { storage = [||]; first = 0; last = 0; hint }
let size v = v.last - v.first
let push v x =
  if v.last >= Array.length v.storage then begin
    let s = Array.make (max 4 (2 * Array.length v.storage)) x in
    Array.blit v.storage 0 s 0 v.last;
    v.storage <- s
  end;
  v.storage.(v.last) <- x;
  v.last <- v.last + 1
let pop_front v = let x = v.storage.(v.first) in v.first <- v.first + 1; x
ML
cat > trec/user.ml <<'ML'
let () =
  let v = Vec.make 3 in
  for i = 1 to 10 do Vec.push v (i * i) done;
  let a = Vec.pop_front v in
  let w : int Vec.t = Marshal.from_string (Marshal.to_string v []) 0 in
  Vec.push w 1000;
  Printf.printf "%d %d %d %d %d\n" a (Vec.size v) (Vec.size w) v.Vec.last (Vec.pop_front w)
ML
(cd trec && "${cap[@]}" ocamlfind ocamlopt -o native.exe vec.ml user.ml && "${cap[@]}" ./native.exe > expected)
OCAMLJC_FLAGS="-jvm-emitter java" "$root/backend/jc.sh" "$std" trec/jvm trec/vec.ml trec/user.ml
grep -q 'TRec1_R4_14\.gl2(' trec/jvm/M_User.java || { echo "Vec's int fields in User are not typed" >&2; exit 1; }
"${cap[@]}" java -Xmx1g --enable-native-access=ALL-UNNAMED \
  --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED \
  -cp "$("$root/backend/corecp.sh"):$std/classes:trec/jvm/classes" Main > trec/actual
diff -u trec/expected trec/actual
# Differential tests cover the results. Check that the optimized and fallback
# paths remain present where intended, including the first polling threshold.
cp "$root/tests/ocaml/basic/local_optimizations.ml" .
"${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -jvm-emitter java -d cli local_optimizations.ml
python3 - <<'PY'
import pathlib, re
source = pathlib.Path('cli/M_Local_optimizations.java').read_text()
def method(name):
    # Compilenv uses '$' on macOS and '.' (mangled as '$2e') on Linux.
    signature = r'public static (?:long|double) camlLocal_optimizations\$(?:2e)?' + name + r'_\d+\$u\('
    match = re.search(signature, source)
    assert match, name
    return source[match.start():].split('\n\npublic static ', 1)[0]

assert 'new Block' not in method('pair')
assert 'new Block' not in method('local_float') and 'double r_' in method('local_float')
assert '77L' not in method('masked') and '* 3L' in method('masked')
assert '<< 1' not in method('product') and '<< 1' in method('wide')
assert 'Rt.poll()' not in method('short') and 'Rt.poll()' in method('threshold')
assert 'Rt.ai(' not in method('short')
assert 'for (int ' in method('mark') and 'for (long ' in method('mark')
assert 'Rt.ai(' not in method('mark').split('} else {')[0] and 'Rt.ai(' in method('mark')
PY
# Array syntax has a ghost identifier sharing the application's source range.
# Keep boolean sites specialized through both the source and typed-tree paths.
cp "$root/tests/ocaml/basic/flag_array.ml" .
ocamlc -bin-annot -c flag_array.ml
for input in flag_array.ml flag_array.cmt; do
  mkdir "out-$input"
  cp flag_array.cmi "out-$input/"
  "${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -prims "$root/backend/_build/prims.tsv" \
    -jvm-emitter java -d "out-$input" "$input"
  source_file="out-$input/M_Flag_array.java"
  for method in makeFlags getFlag setFlag aseti; do grep -q "Rt\.$method(" "$source_file"; done
done
# Verify the passes actually fired, in addition to comparing behavior in difftest.
cp "$root/tests/ocaml/basic/delayed_record.ml" .
mkdir out-local
"${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -prims "$root/backend/_build/prims.tsv" \
  -jvm-emitter java -d out-local delayed_record.ml
python3 - <<'PY'
import pathlib, re
def worker(unit, name):
    source = pathlib.Path(f'out-local/M_{unit}.java').read_text()
    return re.search(r'public static long caml' + unit + r'\$2e' + name + r'_\d+\$u\(.*?\n\}\n\n', source, re.S)[0]

exercise = worker('Delayed_record', 'exercise')
assert exercise.index('while (') < exercise.index('new TRec1_R2_2(') < exercise.index('$2epush_')
PY
# Lists read as ints in the unit hold them in their cells. Ones that reach a polymorphic
# reader, or leave the unit, keep their boxes.
cat > cells.ml <<'ML'
let local l = List.fold_left ( + ) 0 (List.filter (fun x -> x land 1 = 0) (List.map (fun x -> x * 3) l))
let sorted l = List.length (List.sort compare (List.map (fun x -> x * 3) l))
let returned l = List.map (fun x -> x * 3) l
let stored l = Some (List.map (fun x -> x * 3) l)
let partly l = match List.map (fun x -> x * 3) l with x :: _ -> Hashtbl.hash x | [] -> 0
ML
"${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -jvm-emitter java -d cli cells.ml
python3 - <<'PY'
import pathlib, re
source = pathlib.Path('cli/M_Cells.java').read_text()
def method(name):
    bodies = re.findall(r'public static \w+ camlCells\$(?:2e)?' + name + r'_\d+(?:\$u)?\(.*?(?=\n\npublic static |\Z)', source, re.S)
    assert bodies, name
    return '\n'.join(bodies)

assert 'new TRec.R2_1(' in method('local') and 'new Block2(' not in method('local')
for name in ('sorted', 'returned', 'stored', 'partly'):
    assert 'TRec.R2_1' not in method(name) and 'new Block2(' in method(name), name
PY
# Array.make from a constant, of a type that has blocks too, starts as pointers. let rec records are
# made once, as their typed class, where the int fields are proven. From source and typed tree.
cat > starts.ml <<'ML'
type colour = Red | Green
type 'a alias = 'a list
type node = { mutable parent : node; mutable bb : string option; mutable dfs : int }
let lists n = Array.make n []
let aliased n : int alias array = Array.make n []
let options n : string option array = Array.make n None
let colours n = Array.make n Red
let ints n = Array.make n 0
let any n x = Array.make n x
let known n = let rec r = { parent = r; bb = None; dfs = n + 1 } in r
let unknown f = let rec r = { parent = r; bb = None; dfs = f () } in r
ML
ocamlc -bin-annot -c starts.ml
for input in starts.ml starts.cmt; do
  mkdir "out-$input"
  cp starts.cmi "out-$input/"
  "${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -prims "$root/backend/_build/prims.tsv" \
    -jvm-emitter java -d "out-$input" "$input"
  python3 - "out-$input/M_Starts.java" <<'PY'
import pathlib, re, sys
source = pathlib.Path(sys.argv[1]).read_text()
def method(name):
    bodies = re.findall(r'public static \w+ camlStarts\$(?:2e)?' + name + r'_\d+(?:\$u)?\(.*?(?=\n\npublic static |\Z)', source, re.S)
    assert bodies, name
    return '\n'.join(bodies)

for name in ('lists', 'aliased', 'options'):
    assert 'Rt.makePointers(' in method(name), name
assert 'makeVect(' in method('colours')  # enumerations are ints (byte[] storage removed)
assert 'makeVect(' in method('ints')
assert 'Rt.makeGeneric(' in method('any')
assert 'allocDummy(' not in method('known') and method('known').count('new TRec1_R3_4(') == 1
assert 'updateDummy(' in method('unknown')
PY
done
# Functors that reach their definition through other functors, each seen through a signature, are
# expanded in another unit too, at every level. Never_inline holds at the application and inside the
# chain, and a chain whose middle unit's facts are missing stays a call: none may leave a free name.
functors() { # DIR OUT: compile with both emitters, compare with native
  local dir=$1 emitter; shift
  (cd "$dir" && "${cap[@]}" ocamlfind ocamlopt -w -a -o native.exe "$@" && "${cap[@]}" ./native.exe > expected)
  for emitter in java direct; do
    (cd "$dir" && OCAMLJC_FLAGS="-jvm-emitter $emitter" "$root/backend/jc.sh" "$std" "$emitter" "$@")
    "${cap[@]}" java -Xverify:all -Xmx1g --enable-native-access=ALL-UNNAMED \
      --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --add-exports=java.base/jdk.internal.access=ALL-UNNAMED \
      -cp "$("$root/backend/corecp.sh"):$std/classes:$dir/$emitter/classes" Main > "$dir/$emitter.out"
    diff -u "$dir/expected" "$dir/$emitter.out"
  done
}
calls() { # FILE PATTERN EXPECTED
  local n
  n=$( (grep -o "$2" "$1" || true) | wc -l)
  [[ $n == "$3" ]] || { echo "$1: $n calls of $2 instead of $3" >&2; exit 1; }
}
mkdir ranked
cp "$root/backend/bench/functors/wrappers/"{ranked.mli,ranked.ml,client.ml} ranked/
functors ranked ranked.mli ranked.ml client.ml
[[ $(cat ranked/expected) == "3 7 5 0 2 true" ]]
calls ranked/java/M_Client.java 'M_Ranked\.camlRanked$2efunctor_' 1

mkdir nested
cat > nested/inner.mli <<'ML'
module type S = sig val v : int end
module Make (X : S) : sig val get : unit -> int end
module Opaque (X : S) : sig val get : unit -> int end
ML
cat > nested/inner.ml <<'ML'
module type S = sig val v : int end
module Base (X : S) = struct let count = ref X.v let get () = incr count; !count end
module Make (X : S) = struct include Base (X) end
module Opaque (X : S) = struct include Base [@inlined never] (X) end
ML
cat > nested/outer.mli <<'ML'
module Make (X : Inner.S) : sig val get : unit -> int end
module Opaque (X : Inner.S) : sig val get : unit -> int end
ML
cat > nested/outer.ml <<'ML'
module Make (X : Inner.S) = struct include Inner.Make (X) end
module Opaque (X : Inner.S) = struct include Inner.Opaque (X) end
ML
cat > nested/use.ml <<'ML'
module X = struct let v = 10 end
module A = Outer.Make (X)
module B = Outer.Make (X)
module C = Outer.Opaque (X)
let () = ignore (A.get ()); Printf.printf "%d %d %d\n" (A.get ()) (B.get ()) (C.get ())
ML
functors nested inner.mli inner.ml outer.mli outer.ml use.ml
calls nested/java/M_Use.java 'M_Outer\.camlOuter$2e[A-Za-z]*_[0-9]*(' 1
calls nested/java/M_Use.java 'M_Inner\.camlInner$2e[A-Za-z]*_[0-9]*(' 0
# Without the inner unit's .cmx its functors are unknown: all three applications are calls.
mkdir nested/missing
cp nested/java/*.{cmi,cmx} nested/missing/
rm nested/missing/inner.cmx
"${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -prims "$root/backend/_build/prims.tsv" \
  -jvm-emitter java -d nested/missing -w -a nested/use.ml
calls nested/missing/M_Use.java 'M_Outer\.camlOuter$2e[A-Za-z]*_[0-9]*(' 3
# One copy of the base fits the limit for one application and is expanded. Two do not: a call stays.
mkdir budget
{
  echo 'module type S = sig val v : int end'
  echo 'module Base (X : S) = struct'
  for ((i=0; i<200; i++)); do echo "let f$i x = if x > $i then x * X.v + $i else x - X.v"; done
  echo 'let get () = f0 3 + f199 200 end'
  echo 'module Make (X : S) = struct include Base (X) module Other = Base (X) end'
  echo 'module Single (X : S) = struct include Base (X) end'
} > budget/big.ml
echo 'module type S = sig val v : int end module Make (X : S) : sig val get : unit -> int end module Single (X : S) : sig val get : unit -> int end' > budget/big.mli
echo 'module X = struct let v = 7 end module A = Big.Make (X) module B = Big.Single (X) let () = Printf.printf "%d %d\n" (A.get ()) (B.get ())' > budget/small.ml
functors budget big.mli big.ml small.ml
calls budget/java/M_Small.java 'M_Big\.camlBig$2e[A-Za-z]*_[0-9]*(' 1
# A copy of a functor whose argument defines the key type as an int stores keys in long fields and
# passes them unboxed (record_sites, Functor_inline.facts), the standard library's and another unit's
# functors alike, also through a functor that applies one to its own parameter. A string, a key type
# made abstract, or another copy of the same source keeps generic storage. Comparators still run.
mkdir keys
cat > keys/lib.ml <<'ML'
module type ORD = sig type t val compare : t -> t -> int end
module Tree (O : ORD) = struct
  type t = Leaf | Node of { l : t; v : O.t; r : t; size : int }
  let size = function Leaf -> 0 | Node { size; _ } -> size
  let rec add x = function
    | Leaf -> Node { l = Leaf; v = x; r = Leaf; size = 1 }
    | Node { l; v; r; _ } as t ->
        let c = O.compare x v in
        if c = 0 then t
        else
          let l, r = if c < 0 then (add x l, r) else (l, add x r) in
          Node { l; v; r; size = size l + size r + 1 }
end
module Index (K : Map.OrderedType) = struct
  module M = Map.Make (K)
  let count l = M.cardinal (List.fold_left (fun m k -> M.add k () m) M.empty l)
end
module Stack (O : ORD) = struct
  type t = { mutable data : O.t array; mutable size : int }
  let push s x =
    if s.size = Array.length s.data then begin
      let d = Array.make (max 4 (2 * s.size)) x in
      Array.blit s.data 0 d 0 s.size;
      s.data <- d
    end;
    s.data.(s.size) <- x;
    s.size <- s.size + 1
  let top s = s.data.(s.size - 1)
end
ML
cat > keys/ints.ml <<'ML'
let calls = ref 0
module M = Map.Make (struct type t = int let compare (a : int) b = incr calls; compare b a end)
let run () = M.bindings (List.fold_left (fun m k -> M.add k k m) M.empty [ 3; max_int; 1; min_int; 3 ]), !calls > 0
ML
echo 'module M = Map.Make (String) let run () = M.cardinal (M.add "a" 1 (M.add "b" 2 M.empty))' > keys/strings.ml
echo 'module K : sig include Map.OrderedType val of_int : int -> t end = struct include Int let of_int x = x end
module M = Map.Make (K) let run () = M.cardinal (M.add (K.of_int 1) () M.empty)' > keys/hidden.ml
cat > keys/both.ml <<'ML'
module TI = Lib.Tree (Int)
module TS = Lib.Tree (String)
module II = Lib.Index (Int)
module SI = Lib.Index (String)
let run () = TI.size (TI.add 2 (TI.add 1 TI.Leaf)), TS.size (TS.add "a" TS.Leaf), II.count [ 1; 2; 1 ], SI.count [ "a" ]
ML
cat > keys/stacks.ml <<'ML'
module SI = Lib.Stack (Int)
module SS = Lib.Stack (String)
let run () =
  let a = { SI.data = [||]; size = 0 } and b = { SS.data = [||]; size = 0 } in
  for i = 1 to 9 do SI.push a (i * i); SS.push b (string_of_int i) done;
  SI.top a + int_of_string (SS.top b)
ML
cat > keys/main.ml <<'ML'
let () =
  let b, called = Ints.run () in
  let a, c, d, e = Both.run () in
  Printf.printf "%s %b %d %d %d %d %d %d %d\n" (String.concat "," (List.map (fun (k, _) -> string_of_int k) b)) called
    (Strings.run ()) (Hidden.run ()) a c d e (Stacks.run ())
ML
functors keys lib.ml ints.ml strings.ml hidden.ml both.ml stacks.ml main.ml
grep -q 'TRec1_R5_18' keys/java/M_Ints.java
grep -q 'camlInts$2eadd_[0-9]*$u(long' keys/java/M_Ints.java
calls keys/java/M_Strings.java 'TRec1_R5_' 0
calls keys/java/M_Hidden.java 'TRec1_R5_18' 0
grep -q 'TRec1_R4_10' keys/java/M_Both.java     # Tree (Int): key and size
grep -q 'TRec1_R4_8' keys/java/M_Both.java      # Tree (String): size only
grep -q 'TRec1_R5_18' keys/java/M_Both.java     # Index (Int) applies Map.Make (K) to an int
grep -q 'new Block5(' keys/java/M_Both.java     # Index (String)
# An array of the element type: an int array for Int (push takes an unboxed long), a polymorphic
# buffer for String
grep -q 'camlStacks$2epush_[0-9]*$u(Object s_[0-9]*, long' keys/java/M_Stacks.java
grep -q 'Rt.aseti(' keys/java/M_Stacks.java
grep -q 'Rt.arraySet(' keys/java/M_Stacks.java
# A unit whose interface hides its copies keeps only the functions it uses (prune_modules): five
# Map copies' unused functions are gone, a copy's effect at initialization happens in order, the
# stateful copies keep their own state and exceptions, and an exported copy keeps everything.
mkdir hidden
cat > hidden/prog.mli <<'ML'
val run : unit -> string
module Shown : Map.S with type key = int
ML
cat > hidden/prog.ml <<'ML'
module K = struct type t = int let compare (a : int) b = compare a b end
module Noisy (X : sig val name : string end) = struct
  let () = print_endline ("init " ^ X.name)
  module M = Map.Make (K)
  let used m = M.find 1 m
  let unused m = M.fold (fun _ v a -> v + a) m 0
end
module A = Map.Make (K) module B = Map.Make (K) module C = Map.Make (K)
module D = Map.Make (K) module E = Map.Make (K)
module N1 = Noisy (struct let name = "one" end)
module N2 = Noisy (struct let name = "two" end)
module Counter () = struct let n = ref 0 exception Stop of int let next () = incr n; !n end
module C1 = Counter () module C2 = Counter ()
module Shown = Map.Make (K)
let run () =
  let m = A.add 1 1 (B.find 2 (B.add 2 A.empty B.empty)) in
  let n = C.cardinal (C.add 1 1 C.empty) + D.find 1 (D.singleton 1 2) + E.cardinal E.empty in
  ignore (C1.next ()); ignore (C1.next ());
  let stop = try raise (C1.Stop (C2.next ())) with C2.Stop _ -> "wrong" | C1.Stop k -> string_of_int k in
  Printf.sprintf "%d %d %d %d %s" (A.find 1 m) n (N1.used (N1.M.singleton 1 5)) (C1.next ()) stop
ML
cat > hidden/main.ml <<'ML'
let () = print_endline (Prog.run ()); print_int (Prog.Shown.cardinal (Prog.Shown.singleton 1 1)); print_newline ()
ML
functors hidden prog.mli prog.ml main.ml
[[ $(head -1 hidden/expected) == "init one" ]]
for name in filter partition union to_seq_from; do
  [[ $(grep -Ec "public static \w+ camlProg\\\$2e${name}_[0-9]+\(" hidden/java/M_Prog.java) == 1 ]] # Shown's only
done
# Typed record classes come with the program, not the runtime: each output has those it uses, once,
# from allocations and reads alike, under both emitters; the runtime has only the int list cell.
runtime_jar=$root/core/target/ocaml4j-core-$(<"$root/core/target/classes/META-INF/ocaml4j/version").jar
if unzip -l "$runtime_jar" | grep 'TRec[$0-9]' | grep -v 'TRec\$R2_1\.class\|TRec\$[0-9]*\.class' | grep -q .; then
  echo "The runtime ships typed record layouts" >&2
  exit 1
fi
corecp=$("$root/backend/corecp.sh")
run_main() { # CLASSPATH...: runs Main, verified
  "${cap[@]}" java -Xverify:all -Xmx1g --enable-native-access=ALL-UNNAMED \
    --add-exports=java.base/jdk.internal.vm=ALL-UNNAMED --add-exports=java.base/jdk.internal.access=ALL-UNNAMED \
    -cp "$corecp:$std/classes:$(IFS=:; echo "$*")" Main
}
mkdir layouts
cp "$root/tests/ocaml/basic/trec_layouts.ml" layouts/
(cd layouts && "${cap[@]}" ocamlfind ocamlopt -package unix -o native.exe trec_layouts.ml && "${cap[@]}" ./native.exe > expected)
for emitter in java direct; do
  (cd layouts && OCAMLJC_FLAGS="-jvm-emitter $emitter" "$root/backend/jc.sh" "$std" "$emitter" trec_layouts.ml)
  run_main "layouts/$emitter/classes" > "layouts/$emitter.out"
  diff -u layouts/expected "layouts/$emitter.out"
  for c in TRec1_R4_6 TRec1_R4_2 TRec1_R3_5 TRec1_R2_2 TRec1_R3_4 TRec1_L7_3 TRec1_L8_1 TRec1_L6_6; do
    test -s "layouts/$emitter/classes/$c.class" || { echo "$emitter: no $c" >&2; exit 1; }
  done
  if ls "layouts/$emitter/classes" | grep -q 'TRec1_L[0-9]*_[0-9]*\$\|TRec1_R2_1'; then echo "$emitter: unexpected layout class" >&2; exit 1; fi
  # thirteen fields: no class
  ! ls "layouts/$emitter/classes" | grep -q 'TRec1_L[0-9]*_1[0-9]*\.class\|TRec1_L1[0-9]*_'
  mkdir "layouts/check-$emitter"
  javac -nowarn -d "layouts/check-$emitter" -cp "$corecp:layouts/$emitter/classes" "$root/backend/TRecCheck.java"
  "${cap[@]}" java -Xverify:all -Xmx1g -cp "$corecp:layouts/$emitter/classes:layouts/check-$emitter" TRecCheck
done
cmp layouts/java/classes/TRec1_R4_6.class layouts/direct/classes/TRec1_R4_6.class >/dev/null &&
  { echo "javac and the direct emitter wrote the same bytes: the check is not comparing two emitters" >&2; exit 1; }
"$root/backend/classdiff.py" layouts/direct/classes layouts/java/classes > layouts/classdiff.txt

# Separately compiled libraries with the same layout and a unit that only reads one (a plugin: in
# tests/dynlink-compiled): one class per name on the class path, and records
# cross between them through it. A library rebuilt alone writes the same bytes.
mkdir -p sep/shape sep/a sep/b sep/reader sep/main
cat > sep/shape.ml <<'ML'
type t = { mutable name : string; mutable size : int; mutable next : string }
ML
cat > sep/a/liba.ml <<'ML'
let make n = { Shape.name = "a"; size = n; next = "b" }
ML
cat > sep/b/libb.ml <<'ML'
let make n = { Shape.name = "b"; size = n * 2; next = "a" }
let grow (s : Shape.t) = s.size <- s.size + 1
ML
cat > sep/reader/reader.ml <<'ML'
let total (l : Shape.t list) = List.fold_left (fun acc (s : Shape.t) -> acc + s.size) 0 l
ML
cat > sep/main/app.ml <<'ML'
let () =
  let a = Liba.make 3 and b = Libb.make 4 in
  Libb.grow a;
  Printf.printf "%d %s %s %b\n" (Reader.total [ a; b ]) a.Shape.next b.Shape.name (a = Liba.make 4)
ML
(cd sep && ocamlfind ocamlopt -o native.exe -I a -I b -I reader shape.ml a/liba.ml b/libb.ml reader/reader.ml main/app.ml && ./native.exe > expected)
sep_compile() { # DIR FILE INCLUDES...: one unit into DIR
  local dir=$1 file=$2; shift 2
  "${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -prims "$root/backend/_build/prims.tsv" -d "$dir" "$@" -w -a "$file"
}
sep_compile sep/shape sep/shape.ml
sep_compile sep/a sep/a/liba.ml -I sep/shape
sep_compile sep/b sep/b/libb.ml -I sep/shape
sep_compile sep/reader sep/reader/reader.ml -I sep/shape
for lib in a b reader; do
  [[ $(ls sep/$lib/classes | grep -c '^TRec1_R3_2\.class$') == 1 ]] || { echo "$lib: no TRec1_R3_2" >&2; exit 1; }
done
cmp sep/a/classes/TRec1_R3_2.class sep/b/classes/TRec1_R3_2.class
cmp sep/a/classes/TRec1_R3_2.class sep/reader/classes/TRec1_R3_2.class
test ! -e sep/shape/classes/TRec1_R3_2.class   # declared, never made or read
cp sep/a/classes/TRec1_R3_2.class sep/before.class
sep_compile sep/a sep/a/liba.ml -I sep/shape
cmp sep/before.class sep/a/classes/TRec1_R3_2.class
"${cap[@]}" "$compiler" -nostdlib -nocwd -I "$std" -prims "$root/backend/_build/prims.tsv" -d sep/main \
  -I sep/shape -I sep/a -I sep/b -I sep/reader -w -a sep/main/app.ml \
  -main "$(sed 's/,Std_exit$//' "$std/stdlib.units"),Shape,Liba,Libb,Reader,App,Std_exit"
run_main sep/main/classes sep/shape/classes sep/a/classes sep/b/classes sep/reader/classes > sep/actual
diff -u sep/expected sep/actual
# the libraries in jars, in another order: the same class from either
for lib in a b reader shape; do (cd "sep/$lib/classes" && jar cf "../../$lib.jar" .); done
run_main sep/main/classes sep/reader.jar sep/b.jar sep/a.jar sep/shape.jar > sep/actual-jars
diff -u sep/expected sep/actual-jars
echo "Compiler integration regressions passed"
