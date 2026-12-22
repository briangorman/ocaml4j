(* Typed records' layouts (ocamljc's TRec.R<n>_<mask>): a long field for each field the type
   declares int (char, bool, unit, a constant-only variant), an Object for the rest. Records of
   several int/pointer mixes go through the uniform view (compare, hash, Marshal, Obj.field,
   Obj.set_field, Obj.dup, Obj.size, arrays through Obj.magic) and through typed code, mixed with
   ordinary blocks of the same type (unmarshalled, built with Obj). *)

type color = Red | Green | Blue

type r2a = { mutable a2 : int; mutable b2 : string }
type r2b = { mutable a2' : string list; mutable b2' : char }
type r3 = { mutable a3 : int; b3 : float; mutable c3 : bool }
type r4 = { mutable s4 : int array; mutable f4 : int; mutable l4 : int; cap4 : int }
type r5 = { a5 : int; mutable b5 : bool; mutable c5 : char; mutable d5 : string list; e5 : unit }
type r6 = { mutable a6 : int; mutable b6 : int option; c6 : color; mutable d6 : int; mutable e6 : string; f6 : int }
type r7 = { a7 : string; b7 : string; c7 : string; mutable d7 : int; e7 : string; mutable f7 : float; g7 : string }
type r8 = {
  mutable a8 : int; mutable b8 : int; mutable c8 : int; mutable d8 : int;
  mutable e8 : int; mutable f8 : int; mutable g8 : int; mutable h8 : int;
}
type r8m = {
  mutable p0 : int; mutable p1 : string; mutable p2 : color; mutable p3 : int option;
  mutable p4 : int; mutable p5 : float; mutable p6 : char; mutable p7 : int list;
}
type 'a poly = { mutable v : 'a; mutable n : int; mutable w : 'a list }
type node = { mutable parent : node; mutable bb : int option; mutable loop : string option; mutable dfs : int }
type inl = A of { mutable i : int; mutable j : int; s : string } | B of { mutable k : string; mutable m : int } | C

let marshal v = Marshal.from_string (Marshal.to_string v []) 0
let fields x = let o = Obj.repr x in List.init (Obj.size o) (fun i -> Obj.field o i)

(* the uniform view of a record: its tag, size, fields as ints or strings where they are *)
let rec show_value (o : Obj.t) =
  if Obj.is_int o then string_of_int (Obj.obj o)
  else if Obj.tag o = Obj.string_tag then Printf.sprintf "%S" (Obj.obj o)
  else if Obj.tag o = Obj.double_tag then Printf.sprintf "%g" (Obj.obj o)
  else if Obj.tag o = Obj.double_array_tag then "<floats>"
  else Printf.sprintf "<%d:%s>" (Obj.tag o) (String.concat "," (List.init (Obj.size o) (fun i -> show_value (Obj.field o i))))

let uniform what x = Printf.printf "%s: %s\n" what (show_value (Obj.repr x))

(* the same checks for every record: compare, hash, Marshal, Obj.dup *)
let check what (x : 'a) (other : 'a) =
  let u : 'a = marshal x in
  let d : 'a = Obj.obj (Obj.dup (Obj.repr x)) in
  Printf.printf "%s: eq=%b %b %b cmp=%d %d %d hash=%b %b size=%d tag=%d\n" what (x = u) (x = d) (x = other)
    (compare x u) (compare x other) (compare other x)
    (Hashtbl.hash x = Hashtbl.hash u) (Hashtbl.hash x = Hashtbl.hash d)
    (Obj.size (Obj.repr x)) (Obj.tag (Obj.repr x));
  uniform (what ^ " fields") x

let () =
  let x = { a2 = 1; b2 = "one" } in
  x.a2 <- x.a2 + 41; x.b2 <- x.b2 ^ "!";
  check "r2a" x { a2 = 42; b2 = "two" };
  let y = { a2' = [ "p"; "q" ]; b2' = 'z' } in
  y.b2' <- Char.chr (Char.code y.b2' - 1);
  check "r2b" y { y with b2' = 'a' };
  let z = { a3 = -7; b3 = 2.5; c3 = false } in
  z.c3 <- not z.c3; z.a3 <- z.a3 * 3;
  check "r3" z { a3 = 0; b3 = 2.5; c3 = true };
  Printf.printf "r3 typed: %d %g %b\n" z.a3 z.b3 z.c3

let () =
  let v = { s4 = [| 1; 2; 3 |]; f4 = 0; l4 = 3; cap4 = 16 } in
  v.s4 <- Array.append v.s4 [| 4 |]; v.l4 <- v.l4 + 1; v.f4 <- v.f4 + 1;
  check "r4" v { v with f4 = 2 };
  (* fields through Obj: ints into int fields, a pointer into a pointer field *)
  Obj.set_field (Obj.repr v) 1 (Obj.repr 0);
  Obj.set_field (Obj.repr v) 0 (Obj.repr [| 9; 8 |]);
  Obj.set_field (Obj.repr v) 2 (Obj.repr 2);
  Printf.printf "r4 after Obj.set_field: %d %d %d [%s]\n" v.f4 v.l4 v.cap4
    (String.concat ";" (Array.to_list (Array.map string_of_int (Array.sub v.s4 v.f4 (v.l4 - v.f4)))));
  Printf.printf "r4 Obj.field: %d %d %d\n" (Obj.obj (Obj.field (Obj.repr v) 1)) (Obj.obj (Obj.field (Obj.repr v) 2))
    (Obj.obj (Obj.field (Obj.repr v) 3));
  (* the record as an array: Obj.magic, as native code allows for a block of the same size *)
  let a : Obj.t array = Obj.magic v in
  Printf.printf "r4 as array: length %d, %d %d %d\n" (Array.length a) (Obj.obj a.(1)) (Obj.obj a.(2)) (Obj.obj a.(3));
  a.(2) <- Obj.repr 1;
  Printf.printf "r4 after array write: %d\n" v.l4;
  let ints : int array = Obj.magic { a8 = 1; b8 = 2; c8 = 3; d8 = 4; e8 = 5; f8 = 6; g8 = 7; h8 = 8 } in
  Printf.printf "r8 as int array: %d %d %d\n" (Array.fold_left ( + ) 0 ints) ints.(7) (Array.length ints)

let () =
  let x = { a5 = max_int; b5 = true; c5 = 'c'; d5 = [ "d" ]; e5 = () } in
  x.b5 <- false; x.c5 <- 'C'; x.d5 <- "e" :: x.d5;
  check "r5" x { x with a5 = min_int };
  Printf.printf "r5 typed: %d %b %c %d\n" x.a5 x.b5 x.c5 (List.length x.d5);
  let y = { a6 = 1; b6 = Some 2; c6 = Blue; d6 = 3; e6 = "e"; f6 = 4 } in
  y.b6 <- None; y.a6 <- y.a6 + y.d6 + y.f6;
  check "r6" y { y with c6 = Red };
  Printf.printf "r6 match: %s\n" (match y with { c6 = Blue; a6; _ } -> string_of_int a6 | { c6 = Red | Green; _ } -> "?");
  let z = { a7 = "a"; b7 = "b"; c7 = "c"; d7 = 4; e7 = "e"; f7 = 6.5; g7 = "g" } in
  z.d7 <- z.d7 * 10; z.f7 <- z.f7 +. 1.;
  check "r7" z { z with d7 = 0 };
  let w = { a8 = 1; b8 = 2; c8 = 3; d8 = 4; e8 = 5; f8 = 6; g8 = 7; h8 = 8 } in
  w.h8 <- w.a8 + w.b8 + w.c8 + w.d8 + w.e8 + w.f8 + w.g8 + w.h8;
  check "r8" w { w with a8 = 0 };
  let m = { p0 = 0; p1 = "p1"; p2 = Green; p3 = Some 3; p4 = 4; p5 = 5.5; p6 = '6'; p7 = [ 7 ] } in
  m.p0 <- -1; m.p2 <- Blue; m.p3 <- None; m.p4 <- m.p4 lsl 40; m.p6 <- 'x'; m.p7 <- 8 :: m.p7;
  check "r8m" m { m with p5 = 0. };
  let { p0; p4; p6; p2; _ } = m in
  Printf.printf "r8m destructured: %d %d %c %b\n" p0 p4 p6 (p2 = Blue)

let () =
  (* polymorphic fields hold ints and pointers in their Object field *)
  let p = { v = 1; n = 2; w = [ 3 ] } in
  p.v <- p.v + p.n; p.w <- p.v :: p.w;
  check "poly int" p { p with n = 0 };
  let q = { v = "s"; n = 2; w = [] } in
  q.n <- q.n * 21; q.v <- q.v ^ "t";
  check "poly string" q { q with v = "" };
  let set_v r x = r.v <- x in
  set_v p 100; set_v q "u";
  Printf.printf "poly: %d %s %d\n" p.v q.v (p.n + q.n);
  let f = { v = 1.5; n = 1; w = [ 2.5 ] } in
  f.v <- f.v *. 2.;
  check "poly float" f { f with n = 3 }

let () =
  (* let rec: the record made through a dummy *)
  let rec root = { parent = root; bb = Some 1; loop = None; dfs = 0 } in
  let child = { parent = root; bb = None; loop = Some "l"; dfs = 1 } in
  child.dfs <- child.dfs + 1; root.dfs <- 5;
  Printf.printf "node: %b %b %d %d\n" (root.parent == root) (child.parent == root) root.dfs child.parent.dfs;
  let u : node = marshal child in
  Printf.printf "node unmarshalled: %d %d %b\n" u.dfs u.parent.dfs (u.parent.parent == u.parent)

let () =
  (* inline records: the constructor's tag *)
  let l = [ A { i = 1; j = 2; s = "a" }; B { k = "b"; m = 3 }; C ] in
  List.iter (function A r -> r.i <- r.i + r.j | B r -> r.m <- r.m * 2; r.k <- r.k ^ r.k | C -> ()) l;
  List.iter (fun x -> uniform "inl" x) l;
  let u : inl list = marshal l in
  Printf.printf "inl: eq=%b cmp=%d hash=%b\n" (l = u) (compare l u) (Hashtbl.hash l = Hashtbl.hash u);
  List.iter (function A r -> Printf.printf "A %d %d %s\n" r.i r.j r.s | B r -> Printf.printf "B %s %d\n" r.k r.m | C -> print_endline "C") u

module Make (X : sig type t val zero : t val show : t -> string end) = struct
  type r = { mutable x : X.t; mutable count : int; mutable total : int }

  let make () = { x = X.zero; count = 0; total = 0 }
  let add r v k = r.x <- v; r.count <- r.count + 1; r.total <- r.total + k
  let show r = Printf.sprintf "%s %d %d" (X.show r.x) r.count r.total
end

module I = Make (struct type t = int let zero = 0 let show = string_of_int end)
module S = Make (struct type t = string let zero = "" let show s = s end)

let () =
  (* records in functors: X.t abstract inside, an int or a string outside *)
  let i = I.make () and s = S.make () in
  I.add i 5 10; S.add s "five" 10; I.add i 6 1;
  i.x <- i.x + 1; s.x <- s.x ^ "!";
  i.I.count <- i.I.count + 100;
  Printf.printf "functor: %s | %s\n" (I.show i) (S.show s);
  check "functor int" i { i with I.total = 0 };
  check "functor string" s { s with S.total = 0 };
  let j = { I.x = 7; count = 1; total = 2 } in
  I.add j 8 8;
  Printf.printf "functor made outside: %s %d\n" (I.show j) (j.I.x + j.I.total)

let () =
  (* hash tables keyed by records: the typed record and its unmarshalled copy hash alike *)
  let h = Hashtbl.create 8 in
  let keys = List.init 5 (fun i -> { a2 = i; b2 = string_of_int i }) in
  List.iter (fun k -> Hashtbl.replace h k k.a2) keys;
  List.iter (fun k -> let u : r2a = marshal k in Printf.printf "%d " (Hashtbl.find h u)) keys;
  print_newline ();
  (* records of records, sorted with compare *)
  let l = List.init 6 (fun i -> { a6 = (i * 7) mod 5; b6 = (if i mod 2 = 0 then None else Some i); c6 = Red; d6 = i; e6 = "x"; f6 = -i }) in
  let l = List.sort compare (l @ List.map marshal l) in
  List.iter (fun r -> Printf.printf "(%d %d) " r.a6 r.d6) l;
  print_newline ();
  (* fields written through Obj with ints, then read by typed code and compared *)
  let r = { p0 = 0; p1 = ""; p2 = Red; p3 = None; p4 = 0; p5 = 0.; p6 = 'a'; p7 = [] } in
  List.iteri (fun i v -> Obj.set_field (Obj.repr r) i v)
    [ Obj.repr 10; Obj.repr "one"; Obj.repr 2; Obj.repr (Some 3); Obj.repr 4; Obj.repr 5.0; Obj.repr 54; Obj.repr [ 7 ] ];
  Printf.printf "set_field: %d %s %b %d %d %g %c %d\n" r.p0 r.p1 (r.p2 = Blue) (Option.get r.p3) r.p4 r.p5 r.p6
    (List.hd r.p7);
  List.iter (fun f -> print_string (show_value f ^ " ")) (fields r);
  print_newline ()
