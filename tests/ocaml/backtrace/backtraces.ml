(* ocamlc-flags: -g *)
(* Exception backtraces (compiled with -g, run with backtraces recorded). *)
exception Boom of int

let rec deep n = if n = 0 then raise (Boom 42) else 1 + deep (n - 1)

let reraise () = try ignore (deep 3) with Boom _ as e -> raise e

let from_primitive () = ignore (List.nth [1; 2] 10)

let show f =
  try f () with e ->
    Printf.printf "caught %s\n" (Printexc.to_string e);
    print_string (Printexc.get_backtrace ())

let () =
  Printexc.record_backtrace true;
  show (fun () -> ignore (deep 3));
  show reraise;
  show from_primitive;
  show (fun () -> ignore (1 / (List.length [])));
  show (fun () -> ignore ([| 1 |].(3)));
  (* the uncaught exception path prints the backtrace too *)
  ignore (deep 2)
