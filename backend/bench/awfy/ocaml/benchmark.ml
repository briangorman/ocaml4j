(* Are We Fast Yet's Benchmark class: [benchmark] does one run of the workload and
   [verify_result] checks its result; the harness measures [inner_benchmark_loop]. A
   benchmark that checks its result after the inner loop (Mandelbrot, NBody) gives its own. *)
type t = { inner_benchmark_loop : int -> bool }

let make ~benchmark ~verify_result =
  let inner_benchmark_loop inner_iterations =
    let rec go i = i >= inner_iterations || (verify_result (benchmark ()) && go (i + 1)) in
    go 0
  in
  { inner_benchmark_loop }
