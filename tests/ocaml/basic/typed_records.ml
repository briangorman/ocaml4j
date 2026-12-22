(* Mutable records with int fields (ocamljc's TRec classes, their ints in long fields) seen
   through every view: typed reads and writes, generic code, Obj, compare, hash, Marshal, copies,
   abstract types, inline records and let rec. *)

type ball = { mutable x : int; mutable y : int; mutable xv : int; mutable yv : int }
type mixed = { name : string; mutable count : int; mutable flag : bool; mutable c : char; mutable next : mixed option }
type disk = No_disk | Disk of { size : int; mutable next : disk }
type 'a poly = { mutable v : 'a; mutable n : int }

(* a type abstract outside M: records made outside see a pointer, M's code an int *)
module M : sig
  type t
  type r = { mutable a : t; mutable b : int }
  val make : int -> t
  val get : r -> int
  val bump : r -> unit
end = struct
  type t = int
  type r = { mutable a : t; mutable b : int }
  let make x = x
  let get r = r.a + r.b
  let bump r = r.a <- r.a + 1000; r.b <- r.b + 1
end

let step b =
  b.x <- b.x + b.xv;
  b.y <- b.y + b.yv;
  if b.x > 500 then (b.x <- 500; b.xv <- - (abs b.xv));
  if b.x < 0 then (b.x <- 0; b.xv <- abs b.xv);
  if b.y > 500 then (b.y <- 500; b.yv <- - (abs b.yv));
  if b.y < 0 then (b.y <- 0; b.yv <- abs b.yv)

let show b = Printf.printf "{x=%d; y=%d; xv=%d; yv=%d}\n" b.x b.y b.xv b.yv

(* generic accessors *)
let first_field (r : 'a) : Obj.t = Obj.field (Obj.repr r) 0
let swap_pair (r : 'a poly) v = let old = r.v in r.v <- v; old
let sum_fields o = let s = ref 0 in for i = 0 to Obj.size o - 1 do s := !s + (Obj.obj (Obj.field o i) : int) done; !s

let () =
  let b = { x = 10; y = 20; xv = 333; yv = -217 } in
  for _ = 1 to 50 do step b done;
  show b;
  (* Obj views *)
  let o = Obj.repr b in
  Printf.printf "size %d tag %d sum %d\n" (Obj.size o) (Obj.tag o) (sum_fields o);
  Obj.set_field o 2 (Obj.repr 7);
  Printf.printf "xv after Obj.set_field: %d\n" b.xv;
  let d = (Obj.obj (Obj.dup o) : ball) in
  d.x <- 1;
  show b; show d;
  Printf.printf "first field %d\n" (Obj.obj (first_field b) : int);
  (* polymorphic compare and hash, against a generic block with the same fields *)
  let b2 = { x = b.x; y = b.y; xv = b.xv; yv = b.yv } in
  let generic : ball = Obj.obj (Obj.repr (b.x, b.y, b.xv, b.yv)) in
  Printf.printf "equal %b %b compare %d %d\n" (b = b2) (b = generic) (compare b d) (compare d b);
  Printf.printf "hash %b %b\n" (Hashtbl.hash b = Hashtbl.hash b2) (Hashtbl.hash b = Hashtbl.hash generic);
  (* typed accessors on a generic block *)
  step generic; show generic;
  (* Marshal round trip *)
  let s = Marshal.to_string (b, [ b; b ]) [] in
  let (b3, l) : ball * ball list = Marshal.from_string s 0 in
  step b3; show b3;
  Printf.printf "sharing kept %b, equal %b\n" (List.hd l == b3) (List.hd l = b3);
  (* functional update and copies *)
  let b4 = { b with x = 12345678901 } in
  b4.y <- b4.y * 1000000;
  show b4; show b;
  (* large values and negative values survive *)
  b.x <- max_int; b.y <- min_int;
  Printf.printf "%d %d %b\n" b.x b.y (b.x + 1 = min_int)

let () =
  let rec m = { name = "a"; count = 1; flag = true; c = 'z'; next = Some n }
  and n = { name = "b"; count = 2; flag = false; c = 'y'; next = None } in
  ignore n;
  m.count <- m.count + 41;
  m.flag <- not m.flag;
  m.c <- Char.chr (Char.code m.c - 1);
  (match m.next with Some k -> k.count <- k.count * 10; k.next <- Some m | None -> ());
  let show m = Printf.printf "%s %d %b %c\n" m.name m.count m.flag m.c in
  show m;
  (match m.next with Some k -> show k | None -> ());
  Printf.printf "%b\n" (match m.next with Some { next = Some m'; _ } -> m' == m | _ -> false);
  (* let rec through a closure: the record is a dummy filled later *)
  let rec r = { name = "rec"; count = 5; flag = true; c = 'r'; next = Some r } in
  r.count <- r.count + 1;
  show r;
  Printf.printf "%b\n" (match r.next with Some r' -> r' == r | None -> false)

let () =
  let rec push d stack = match d with No_disk -> stack | Disk dd -> dd.next <- stack; d in
  let s = List.fold_left (fun st n -> push (Disk { size = n; next = No_disk }) st) No_disk [ 1; 2; 3; 4 ] in
  let rec sizes = function No_disk -> [] | Disk { size; next } -> size :: sizes next in
  print_endline (String.concat "," (List.map string_of_int (sizes s)))

let () =
  (* a polymorphic field made as an int, read and written through generic code *)
  let p = { v = 123456789; n = 3 } in
  let old = swap_pair p 987654321 in
  p.n <- p.n + old;
  Printf.printf "%d %d\n" p.v p.n;
  let q = { v = "str"; n = 4 } in
  ignore (swap_pair q "other");
  Printf.printf "%s %d\n" q.v q.n;
  (* the abstract type *)
  let r = { M.a = M.make 5; b = 6 } in
  M.bump r;
  Printf.printf "%d\n" (M.get r);
  r.M.a <- M.make 1;
  r.M.b <- 2;
  Printf.printf "%d\n" (M.get r);
  (* Hashtbl with typed records as values, Buffer (a typed record in the stdlib) *)
  let h = Hashtbl.create 8 in
  for i = 0 to 20 do Hashtbl.replace h i { x = i; y = i * i; xv = 0; yv = 0 } done;
  let tot = Hashtbl.fold (fun _ b acc -> acc + b.y) h 0 in
  Printf.printf "total %d\n" tot;
  let buf = Buffer.create 4 in
  for i = 0 to 100 do Buffer.add_string buf (string_of_int i) done;
  Printf.printf "%d %s\n" (Buffer.length buf) (Buffer.sub buf 0 10)
