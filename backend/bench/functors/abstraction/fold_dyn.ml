(* Folds over ints, floats and strings: polymorphic folds in this unit, callbacks hidden from the compiler. The same work in every variant. *)
let fold_array f acc a =
  let r = ref acc in
  for i = 0 to Array.length a - 1 do r := f !r a.(i) done;
  !r

let rec fold_list f acc = function [] -> acc | x :: l -> fold_list f (f acc x) l

let ints = Array.init 1_000_000 (fun i -> (i * 7919) land 0xFFFF)
let floats = Array.init 1_000_000 (fun i -> float_of_int (i land 1023) *. 0.5)
let words = List.init 200_000 (fun i -> String.make (1 + i land 7) 'x')
let () =
  Bench.run (fun () ->
    let squares = ref 0 and total = ref 0. and letters = ref 0 in
    for _ = 1 to 10 do
      squares := fold_array (Sys.opaque_identity (fun acc x -> (acc + x * x) land 0xFFFFFFF)) 0 ints;
      total := fold_array (Sys.opaque_identity (fun acc x -> acc +. x)) 0. floats;
      letters := fold_list (Sys.opaque_identity (fun acc w -> acc + String.length w)) 0 words
    done;
    Printf.sprintf "%d %.1f %d\n" !squares !total !letters)
