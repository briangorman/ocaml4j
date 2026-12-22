(* ocamlc-flags: -g *)
(* Functor applications that ocamljc expands (backend/functor_inline.ml), and ones it must not. *)
module type ID = sig type t val equal : t -> t -> bool val hash : t -> int val name : string end

module Table (K : ID) = struct
  exception Missing of K.t
  type 'a cell = Nil | Cell of { hash : int; key : K.t; mutable value : 'a; next : 'a cell }
  type 'a t = { mutable cells : 'a cell array; mutable size : int }
  let made = ref 0
  let create () = incr made; { cells = Array.make 4 Nil; size = 0 }
  let slot t h = h land (Array.length t.cells - 1)
  let rec update k h v = function
    | Nil -> ()
    | Cell c -> if c.hash = h && K.equal c.key k then c.value <- v else update k h v c.next
  let rec look k h = function
    | Nil -> raise (Missing k)
    | Cell c -> if c.hash = h && K.equal c.key k then c.value else look k h c.next
  let find t k = let h = K.hash k in look k h t.cells.(slot t h)
  let set t k v =
    let h = K.hash k in
    let i = slot t h in
    match ignore (look k h t.cells.(i)) with
    | () -> update k h v t.cells.(i)
    | exception Missing _ -> t.cells.(i) <- Cell { hash = h; key = k; value = v; next = t.cells.(i) }; t.size <- t.size + 1
  let clear t = t.cells <- Array.make (Array.length t.cells) Nil; t.size <- 0
  let describe n = match n with 0 -> K.name ^ " none" | 1 | 2 -> K.name ^ " few" | n when n < 0 -> "neg" | _ -> K.name ^ " many"
end

module Int_id = struct type t = int let equal (a : int) b = a = b let hash x = x land 0xff let name = "int" end
module A = Table (Int_id)
module B = Table (Int_id)

module Physical (K : sig type t val hash : t -> int end) = Table (struct include K let equal = ( == ) let name = "phys" end)
module P = Physical (struct type t = string ref let hash r = String.length !r end)

(* seen through a signature: fields selected and reordered *)
module type SMALL = functor (K : ID) -> sig type 'a t val describe : int -> string val create : unit -> 'a t val made : int ref end
module Small : SMALL = Table
module C = Small (Int_id)

(* arguments with effects, evaluated once, before the body *)
module D = Table (struct include Int_id let name = print_endline "argument"; "effect" end)

(* a body with effects stays a call *)
module Loud (K : ID) = struct let () = print_endline ("body " ^ K.name) let twice x = (K.hash x, K.hash x) end
module L = Loud (Int_id)

module Raises (K : ID) = struct let first = List.hd (if K.name = "int" then [] else [ 1 ]) end

(* two parameters, partial application, and a functor taking one *)
module Pair (X : ID) (Y : ID) = struct
  type t = X.t * Y.t
  let equal (a, b) (c, d) = X.equal a c && Y.equal b d
  let hash (a, b) = (31 * X.hash a) + Y.hash b
  let name = X.name ^ "*" ^ Y.name
end
module Int_with = Pair (Int_id)
module II = Pair (Int_id) (Int_id)
module II2 = Int_with (Int_id)
module T2 = Table (Pair (Int_id) (II))
module Apply (F : functor (K : ID) -> sig val describe : int -> string end) = struct module R = F (Int_id) let d = R.describe 5 end
module AT = Apply (Table)

(* not closed: the functor uses its enclosing function's variable *)
let local n =
  let module F (K : ID) = struct let f x = K.hash x + n end in
  let module M = F (Int_id) in
  M.f 7

module rec Tree : sig
  type t = Leaf of int | Node of Forest.t
  val compare : t -> t -> int
end = struct
  type t = Leaf of int | Node of Forest.t
  let compare a b =
    match a, b with
    | Leaf a, Leaf b -> compare a b
    | Leaf _, _ -> -1
    | _, Leaf _ -> 1
    | Node a, Node b -> Forest.compare a b
end
and Forest : Set.S with type elt = Tree.t = Set.Make (Tree)

module Gen () = struct type t = T let r = ref 0 let next () = incr r; !r exception E end
module G1 = Gen ()
module G2 = Gen ()

module IM = Map.Make (Int)
module SS = Set.Make (String)
module H = Hashtbl.Make (Int_id)
module Never = Map.Make [@inlined never] (String)

let () =
  let a = A.create () and b = B.create () in
  for i = 0 to 20 do A.set a i (i * i) done;
  A.set a 3 (-1);
  B.set b 1 "one";
  Printf.printf "%d %d %d %s %d %d\n" a.A.size (A.find a 3) (A.find a 20) (B.find b 1) !A.made !B.made;
  (try ignore (A.find a 99) with B.Missing _ -> print_endline "wrong" | A.Missing k -> Printf.printf "missing %d\n" k);
  A.clear a;
  Printf.printf "%d %s %s %s\n" a.A.size (A.describe 0) (A.describe 2) (A.describe 9);
  let p = P.create () in
  let k1 = ref "k" and k2 = ref "k" in
  P.set p k1 1; P.set p k2 2;
  Printf.printf "%d %d %d\n" (P.find p k1) (P.find p k2) p.P.size;
  ignore (C.create () : int C.t);
  Printf.printf "%d %s %s\n" !C.made (C.describe 1) (D.describe 1);
  Printf.printf "%d\n" (fst (L.twice 300));
  (try let module R = Raises (Int_id) in print_int R.first with Failure s -> print_endline s);
  Printf.printf "%b %s %s %d\n" (II.equal (1, 2) (1, 2)) II.name II2.name (II2.hash (1, 2));
  let t = T2.create () in
  T2.set t (1, (2, 3)) 'x';
  Printf.printf "%c %s %s %d\n" (T2.find t (1, (2, 3))) (T2.describe 1) AT.d (local 5);
  let f = Forest.of_list [ Tree.Leaf 2; Tree.Leaf 1; Tree.Leaf 2; Tree.Node (Forest.singleton (Tree.Leaf 0)) ] in
  Printf.printf "%d %b\n" (Forest.cardinal f) (Forest.equal f (Forest.add (Tree.Leaf 1) f));
  ignore (G1.next ());
  Printf.printf "%d %d %b\n" (G1.next ()) (G2.next ()) (try raise G1.E with G2.E -> false | G1.E -> true);
  let m = List.fold_left (fun m i -> IM.add (i * 7 mod 50) i m) IM.empty (List.init 50 Fun.id) in
  Printf.printf "%d %d %s\n" (IM.cardinal m) (IM.fold (fun k v acc -> acc + (k * v)) m 0)
    (String.concat "," (IM.filter (fun k _ -> k < 4) m |> IM.bindings |> List.map (fun (k, v) -> Printf.sprintf "%d:%d" k v)));
  print_endline (String.concat " " (SS.elements (SS.union (SS.of_list [ "c"; "a" ]) (SS.of_list [ "b"; "a" ]))));
  let h = H.create 1 in
  for i = 0 to 300 do H.replace h (i land 127) i done;
  Printf.printf "%d %d %b\n" (H.length h) (H.find h 5) (H.mem h 200);
  Printf.printf "%d\n" (Never.cardinal (Never.singleton "x" 1));
  Printexc.record_backtrace true;
  match IM.find 1000 m with
  | _ -> ()
  | exception Not_found -> print_string (Printexc.get_backtrace ())
