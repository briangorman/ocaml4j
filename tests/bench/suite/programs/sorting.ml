(* Sorting: List.sort, List.stable_sort and Array.sort over ints and strings (polymorphic and
   specialised comparison, closures, allocation). *)
let () =
  Bench.run (fun () ->
    Random.init 7;
    let n = 200_000 in
    let ints = List.init n (fun _ -> Random.int 1_000_000) in
    let strs = List.map (fun i -> string_of_int (i * 7919)) ints in
    let a = Array.of_list ints in
    Array.sort compare a;
    let l1 = List.sort Int.compare ints in
    let l2 = List.stable_sort (fun x y -> compare (x mod 1000) (y mod 1000)) ints in
    let l3 = List.sort String.compare strs in
    Printf.sprintf "%d %d %d %s %s\n" a.(n / 2) (List.nth l1 (n / 3)) (List.nth l2 (n / 4))
      (List.nth l3 (n / 5)) (List.hd (List.rev l3)))
