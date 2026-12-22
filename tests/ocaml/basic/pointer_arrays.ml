(* Arrays of variants made from a constant start as pointers when long enough; they must behave as
   ones that start as ints do. *)
type 'a tree = Leaf | Node of 'a tree * 'a * 'a tree
type 'a slots = 'a option array
type colour = Red | Green | Blue
module Table = struct
  type ('a, 'b) t = { mutable buckets : ('a, 'b) bucket array; mutable size : int }
  and ('a, 'b) bucket = Nil | Cons of { key : 'a; mutable data : 'b; next : ('a, 'b) bucket }
  let create n = { buckets = Array.make n Nil; size = 0 }
  let add t k v =
    let i = Hashtbl.hash k mod Array.length t.buckets in
    t.buckets.(i) <- Cons { key = k; data = v; next = t.buckets.(i) };
    t.size <- t.size + 1
  let total t =
    let rec go acc = function Nil -> acc | Cons { data; next; _ } -> go (acc + data) next in
    Array.fold_left go 0 t.buckets
end

let lists n = Array.make n []
let slots n : int slots = Array.make n None
let trees n = Array.make n Leaf
let show name a = Printf.printf "%s:%s\n" name (String.concat "" (Array.to_list (Array.map (fun l -> Printf.sprintf " %d" (List.length l)) a)))

let check n =
  let a = lists n in
  Printf.printf "%d length %d, all empty %b\n" n (Array.length a) (Array.for_all (fun l -> l = []) a);
  for i = 0 to (4 * n) - 1 do let j = i * i mod n in a.(j) <- i :: a.(j) done;
  show "filled" a;
  a.(0) <- [];
  let copy = Array.copy a in
  Array.blit a 0 copy (n / 2) (n - (n / 2));
  Array.fill copy 0 2 [ 7 ];
  show "copy" copy;
  let back : int list array = Marshal.from_string (Marshal.to_string a []) 0 in
  Printf.printf "marshal %b hash %b compare %d\n" (a = back) (Hashtbl.hash a = Hashtbl.hash back) (compare a back);
  (* untouched: equal, in hash and bytes, to an array built another way *)
  let e = lists n and f = Array.init n (fun _ -> []) in
  Printf.printf "same %b %b %b\n" (e = f) (Hashtbl.hash e = Hashtbl.hash f)
    (Marshal.to_string e [] = Marshal.to_string f []);
  let s = slots n in
  s.(n - 1) <- Some n;
  Printf.printf "slots %d\n" (Array.fold_left (fun acc -> function None -> acc + 1 | Some x -> acc + (1000 * x)) 0 s);
  let t = trees n in
  t.(1) <- Node (t.(0), 5, Leaf);
  Printf.printf "trees %d\n" (Array.fold_left (fun acc -> function Leaf -> acc | Node (_, x, _) -> acc + x) 0 t);
  let c = Array.make n Blue in
  c.(0) <- Red; c.(1) <- Green;
  Printf.printf "colours %d\n" (Array.fold_left (fun acc -> function Red -> acc | Green -> acc + 1 | Blue -> acc + 10) 0 c);
  let h = Table.create n in
  for i = 1 to 50 do Table.add h i (i * i) done;
  Printf.printf "table %d %d\n" h.size (Table.total h);
  (* read as ints through an unsound cast: each element is the constant 0 *)
  let ints : int array = Obj.magic (lists n) in
  ints.(1) <- 41;
  Printf.printf "ints %d %b\n" (Array.fold_left ( + ) 1 ints) (Obj.is_int (Obj.field (Obj.repr ints) 0))

let () =
  List.iter check [ 2; 15; 16; 17; 100 ];
  Printf.printf "empty %d\n" (Array.length (lists 0));
  List.iter (fun n -> try ignore (lists n) with Invalid_argument m -> print_endline m) [ -1; max_int; min_int ];
  (* a block as the initial value *)
  let a = Array.make 20 [ 1 ] in
  a.(3) <- []; show "blocks" a;
  (try ignore (lists 16).(16) with Invalid_argument m -> print_endline m)
