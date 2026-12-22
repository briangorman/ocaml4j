(* ocamlc-flags: -g *)
type ('a, 'b) stack
external alloc_stack : ('a -> 'b) -> (exn -> 'b) -> ('c Effect.t -> Obj.t -> Obj.t -> 'b) -> ('a, 'b) stack = "caml_alloc_stack"
external runstack : ('a, 'b) stack -> ('a -> 'b) -> 'a -> 'b = "%runstack"
let inner () = failwith "fiber failure"
let () =
  Printexc.record_backtrace true;
  let s = alloc_stack Fun.id raise_notrace (fun _ _ _ -> assert false) in
  try
    let () = runstack s inner () in
    print_endline "after match"
  with Failure _ -> print_string (Printexc.get_backtrace ())
