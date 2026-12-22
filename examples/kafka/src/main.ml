let () =
  let topic = Printf.sprintf "orders-%d" (int_of_float (Unix.time ())) in
  Events.create_topic topic 3;
  let events = List.init 1000 (fun k -> (Printf.sprintf "customer-%d" (k mod 17), Printf.sprintf "order %d" k)) in
  let t0 = Unix.gettimeofday () in
  let acked, errors = Events.produce topic events in
  Printf.printf "produced %d events to %s (%d acked, %d errors) in %.2fs\n%!" (List.length events) topic acked errors
    (Unix.gettimeofday () -. t0);
  let got = Events.consume topic "ocamlj-example" (List.length events) in
  let per_partition = Array.make 3 0 in
  List.iter (fun (_, _, p) -> per_partition.(p) <- per_partition.(p) + 1) got;
  Printf.printf "consumed %d events; per partition: %s\n" (List.length got)
    (String.concat ", " (Array.to_list (Array.map string_of_int per_partition)))
