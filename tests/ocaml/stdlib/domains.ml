let rec fib n = if n < 2 then n else fib (n - 1) + fib (n - 2)
let key = Domain.DLS.new_key (fun () -> "initial")
let () =
  let ds = List.init 4 (fun i -> Domain.spawn (fun () ->
    Domain.DLS.set key (Printf.sprintf "domain %d" i);
    (fib (20 + i), Domain.DLS.get key))) in
  List.iter (fun d -> let (f, s) = Domain.join d in Printf.printf "%d %s\n" f s) ds;
  Printf.printf "main DLS: %s\n" (Domain.DLS.get key);
  let counter = Atomic.make 0 in
  let ds = List.init 8 (fun _ -> Domain.spawn (fun () -> for _ = 1 to 10_000 do Atomic.incr counter done)) in
  List.iter Domain.join ds;
  Printf.printf "atomic counter: %d\n" (Atomic.get counter);
  match Domain.join (Domain.spawn (fun () -> failwith "in domain")) with
  | () -> ()
  | exception Failure m -> Printf.printf "join re-raised: %s\n" m
