(* Deep non-tail recursion. *)
let rec map f = function [] -> [] | x :: xs -> let y = f x in y :: map f xs
let rec sum = function [] -> 0 | x :: xs -> x + sum xs
let rec depth n = if n = 0 then 0 else 1 + depth (n - 1)

let () =
  (* List.map is tail-recursive-modulo-cons in 5.2; this map is not *)
  let l = List.init 100_000 (fun i -> i) in
  Printf.printf "map/sum 100k: %d\n" (sum (map (fun x -> x + 1) l));
  Printf.printf "depth 100k: %d\n" (depth 100_000);
  Printf.printf "depth 1M: %d\n" (depth 1_000_000);
  (* Stack_overflow is a catchable exception *)
  let rec forever n = 1 + forever (n + 1) in
  (match forever 0 with
   | _ -> print_endline "impossible"
   | exception Stack_overflow -> print_endline "caught Stack_overflow");
  print_endline "still running"
