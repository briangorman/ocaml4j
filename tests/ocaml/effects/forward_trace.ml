(* ocamlc-flags: -g *)
open Effect
open Effect.Deep
type _ Effect.t += Pause : unit Effect.t
let inner () =
  perform Pause;
  ()
let outer () =
  match_with inner () {
    retc = Fun.id;
    exnc = raise;
    effc = (fun _ -> None)
  };
  ()
let () =
  match_with outer () {
    retc = Fun.id;
    exnc = raise;
    effc = (fun (type a) (e : a t) ->
      match e with
      | Pause -> Some (fun (k : (a, unit) continuation) ->
        let t = get_callstack k 20 in
        Printf.printf "frames=%d\n%s" (Printexc.raw_backtrace_length t) (Printexc.raw_backtrace_to_string t);
        continue k ())
      | _ -> None)
  }
