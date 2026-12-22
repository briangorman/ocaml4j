(* ocamlc-flags: -g *)
(* OCaml testsuite tests/backtrace/backtrace_domain_join.ml: a re-raise in Domain.spawn's body after a nested try, then Printexc.raise_with_backtrace in Domain.join. *)
let () = Printexc.record_backtrace true
let rec bar n =
  if n = 0 then failwith "bar raised"
  else foo (n-1) + 1

and foo n =
  if n = 0 then failwith "foo raised"
  else bar (n-1) + 1

let f () = foo 10

let _ =
  match Domain.spawn f |> Domain.join with
  | v -> ()
  | exception e ->
      let bt = Printexc.get_raw_backtrace () in
      Printexc.print_raw_backtrace stdout bt
