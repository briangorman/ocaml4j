(* ocamlc-flags: -I +unix unix.cma *)
(* OCaml handlers for SIGTERM and SIGHUP run instead of the default action (on the JVM: instead of
   the JVM's shutdown), and removing a handler restores the default. *)
let got = ref []

let wait_for n =
  let t0 = Unix.gettimeofday () in
  while List.length !got < n && Unix.gettimeofday () -. t0 < 10. do Unix.sleepf 0.01 done

let () =
  let h name = Sys.Signal_handle (fun _ -> got := name :: !got) in
  Sys.set_signal Sys.sigterm (h "TERM");
  let previous = Sys.signal Sys.sighup (h "HUP") in
  print_endline (if previous = Sys.Signal_default then "sighup was default" else "sighup was not default");
  Unix.kill (Unix.getpid ()) Sys.sigterm;
  wait_for 1;
  Unix.kill (Unix.getpid ()) Sys.sighup;
  wait_for 2;
  Unix.kill (Unix.getpid ()) Sys.sigterm;
  wait_for 3;
  print_endline (String.concat " " (List.rev !got));
  (match Sys.signal Sys.sigterm Sys.Signal_default with
   | Sys.Signal_handle _ -> print_endline "sigterm had a handler"
   | _ -> print_endline "sigterm had no handler");
  Sys.set_signal Sys.sighup Sys.Signal_ignore;
  Unix.kill (Unix.getpid ()) Sys.sighup;
  Unix.sleepf 0.2;
  print_endline "ignored sighup";
  print_endline "done"
