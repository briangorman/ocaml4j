(* Hashtbl with int keys (M15): the standard library's polymorphic hashing and equality. *)
let () =
  Bench.run (fun () ->
    let h = Hashtbl.create 16 in
    let n = 200_000 in
    for i = 0 to n - 1 do Hashtbl.replace h (i * 7919) i done;
    let s = ref 0 in
    for r = 1 to 5 do
      for i = 0 to n - 1 do s := !s + Hashtbl.find h (i * 7919) * r done
    done;
    for i = 0 to n / 2 do Hashtbl.remove h (i * 7919) done;
    Printf.sprintf "%d %d\n" !s (Hashtbl.length h))
