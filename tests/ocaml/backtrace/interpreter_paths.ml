(* ocamlc-flags: -g *)
(* Paths of the uncompiled loop (FunctionRootNode.interpret): exceptions returned by value
   between its frames, caught by functions with loops (the frame-based loop) and without;
   instructions it leaves to the frame-based loop (effects) inside a handler; self tail calls
   with and without extra arguments; backtraces through all of these. *)
open Effect
open Effect.Deep

exception Found of int
type _ Effect.t += Ask : int Effect.t

let rec find_deep n x = if n = 0 then raise (Found x) else 1 + find_deep (n - 1) x

(* No loop: the exception comes back by value through the frames of find_deep. *)
let catch_here n = try find_deep n 7 with Found v -> v * 10

(* A loop: the handler is in the frame-based loop. *)
let catch_in_loop n =
  let total = ref 0 in
  for i = 1 to 3 do
    total := !total + (try find_deep n i with Found v -> v)
  done;
  !total

let reraise_through n = try find_deep n 1 with Found v -> raise (Found (v + 100))

let not_found_chain () =
  let l = [ (1, "a"); (2, "b") ] in
  let look k = try List.assoc k l with Not_found -> "none" in
  String.concat "," (List.map look [ 1; 3; 2 ])

(* An effect performed inside a handler of a function without loops, then a raise after the
   continuation resumes: the handler must run exactly once. *)
let effect_in_handler () =
  let body () =
    try
      let v = perform Ask in
      if v > 0 then failwith "after resume" else v
    with Failure m -> String.length m
  in
  match_with body ()
    { retc = (fun v -> v);
      exnc = raise;
      effc = (fun (type a) (e : a t) ->
        match e with
        | Ask -> Some (fun (k : (a, _) continuation) -> continue k 5)
        | _ -> None) }

(* The raise escapes the frame-based loop (which ran the rest of the call after PERFORM): its
   frame must be in the backtrace once. *)
let effect_then_raise () =
  match_with (fun () -> let v = perform Ask in if v > 0 then failwith "boom" else v) ()
    { retc = (fun v -> v);
      exnc = raise;
      effc = (fun (type a) (e : a t) ->
        match e with
        | Ask -> Some (fun (k : (a, _) continuation) -> continue k 1)
        | _ -> None) }

let divide a b = try a / b with Division_by_zero -> -1

(* Self tail calls: same arity (moved in place), and with an extra argument applied to the
   function's result. *)
let rec count i acc = if i = 0 then acc else count (i - 1) (acc + i)
let rec adder n acc = if n = 0 then (fun x -> x + acc) else adder (n - 1) (acc + n)

type shape = Circle of int | Square of int | Dot | Line
let area = function Circle r -> 3 * r * r | Square s -> s * s | Dot -> 0 | Line -> 1

let rec even n = n = 0 || odd (n - 1)
and odd n = n <> 0 && even (n - 1)

let trace f =
  try ignore (f ()) with e ->
    Printf.printf "%s\n%s" (Printexc.to_string e) (Printexc.get_backtrace ())

let () =
  Printexc.record_backtrace true;
  Printf.printf "catch_here %d\n" (catch_here 5);
  Printf.printf "catch_in_loop %d\n" (catch_in_loop 4);
  Printf.printf "not_found %s\n" (not_found_chain ());
  Printf.printf "effect_in_handler %d\n" (effect_in_handler ());
  Printf.printf "divide %d %d\n" (divide 7 2) (divide 7 0);
  Printf.printf "count %d adder %d\n" (count 100000 0) (adder 4 0 100);
  Printf.printf "areas %d\n" (List.fold_left (fun a s -> a + area s) 0 [ Circle 2; Square 3; Dot; Line ]);
  Printf.printf "even %b %b\n" (even 1000) (odd 7);
  trace (fun () -> reraise_through 3);
  trace (fun () -> find_deep 2 0);
  trace (fun () -> divide 1 0 + (1 / 0));
  trace effect_then_raise
