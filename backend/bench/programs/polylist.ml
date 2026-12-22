(* Polymorphic code over ints (M15): List.map, List.filter and List.fold_left from the standard
   library, which box their elements' results on the JVM. *)
let () =
  Bench.run (fun () ->
    let l = List.init 1000 (fun i -> i) in
    let total = ref 0 in
    for _ = 1 to 3000 do
      let m = List.map (fun x -> x * 3 + 1) l in
      let f = List.filter (fun x -> x land 1 = 0) m in
      total := !total + List.fold_left ( + ) 0 f
    done;
    string_of_int !total ^ "\n")
