(* ocamlc-flags: -g *)
(* A backtrace through a stdlib iterator, which ocamljc inlines where it is called, and through
   the closure it calls. *)
exception Boom of int

let check x = if x = 3 then raise (Boom x)

let () =
  Printexc.record_backtrace true;
  let seen = ref 0 in
  try Array.iter (fun x -> incr seen; check x) [| 1; 2; 3; 4 |]
  with Boom n ->
    Printf.printf "Boom %d after %d\n" n !seen;
    print_string (Printexc.get_backtrace ())
