(* Round trip through a broker: per-key ordering must be preserved (same key, same partition). *)
let () =
  let topic = Printf.sprintf "test-%d-%d" (Unix.getpid ()) (int_of_float (Unix.time ())) in
  Events.create_topic topic 4;
  let events = List.init 200 (fun k -> (Printf.sprintf "k%d" (k mod 5), string_of_int k)) in
  let acked, errors = Events.produce topic events in
  assert (acked = 200 && errors = 0);
  let got = Events.consume topic ("g-" ^ topic) 200 in
  assert (List.length got = 200);
  for k = 0 to 4 do
    let key = Printf.sprintf "k%d" k in
    let values = List.filter_map (fun (k', v, _) -> if k' = key then Some (int_of_string v) else None) got in
    assert (values = List.sort compare values);
    let parts = List.sort_uniq compare (List.filter_map (fun (k', _, p) -> if k' = key then Some p else None) got) in
    assert (List.length parts = 1)
  done;
  print_endline "test_events: ok"
