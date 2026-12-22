(* ocamlc-flags: -g *)
(* Which source location a backtrace frame gets, as ocamlrun chooses it. *)

(* A call that never returns, inside [if ... then]: its "after" event and the next expression's
   event share the return address; ocamlrun sorts them by location and takes the last. *)
let setter = ref 0
let check_value x =
  if x < 0 then failwith "bad value";
  setter := x

(* A call with more than three arguments pushes its return address before its arguments are
   evaluated, so a raise inside an argument lists that call too. *)
let f4 a b c d = a + b + c + d
let g2 a b = a * b
let boom n = if n > 0 then failwith "boom" else n
let nested () = f4 1 (g2 2 (f4 3 4 (boom 5) 6)) 7 8 + 1
let after_try () = f4 1 (try boom 1 with Failure _ -> 2) 3 (f4 0 0 0 (boom 2))
let through_trap () = f4 1 2 3 (try boom 1 with Not_found -> 0) + 1

let run name f =
  Printf.printf "-- %s\n" name;
  try ignore (f ()) with _ -> print_string (Printexc.get_backtrace ())

let () =
  Printexc.record_backtrace true;
  run "check_value" (fun () -> check_value (-1));
  run "nested" nested;
  run "after_try" after_try;
  run "through_trap" through_trap
