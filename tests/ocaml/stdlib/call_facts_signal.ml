(* ocamlc-flags: -I +unix unix.cma *)
(* An exception from a signal handler arrives in a function that cannot raise by itself
   (ocamljc's call facts: its call sites skip the returned-exception check): it is thrown from the
   poll point, so it still reaches the caller's handler. *)
let[@inline never] spin n =
  let s = ref 0 in
  for i = 1 to n do s := !s + (i land 7) done;
  !s

let[@inline never] work () =
  Unix.kill (Unix.getpid ()) Sys.sigusr1;
  let t0 = Unix.gettimeofday () and t = ref 0 in
  while Unix.gettimeofday () -. t0 < 20. do t := !t + spin 1000 done;
  !t

let[@inline never] outer () = 1 + work ()

let () =
  Sys.set_signal Sys.sigusr1 (Sys.Signal_handle (fun _ -> raise Exit));
  match outer () with
  | _ -> print_endline "no signal within 20 s"
  | exception Exit -> print_endline "Exit from the handler"
