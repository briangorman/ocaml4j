(* From the OCaml 5.2.1 distribution, testsuite/tests/misc/fib.ml (LGPL-2.1 with the
   OCaml linking exception); its driver is replaced by Bench.run. *)

let rec fib n =
  if n < 2 then 1 else fib(n-1) + fib(n-2)

let () = Bench.run (fun () -> string_of_int (fib 30) ^ "\n")
