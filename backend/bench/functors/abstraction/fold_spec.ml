(* Folds over ints, floats and strings: hand-specialized loops. The same work in every variant. *)
let sum_squares a =
  let r = ref 0 in
  for i = 0 to Array.length a - 1 do let x = a.(i) in r := (!r + x * x) land 0xFFFFFFF done;
  !r

let sum_floats a =
  let r = ref 0. in
  for i = 0 to Array.length a - 1 do r := !r +. a.(i) done;
  !r

let rec count_letters acc = function [] -> acc | w :: l -> count_letters (acc + String.length w) l

let ints = Array.init 1_000_000 (fun i -> (i * 7919) land 0xFFFF)
let floats = Array.init 1_000_000 (fun i -> float_of_int (i land 1023) *. 0.5)
let words = List.init 200_000 (fun i -> String.make (1 + i land 7) 'x')
let () =
  Bench.run (fun () ->
    let squares = ref 0 and total = ref 0. and letters = ref 0 in
    for _ = 1 to 10 do
      squares := sum_squares ints;
      total := sum_floats floats;
      letters := count_letters 0 words
    done;
    Printf.sprintf "%d %.1f %d\n" !squares !total !letters)
