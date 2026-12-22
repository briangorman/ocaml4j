(* Type-directed field access (ocamljc's record_sites): where the typed tree says a field belongs to
   a record ocamljc makes a typed record (TRec) or a LongRef, the access tests for that class first and falls
   back to the general helpers. Every record here also reaches those sites as something else: a
   block from Marshal, one built with Obj, a constant, a copy, one made where a field type was
   abstract or polymorphic, and one whose fields were written through Obj. *)

type ball = { mutable x : int; mutable y : int; mutable xv : int; mutable yv : int }
type cell = { mutable seed : int }
type disk = No_disk | Disk of { size : int; mutable next : disk }
type mixed = { mutable count : int; mutable flag : bool; mutable name : string; mutable c : char }
type 'a poly = { mutable v : 'a; mutable n : int; mutable m : int }

let step b =
  b.x <- b.x + b.xv;
  b.y <- b.y + b.yv;
  if b.x > 500 then (b.x <- 500; b.xv <- - (abs b.xv));
  if b.x < 0 then (b.x <- 0; b.xv <- abs b.xv);
  if b.y > 500 then (b.y <- 500; b.yv <- - (abs b.yv));
  if b.y < 0 then (b.y <- 0; b.yv <- abs b.yv)

let show what b = Printf.printf "%s: {x=%d; y=%d; xv=%d; yv=%d}\n" what b.x b.y b.xv b.yv
let run what b = for _ = 1 to 40 do step b done; show what b

let next r = r.seed <- ((r.seed * 1309) + 13849) land 65535; r.seed

let rec length = function No_disk -> 0 | Disk d -> 1 + length d.next
let rec sizes = function No_disk -> [] | Disk d -> d.size :: sizes d.next
let push d pile = match d with Disk r -> r.next <- pile; d | No_disk -> pile

let bump m = m.count <- m.count + 1; m.flag <- not m.flag; m.c <- Char.chr (Char.code m.c + 1)
let show_mixed what m = Printf.printf "%s: %d %b %s %c\n" what m.count m.flag m.name m.c

(* a polymorphic record: its field v made where it is an 'a, read where it is an int *)
let mk v = { v; n = 1; m = 2 }
let set_poly p v = p.v <- v
let int_v (p : int poly) = p.v + p.n + p.m
let set_int_v (p : int poly) k = p.v <- k

(* an abstract type: records made outside M see a pointer field, M's code an int *)
module M : sig
  type t
  type r = { mutable a : t; mutable b : int; mutable k : int }
  val make : int -> t
  val get : r -> int
  val bump : r -> unit
end = struct
  type t = int
  type r = { mutable a : t; mutable b : int; mutable k : int }
  let make x = x
  let get r = r.a + r.b + r.k
  let bump r = r.a <- r.a + 1000; r.b <- r.b + 1; r.k <- r.k * 2
end

let marshal v = Marshal.from_string (Marshal.to_string v []) 0

let () =
  (* balls: made here (a TRec), unmarshalled, built through Obj, a constant, copies *)
  let b = { x = 10; y = 20; xv = 333; yv = -217 } in
  run "made" b;
  let u : ball = marshal b in
  run "unmarshalled" u;
  let o = Obj.new_block 0 4 in
  List.iteri (fun i v -> Obj.set_field o i (Obj.repr v)) [ 1; 2; 30; -40 ];
  run "Obj.new_block" (Obj.obj o : ball);
  let k : ball = Obj.magic (Sys.opaque_identity (5, 6, 7, 8)) in
  Printf.printf "constant: %d %d %d %d\n" k.x k.y k.xv k.yv;
  let t : ball = Obj.obj (Obj.repr (Sys.opaque_identity (100, 200, 3, 4))) in
  run "tuple" t;
  let d = (Obj.obj (Obj.dup (Obj.repr b)) : ball) in
  run "Obj.dup" d;
  let w = { b with x = 7 } in
  run "with" w;
  (* fields written through Obj, then typed reads and writes *)
  Obj.set_field (Obj.repr b) 2 (Obj.repr 77);
  Obj.set_field (Obj.repr b) 3 (Obj.repr (-55));
  run "after Obj.set_field" b;
  Printf.printf "Obj.field %d %d\n" (Obj.obj (Obj.field (Obj.repr b) 2) : int) (Obj.obj (Obj.field (Obj.repr b) 3) : int);
  Printf.printf "equal %b %b, compare %d\n" (u = marshal u) (b = d) (compare b d);
  b.x <- max_int; b.y <- min_int;
  Printf.printf "extremes %d %d %b\n" b.x b.y (b.x + 1 = b.y)

let () =
  (* one mutable int: a LongRef made here; a Block1 from Marshal, Obj, an Obj-typed value *)
  let r = { seed = 74755 } in
  let a = next r in
  let b = next r in
  Printf.printf "made: %d %d %d\n" a b r.seed;
  let u : cell = marshal r in
  Printf.printf "unmarshalled: %d %d\n" (next u) (next u);
  let o = Obj.new_block 0 1 in
  Obj.set_field o 0 (Obj.repr 42);
  let c : cell = Obj.obj o in
  Printf.printf "Obj.new_block: %d %d\n" (next c) c.seed;
  let x = { seed = Obj.magic (Sys.opaque_identity (Obj.repr 9)) } in
  Printf.printf "Obj value: %d %d\n" (next x) x.seed;
  let d : cell = Obj.obj (Obj.dup (Obj.repr r)) in
  d.seed <- 1;
  Printf.printf "Obj.dup: %d %d\n" r.seed (next d);
  Obj.set_field (Obj.repr r) 0 (Obj.repr 5);
  Printf.printf "after Obj.set_field: %d %d\n" r.seed (next r);
  let k : cell = Obj.magic (Sys.opaque_identity (Some 12)) in
  Printf.printf "constant: %d\n" k.seed;
  Printf.printf "ref: %d\n" (Obj.magic (ref 3) : cell).seed

let () =
  (* an inline record with a pointer field holding a constant constructor (an int) *)
  let pile = List.fold_left (fun p s -> push (Disk { size = s; next = No_disk }) p) No_disk [ 5; 4; 3; 2; 1 ] in
  Printf.printf "made: %d [%s]\n" (length pile) (String.concat ";" (List.map string_of_int (sizes pile)));
  let u : disk = marshal pile in
  let u = push (Disk { size = 0; next = No_disk }) u in
  Printf.printf "unmarshalled: %d [%s]\n" (length u) (String.concat ";" (List.map string_of_int (sizes u)));
  (match pile with
   | Disk r ->
       (* the pointer field written through Obj with an int: in the long slot *)
       Obj.set_field (Obj.repr pile) 1 (Obj.repr 0);
       Printf.printf "cut: %d %d\n" (length pile) r.size;
       r.next <- Disk { size = 9; next = No_disk };
       Printf.printf "relinked: %d [%s]\n" (length pile) (String.concat ";" (List.map string_of_int (sizes pile)))
   | No_disk -> ());
  let o = Obj.new_block 0 2 in
  Obj.set_field o 0 (Obj.repr 8);
  Obj.set_field o 1 (Obj.repr pile);
  let built : disk = Obj.obj o in
  Printf.printf "Obj.new_block: %d [%s]\n" (length built) (String.concat ";" (List.map string_of_int (sizes built)))

let () =
  let m = { count = 1; flag = false; name = "m"; c = 'a' } in
  bump m; show_mixed "made" m;
  let u : mixed = marshal m in
  bump u; show_mixed "unmarshalled" u;
  m.name <- m.name ^ "!"; bump m; show_mixed "renamed" m;
  let o = Obj.new_block 0 4 in
  Obj.set_field o 0 (Obj.repr 10);
  Obj.set_field o 1 (Obj.repr true);
  Obj.set_field o 2 (Obj.repr "obj");
  Obj.set_field o 3 (Obj.repr 'q');
  let b : mixed = Obj.obj o in
  bump b; show_mixed "Obj.new_block" b

let () =
  let p = mk 40 in
  Printf.printf "poly made: %d\n" (int_v p);
  set_poly p 50;
  Printf.printf "poly set: %d\n" (int_v p);
  set_int_v p 60;
  Printf.printf "poly int set: %d %d\n" (int_v p) (let q = (Obj.magic p : string poly) in q.n);
  let s = mk "s" in
  s.n <- s.n + 1;
  Printf.printf "poly string: %s %d %d\n" s.v s.n s.m;
  let u : int poly = marshal p in
  set_int_v u 1;
  Printf.printf "poly unmarshalled: %d\n" (int_v u);
  let r = { M.a = M.make 5; b = 6; k = 7 } in
  M.bump r;
  Printf.printf "abstract: %d\n" (M.get r);
  let u : M.r = marshal r in
  M.bump u;
  Printf.printf "abstract unmarshalled: %d\n" (M.get u);
  r.a <- M.make 1;
  Printf.printf "abstract set outside: %d\n" (M.get r)
