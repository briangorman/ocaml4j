(* Binary trees (Computer Language Benchmarks Game): allocation and GC of short-lived trees. *)
type tree = Leaf | Node of tree * tree
let rec make d = if d = 0 then Node (Leaf, Leaf) else Node (make (d - 1), make (d - 1))
let rec check = function Leaf -> 0 | Node (l, r) -> 1 + check l + check r
let () =
  Bench.run (fun () ->
    let max_depth = 16 in
    let b = Buffer.create 256 in
    let long_lived = make max_depth in
    let d = ref 4 in
    while !d <= max_depth do
      let iters = 1 lsl (max_depth - !d + 4) in
      let c = ref 0 in
      for _ = 1 to iters do c := !c + check (make !d) done;
      Printf.bprintf b "%d trees of depth %d check %d\n" iters !d !c;
      d := !d + 2
    done;
    Printf.bprintf b "long lived tree of depth %d check %d\n" max_depth (check long_lived);
    Buffer.contents b)
