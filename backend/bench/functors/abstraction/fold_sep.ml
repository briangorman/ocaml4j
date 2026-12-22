(* Folds over ints, floats and strings: polymorphic folds of another unit, known callbacks. The same work in every variant. *)

let ints = Array.init 1_000_000 (fun i -> (i * 7919) land 0xFFFF)
let floats = Array.init 1_000_000 (fun i -> float_of_int (i land 1023) *. 0.5)
let words = List.init 200_000 (fun i -> String.make (1 + i land 7) 'x')
let () =
  Bench.run (fun () ->
    let squares = ref 0 and total = ref 0. and letters = ref 0 in
    for _ = 1 to 10 do
      squares := Poly.fold_array (fun acc x -> (acc + x * x) land 0xFFFFFFF) 0 ints;
      total := Poly.fold_array (fun acc x -> acc +. x) 0. floats;
      letters := Poly.fold_list (fun acc w -> acc + String.length w) 0 words
    done;
    Printf.sprintf "%d %.1f %d\n" !squares !total !letters)
