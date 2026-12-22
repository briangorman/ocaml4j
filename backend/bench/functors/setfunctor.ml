(* Same key stream and traversal as mapfunctor, without a payload. *)
module IS = Set.Make (Int)
let () =
  Bench.run (fun () ->
    let n = 200_000 in
    let key i = (i * 1_103_515_245 + 12345) land 0xFFFFFF in
    let m = ref IS.empty in
    for i = 0 to n - 1 do m := IS.add (key i) !m done;
    let s = ref 0 in
    for i = 0 to n - 1 do if IS.mem (key i) !m then incr s done;
    Printf.sprintf "%d %d %d\n" (IS.cardinal !m) !s (IS.fold (fun k acc -> (acc + k) land 0xFFFFFFF) !m 0))
