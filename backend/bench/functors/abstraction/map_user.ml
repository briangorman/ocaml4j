(* The user-defined map functor of another unit, applied to Int. *)
module IM = Avl.Make (Int)

(* As ../../programs/mapfunctor.ml *)
let () =
  Bench.run (fun () ->
    let n = 200_000 in
    let key i = (i * 1_103_515_245 + 12345) land 0xFFFFFF in
    let m = ref IM.empty in
    for i = 0 to n - 1 do m := IM.add (key i) i !m done;
    let s = ref 0 in
    for i = 0 to n - 1 do match IM.find_opt (key i) !m with Some v -> s := !s + v | None -> () done;
    Printf.sprintf "%d %d %d\n" (IM.cardinal !m) !s (IM.fold (fun k _ acc -> (acc + k) land 0xFFFFFFF) !m 0))
