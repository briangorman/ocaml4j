(* domainslib: a domain pool with parallel_for, parallel_for_reduce, async/await and channels. *)
module T = Domainslib.Task
module C = Domainslib.Chan

let rec fib n = if n < 2 then n else fib (n - 1) + fib (n - 2)

let rec pfib pool n =
  if n < 20 then fib n
  else
    let a = T.async pool (fun () -> pfib pool (n - 1)) in
    let b = pfib pool (n - 2) in
    T.await pool a + b

let () =
  let pool = T.setup_pool ~num_domains:3 () in
  let arr = Array.make 100_000 0 in
  T.run pool (fun () -> T.parallel_for pool ~start:0 ~finish:(Array.length arr - 1) ~body:(fun i -> arr.(i) <- i * i));
  Printf.printf "parallel_for: arr.(99999) = %d\n" arr.(99_999);
  let sum = T.run pool (fun () ->
      T.parallel_for_reduce pool ( + ) 0 ~start:1 ~finish:1_000_000 ~body:(fun i -> i mod 7)) in
  Printf.printf "parallel_for_reduce: %d\n" sum;
  Printf.printf "parallel fib 27: %d\n" (T.run pool (fun () -> pfib pool 27));
  let c = C.make_bounded 4 in
  let producers = List.init 3 (fun d -> Domain.spawn (fun () -> for i = 1 to 100 do C.send c (d * 1000 + i) done)) in
  let total = ref 0 in
  for _ = 1 to 300 do total := !total + C.recv c done;
  List.iter Domain.join producers;
  Printf.printf "channel total: %d\n" !total;
  T.teardown_pool pool;
  print_endline "pool torn down"
