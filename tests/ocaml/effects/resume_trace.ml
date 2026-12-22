(* ocamlc-flags: -g *)
open Effect
open Effect.Deep
type _ Effect.t += Pause : unit Effect.t
let inner () =
  perform Pause;
  let t = Printexc.get_callstack 20 in
  print_string (Printexc.raw_backtrace_to_string t);
  failwith "fiber failure"
let outer () =
  inner ();
  print_endline "after inner"
let () =
  Printexc.record_backtrace true;
  try
    let () = match_with outer () {
      retc = Fun.id;
      exnc = (fun e -> raise e);
      effc = (fun (type a) (e : a t) ->
        match e with
        | Pause -> Some (fun (k : (a, unit) continuation) ->
          continue k ();
          print_endline "after continue")
        | _ -> None)
    } in
    print_endline "after match"
  with Failure _ -> print_string (Printexc.get_backtrace ())
