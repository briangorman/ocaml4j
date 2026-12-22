(* Functor copies whose key type is proven an int store it in long fields (ocamljc's record_sites and
   Functor_inline.facts). Every instance below must behave as natively, whatever its layout: Int,
   a reversed and a counting comparator, a string, an abstract key, a local functor applied twice,
   a functor applied inside another one to two argument types, persistence of old versions, and
   generic access through compare, hash, Marshal and Obj. *)

module IM = Map.Make (Int)
module IS = Set.Make (Int)
module SM = Map.Make (String)

module Desc = Map.Make (struct
  type t = int
  let compare a b = compare b a
end)

let comparisons = ref 0

module Counted = Set.Make (struct
  type t = int
  let compare (a : int) b = incr comparisons; compare a b
end)

(* the type is abstract here: no fact, a generic copy *)
module Hidden : sig include Map.OrderedType val of_int : int -> t end = struct include Int let of_int x = x end
module HM = Map.Make (Hidden)

(* a local functor of its own record, applied to an int and a string: one source, two copies *)
module type ORD = sig type t val compare : t -> t -> int end

module Tree (O : ORD) = struct
  type t = Leaf | Node of { l : t; v : O.t; r : t; size : int }
  let size = function Leaf -> 0 | Node { size; _ } -> size
  let node l v r = Node { l; v; r; size = size l + size r + 1 }
  let rec add x = function
    | Leaf -> node Leaf x Leaf
    | Node { l; v; r; _ } as t ->
        let c = O.compare x v in
        if c = 0 then t else if c < 0 then node (add x l) v r else node l v (add x r)
  let rec mem x = function
    | Leaf -> false
    | Node { l; v; r; _ } -> let c = O.compare x v in c = 0 || mem x (if c < 0 then l else r)
  let rec elements acc = function Leaf -> acc | Node { l; v; r; _ } -> elements (v :: elements acc r) l
end

module TI = Tree (Int)
module TS = Tree (String)

(* a functor applying Map.Make to its own parameter, applied to two argument types *)
module Index (K : Map.OrderedType) = struct
  module M = Map.Make (K)
  let of_list l = List.fold_left (fun m (k, v) -> M.add k v m) M.empty l
  let keys m = List.map fst (M.bindings m)
end

module II = Index (Int)
module SI = Index (String)

let ints = [ 5; 3; max_int; 8; min_int; 3; 0; -1; 1 lsl 40; 8; 42; -(1 lsl 40) ]

let () =
  (* persistence: old roots keep their bindings after replacement, removal and rebalancing *)
  let m0 = List.fold_left (fun m k -> IM.add k (string_of_int k) m) IM.empty ints in
  let m1 = IM.add 3 "three" m0 in
  let m2 = IM.remove max_int (IM.remove 0 m1) in
  let m3 = List.fold_left (fun m k -> IM.add k "x" m) m2 (List.init 100 (fun i -> i * 7)) in
  let show m = String.concat " " (List.map (fun (k, v) -> Printf.sprintf "%d=%s" k v) (IM.bindings m)) in
  print_endline (show m0);
  print_endline (show m1);
  print_endline (show m2);
  Printf.printf "%d %d %s\n" (IM.cardinal m3) (IM.cardinal m0) (Option.value ~default:"-" (IM.find_opt min_int m3));
  Printf.printf "%b %b\n" (IM.mem max_int m1) (IM.mem max_int m2);
  (* another payload type with the same keys *)
  let f = List.fold_left (fun m k -> IM.add k (float_of_int k /. 2.) m) IM.empty [ 1; 2; 3 ] in
  Printf.printf "%g\n" (IM.fold (fun _ v acc -> v +. acc) f 0.);
  (* folds and order *)
  Printf.printf "%s\n" (String.concat "," (List.map string_of_int (IM.fold (fun k _ acc -> k :: acc) m0 [])));
  let d = List.fold_left (fun m k -> Desc.add k () m) Desc.empty ints in
  Printf.printf "%s\n" (String.concat "," (List.map (fun (k, ()) -> string_of_int k) (Desc.bindings d)));
  (* sets *)
  let a = IS.of_list ints and b = IS.of_list (List.init 20 (fun i -> i - 5)) in
  Printf.printf "%d %d %d %b\n" (IS.cardinal (IS.union a b)) (IS.cardinal (IS.inter a b)) (IS.cardinal (IS.diff a b))
    (IS.subset (IS.inter a b) a);
  let c = Counted.of_list ints in
  Printf.printf "%d %b comparisons %b\n" (Counted.cardinal c) (Counted.mem 42 c) (!comparisons > 0);
  let s = List.fold_left (fun m k -> SM.add (string_of_int k) k m) SM.empty ints in
  Printf.printf "%s\n" (String.concat "," (List.map fst (SM.bindings s)));
  let h = List.fold_left (fun m k -> HM.add (Hidden.of_int k) () m) HM.empty [ 2; 1; 3 ] in
  Printf.printf "%d\n" (HM.cardinal h);
  (* the local functor's two copies *)
  let ti = List.fold_left (fun t k -> TI.add k t) TI.Leaf ints in
  let ts = List.fold_left (fun t k -> TS.add (string_of_int k) t) TS.Leaf ints in
  Printf.printf "%d %d %b %b %s\n" (TI.size ti) (TS.size ts) (TI.mem min_int ti) (TS.mem "42" ts)
    (String.concat "," (List.map string_of_int (TI.elements [] ti)));
  (* the functor applied inside another *)
  let ii = II.of_list (List.map (fun k -> (k, ())) ints) in
  let si = SI.of_list (List.map (fun k -> (string_of_int k, ())) ints) in
  Printf.printf "%s | %s\n" (String.concat "," (List.map string_of_int (II.keys ii))) (String.concat "," (SI.keys si));
  (* generic access: structural equality, compare, hash, Marshal with sharing, Obj *)
  let m4 = IM.add 3 "three" m0 in
  Printf.printf "%b %b %d %b\n" (m1 = m4) (m1 == m4) (compare m1 m2) (Hashtbl.hash m1 = Hashtbl.hash m4);
  let pair = (m1, m1) in
  let (r1, r2) : string IM.t * string IM.t = Marshal.from_string (Marshal.to_string pair []) 0 in
  Printf.printf "%b %b %s\n" (r1 == r2) (IM.equal String.equal r1 m1) (IM.find 3 r1);
  let t = Obj.repr (TI.add 7 (TI.add 9 TI.Leaf)) in
  Printf.printf "%d %d %d\n" (Obj.size t) (Obj.obj (Obj.field t 1) : int) (Obj.obj (Obj.field t 3) : int);
  let copy = Obj.dup t in
  Printf.printf "%b %b\n" ((Obj.obj copy : TI.t) = (Obj.obj t : TI.t)) (TI.mem 7 (Obj.obj copy))
