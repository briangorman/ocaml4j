(* ocamlc-flags: -g *)
(* Backtraces through lifted local functions and through closures ocamljc does not build
   (lift_local_functions, unbox_closures): the same frames as ocamlopt's. *)

let fail n = if n > 2 then failwith ("fail " ^ string_of_int n) else n

(* the enclosing function is small once its local function is lifted *)
let rec search limit c =
  let rec try_row r = if r >= limit then 0 else fail r + try_row (r + 1) + search 0 c in
  try_row c

let wrapper x = 1 + search 5 x

(* a local loop in tail position, raising from a non-tail call *)
let loop l k =
  let rec go acc = function [] -> acc | x :: t -> go (acc + fail (x + k)) t in
  go 0 l

(* a closure given to an inlined iterator *)
let each a k = Array.iter (fun x -> ignore (fail (x * k))) a

let run name f =
  match f () with
  | n -> Printf.printf "%s: %d\n" name n
  | exception e ->
      Printf.printf "%s: %s\n" name (Printexc.to_string e);
      Printexc.print_backtrace stdout

let () =
  Printexc.record_backtrace true;
  run "search" (fun () -> wrapper 0);
  run "loop" (fun () -> loop [ 1; 2; 3 ] 0);
  run "each" (fun () -> each [| 1; 2; 3 |] 1; 0)
