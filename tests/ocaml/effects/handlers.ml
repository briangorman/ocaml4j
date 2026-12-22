open Effect

type _ Effect.t += Ask : int Effect.t
exception Stopped

let rec ask depth =
  if depth = 0 then perform Ask else 1 + ask (depth - 1)

let inner () =
  Deep.match_with ask 3 {
    retc = (fun n -> n * 2);
    exnc = (function Stopped -> 25 | e -> raise e);
    effc = (fun _ -> None);
  }

let run stop =
  Deep.try_with inner () {
    effc = fun (type a) (eff : a Effect.t) ->
      match eff with
      | Ask -> Some (fun (k : (a, int) Deep.continuation) ->
          let result = if stop then Deep.discontinue k Stopped else Deep.continue k 7 in
          (match Deep.continue k 0 with
           | exception Continuation_already_resumed -> ()
           | _ -> failwith "continuation resumed twice");
          result)
      | _ -> None;
  }

let () =
  Printf.printf "%d %d\n" (run false) (run true);
  match inner () with
  | exception Unhandled Ask -> print_endline "unhandled"
  | _ -> failwith "effect unexpectedly handled"
