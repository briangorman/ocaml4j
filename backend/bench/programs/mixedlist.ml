(* Int lists made by inlined code and read by the standard library's polymorphic functions, which
   need boxed elements: what specialised cells can cost. *)
let () =
  Bench.run (fun () ->
    let l = List.init 1000 (fun i -> i * 1000) in
    let total = ref 0 in
    for k = 1 to 300 do
      let m = List.map (fun x -> (x * 7919 + k) land 0xfffff) l in
      let s = List.sort compare m in
      let r = List.rev_append s (List.rev m) in
      total := !total + List.length r + (if List.mem k r then 1 else 0)
               + List.nth r 1500 + Hashtbl.hash r + compare s m
    done;
    string_of_int !total ^ "\n")
