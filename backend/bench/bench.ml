external gettimeofday : unit -> float = "caml_unix_gettimeofday"
(* Benchmark driver: runs a benchmark's work BENCH_ITERS times (default 10) in one process,
   printing each iteration's wall time to stderr ("iter I MS") and the last iteration's result
   to stdout, which the runner compares across runtimes. Iteration 1 includes the interpreter's
   warm-up on ocaml4j; the last iterations show its steady state. *)
let run (work : unit -> string) =
  let iters = match Sys.getenv_opt "BENCH_ITERS" with Some s -> int_of_string s | None -> 10 in
  let result = ref "" in
  for i = 1 to iters do
    let t0 = gettimeofday () in
    result := work ();
    Printf.eprintf "iter %d %.3f\n%!" i ((gettimeofday () -. t0) *. 1000.)
  done;
  print_string !result
