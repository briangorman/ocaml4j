(* Port of Are We Fast Yet's Storage (benchmarks/Java/src/Storage.java; based on the SOM class
   library, MIT License, see ../LICENSE). Java's tree of Object[] (leaves of nulls) is a tree
   of arrays here, the leaves arrays of [Leaf]. *)

type tree = Leaf | Node of tree array

let make () =
  let count = ref 0 in
  let rec build_tree_depth depth random =
    incr count;
    if depth = 1 then Node (Array.make ((Som.Random.next random mod 10) + 1) Leaf)
    else Node (Array.init 4 (fun _ -> build_tree_depth (depth - 1) random))
  in
  let benchmark () =
    let random = Som.Random.create () in
    count := 0;
    ignore (Sys.opaque_identity (build_tree_depth 7 random));
    !count
  in
  Benchmark.make ~benchmark ~verify_result:(fun result -> result = 5461)
