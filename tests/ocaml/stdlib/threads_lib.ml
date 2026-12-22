(* ocamlc-flags: -I +unix -I +threads unix.cma threads.cma *)
let () =
  let m = Mutex.create () in
  let counter = ref 0 in
  let worker n () =
    for _ = 1 to 10_000 do
      Mutex.lock m; incr counter; Mutex.unlock m
    done;
    n * 2
  in
  let results = Array.make 4 0 in
  let ts = List.init 4 (fun i -> Thread.create (fun () -> results.(i) <- worker i ()) ()) in
  List.iter Thread.join ts;
  Printf.printf "counter=%d results=%s\n" !counter
    (String.concat "," (Array.to_list (Array.map string_of_int results)));
  (* condition variables: producer/consumer *)
  let q = Queue.create () and c = Condition.create () in
  let consumer = Thread.create (fun () ->
    let sum = ref 0 in
    for _ = 1 to 100 do
      Mutex.lock m;
      while Queue.is_empty q do Condition.wait c m done;
      sum := !sum + Queue.pop q;
      Mutex.unlock m
    done;
    Printf.printf "consumed sum=%d\n%!" !sum) () in
  for i = 1 to 100 do
    Mutex.lock m; Queue.push i q; Condition.signal c; Mutex.unlock m
  done;
  Thread.join consumer;
  (* Event channels *)
  let ch = Event.new_channel () in
  let t = Thread.create (fun () -> Event.sync (Event.send ch "via event")) () in
  print_endline (Event.sync (Event.receive ch));
  Thread.join t;
  Printf.printf "self id main=%d\n" (Thread.id (Thread.self ()))
