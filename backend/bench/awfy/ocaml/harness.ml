(* Port of Are We Fast Yet's harness (benchmarks/Java/src/Harness.java and Run.java; MIT
   License, see ../LICENSE), with the same arguments and output:

     harness BENCHMARK [NUM-ITERATIONS [INNER-ITERATIONS]]

   prints "NAME: iterations=1 runtime: Tus" per iteration and the total, in microseconds. *)

external gettimeofday : unit -> float = "caml_unix_gettimeofday"

let benchmark_suite = function
  | "Bounce" -> Bounce.make
  | "CD" -> Cd.make
  | "DeltaBlue" -> Deltablue.make
  | "Havlak" -> Havlak.make
  | "Json" -> Json.make
  | "List" -> Lists.make
  | "Mandelbrot" -> Mandelbrot.make
  | "NBody" -> Nbody.make
  | "Permute" -> Permute.make
  | "Queens" -> Queens.make
  | "Richards" -> Richards.make
  | "Sieve" -> Sieve.make
  | "Storage" -> Storage.make
  | "Towers" -> Towers.make
  | name -> failwith ("No benchmark found with the name: " ^ name)

let () =
  if Array.length Sys.argv < 2 then begin
    print_endline "Harness benchmark [num-iterations [inner-iter]]";
    exit 1
  end;
  let name = Sys.argv.(1) in
  let arg i default = if Array.length Sys.argv > i then int_of_string Sys.argv.(i) else default in
  let num_iterations = arg 2 1 and inner_iterations = arg 3 1 in
  let suite = benchmark_suite name in
  Printf.printf "Starting %s benchmark ...\n%!" name;
  let bench = suite () in
  let total = ref 0 in
  for _ = 1 to num_iterations do
    let start_time = gettimeofday () in
    if not (bench.Benchmark.inner_benchmark_loop inner_iterations) then
      failwith "Benchmark failed with incorrect result";
    let run_time = int_of_float ((gettimeofday () -. start_time) *. 1e6) in
    Printf.printf "%s: iterations=1 runtime: %dus\n%!" name run_time;
    total := !total + run_time
  done;
  Printf.printf "%s: iterations=%d average: %dus total: %dus\n\n\n" name num_iterations
    (!total / num_iterations) !total;
  Printf.printf "Total Runtime: %dus\n%!" !total
