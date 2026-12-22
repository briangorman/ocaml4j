(* Options in the fields of mutable records with an int field: the compiled backend may keep the x
   of [Some x] in the field without its block. Nothing here may be able to tell. *)
type node = {
  mutable id : int;
  mutable next : node option;
  mutable name : string option;
  mutable num : int option;
  mutable nested : int option option;
  mutable arr : int array option;
  mutable fl : float option;
}

let mk id = { id; next = None; name = None; num = None; nested = None; arr = None; fl = None }
let show_int = function None -> "None" | Some n -> "Some " ^ string_of_int n
let show_nested = function None -> "None" | Some x -> "Some (" ^ show_int x ^ ")"
let keep = Sys.opaque_identity

let () =
  let a = mk 1 and b = mk 2 in
  a.next <- Some b;
  (match a.next with Some n -> Printf.printf "next %d %b\n" n.id (n == b) | None -> print_endline "none");
  (* physical identity of the option itself *)
  let o1 = keep a.next in
  let o2 = keep a.next in
  Printf.printf "same %b %b\n" (o1 == o2) (a.next == a.next);
  let s = Some b in
  a.next <- s;
  Printf.printf "stored %b\n" (a.next == s);
  List.iter
    (fun n -> a.nested <- n; print_endline (show_nested (keep a.nested));
      (match a.nested with None -> print_endline "N" | Some None -> print_endline "SN"
       | Some (Some k) -> Printf.printf "SS %d\n" k))
    [ None; Some None; Some (Some 3) ];
  a.nested <- Some (keep None);
  print_endline (show_nested a.nested);
  a.nested <- Some (keep (Some 4));
  print_endline (show_nested a.nested);
  a.nested <- Some (Some (keep 5));
  (match a.nested with Some (Some k) -> Printf.printf "%d\n" k | _ -> print_endline "wrong");
  a.num <- Some (keep 0);
  Printf.printf "%b %s\n" (a.num = None) (show_int a.num);
  a.num <- Some (keep 42);
  (match a.num with Some n -> Printf.printf "%d\n" n | None -> print_endline "wrong");
  a.arr <- Some (Array.make 3 (keep 7));
  (match a.arr with Some r -> r.(1) <- 9; Printf.printf "%d %d\n" r.(1) (Array.length r) | None -> ());
  (match keep a.arr with Some r -> Printf.printf "%d\n" (Array.fold_left ( + ) 0 r) | None -> ());
  a.fl <- Some (keep 1.5);
  (match a.fl with Some f -> Printf.printf "%g\n" (f +. 1.) | None -> ());
  a.name <- Some (keep "x")

(* Structural operations, copies and the uniform view *)
let () =
  let mk s = { (mk 3) with name = Some s; num = Some (String.length s) } in
  let a = mk (keep "abc") and b = mk (keep "abc") in
  Printf.printf "%b %d %b\n" (a = b) (compare a b) (Hashtbl.hash a = Hashtbl.hash b);
  b.name <- Some (keep "abd");
  Printf.printf "%b %d %d\n" (a = b) (compare a b) (compare b a);
  let c = { a with id = 9 } in
  Printf.printf "copy %b %s\n" (c.name == a.name) (match c.name with Some s -> s | None -> "-");
  let d : node = Marshal.from_string (Marshal.to_string b []) 0 in
  Printf.printf "marshal %b\n" (d = b);
  let r = Obj.repr b in
  Printf.printf "obj %d %b %d %s\n" (Obj.size r) (Obj.is_block (Obj.field r 2)) (Obj.tag (Obj.field r 2))
    (Obj.obj (Obj.field (Obj.field r 2) 0));
  Obj.set_field r 2 (Obj.repr None);
  Printf.printf "cleared %b\n" (b.name = None);
  Obj.set_field r 2 (Obj.repr (Some "z"));
  Printf.printf "set %s\n" (match b.name with Some s -> s | None -> "-");
  let e : node = Obj.obj (Obj.dup r) in
  Printf.printf "dup %b %b\n" (e = b) (e.name == b.name)

(* Where the field's type is not known to be an option *)
module type CELL = sig
  type 'a t
  type 'a slot
  val make : 'a slot -> 'a t
  val get : 'a t -> 'a slot
  val set : 'a t -> 'a slot -> unit
  val some : 'a -> 'a slot
  val view : 'a slot -> 'a option
end

type 'a poly = { mutable count : int; mutable v : 'a; mutable w : 'a option }

module Cell : CELL = struct
  type 'a slot = 'a option
  type 'a t = 'a slot poly
  let make v = { count = 0; v; w = Some v }
  let get t = t.count <- t.count + 1; match t.w with Some x when t.count > 1 -> x | _ -> t.v
  let set t v = t.v <- v; t.w <- Some v
  let some x = Some x
  let view x = x
end

let () =
  let c = Cell.make (Cell.some (keep "p")) in
  let show c = print_endline (match Cell.view (Cell.get c) with Some s -> s | None -> "-") in
  show c; show c;
  Cell.set c (Cell.some "q");
  show c;
  let p = { count = 1; v = Some (keep "v"); w = Some (Some (keep "w")) } in
  let get p = p.v and getw p = p.w in
  Printf.printf "%b %b %b\n" (get p = Some "v") (getw p = Some (Some "w")) (get p == get p);
  p.v <- None; p.w <- Some None;
  Printf.printf "%b %b\n" (get p = None) (getw p = Some None)

(* A record defined by let rec, and an exception or a lazy value as the payload *)
type 'a knot = { mutable n : int; mutable self : 'a knot option; mutable payload : 'a option }
let () =
  let rec k = { n = 1; self = Some k; payload = Some (lazy (print_endline "forced"; 3)) } in
  (match k.self with Some j -> Printf.printf "knot %b\n" (j == k) | None -> print_endline "wrong");
  (match k.payload with Some (lazy n) -> Printf.printf "%d\n" n | None -> ());
  let x = { n = 0; self = None; payload = Some (Failure "boom") } in
  (match x.payload with Some e -> print_endline (Printexc.to_string e) | None -> ());
  let f = { n = 0; self = None; payload = Some (fun x -> x + k.n) } in
  match f.payload with Some g -> Printf.printf "%d\n" (g 4) | None -> ()

(* Ten to twelve fields, ints among them, every one read and written *)
type wide = {
  mutable a : int; mutable b : string; mutable c : int; mutable d : wide option; mutable e : float;
  mutable f : int array; mutable g : int; mutable h : bool; mutable i : string option; mutable j : int;
  mutable k : unit -> int; l : char;
}
let wide n = { a = n; b = string_of_int n; c = n + 1; d = None; e = float n; f = [| n |]; g = -n; h = n > 1;
               i = Some (string_of_int (n * 2)); j = max_int; k = (fun () -> n); l = 'l' }
let sum w =
  w.a + String.length w.b + w.c + (match w.d with None -> 0 | Some d -> d.a) + int_of_float w.e + w.f.(0) + w.g
  + Bool.to_int w.h + (match w.i with Some s -> int_of_string s | None -> 0) + (w.j land 7) + w.k () + Char.code w.l
let () =
  let w = wide 5 in
  Printf.printf "%d\n" (sum w);
  w.d <- Some (wide 7); w.j <- 3; w.g <- 100; w.h <- false; w.i <- None; w.f <- [| 1; 2 |]; w.k <- (fun () -> w.a);
  w.a <- 50; w.c <- min_int; w.c <- 2; w.e <- 2.5; w.b <- "bbb";
  Printf.printf "%d\n" (sum w);
  let x = { w with a = 1; k = Fun.const 1 } in
  Printf.printf "%d %d %b\n" (sum x) x.a (x.d == w.d);
  let y : wide = Marshal.from_string (Marshal.to_string { x with d = None } [ Marshal.Closures ]) 0 in
  Printf.printf "%d %c\n" (sum y) y.l;
  let r = Obj.repr w in
  Printf.printf "%d %d %d\n" (Obj.size r) (Obj.obj (Obj.field r 9)) (Obj.obj (Obj.field r 6));
  Obj.set_field r 9 (Obj.repr 8);
  Printf.printf "%d\n" w.j;
  let z0 = { (wide 3) with i = Some "4" } in
  let rec z = { a = 2; b = "zz"; c = 1; d = Some z0; e = 1.; f = [| 4 |]; g = 6; h = true; i = Some "9"; j = 1; k = (fun () -> z.a); l = 'm' } in
  Printf.printf "%d\n" (sum z)

(* Many domains reading one option get one value *)
let () =
  for _ = 1 to 200 do
    let n = mk 0 in
    n.next <- Some (mk 1);
    let d = Domain.spawn (fun () -> keep n.next) in
    let o = keep n.next in
    if Domain.join d != o then print_endline "two options"
  done
