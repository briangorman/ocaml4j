let load f =
  try Dynlink.loadfile f with Dynlink.Error e -> print_endline ("error: " ^ Dynlink.error_message e)
let () =
  print_endline ("native: " ^ string_of_bool Dynlink.is_native);
  for i = 1 to Array.length Sys.argv - 1 do load Sys.argv.(i) done;
  List.iter (fun (n, f) -> Printf.printf "%s 10 = %d\n" n (f 10)) (List.rev !App.registry);
  List.iter (fun (c : App.counter) -> Printf.printf "%s %d %s\n" c.label c.hits c.seen) (List.rev !App.counters);
  print_endline (String.concat " " (List.filter (fun u -> u = "App" || u = "Plugin" || u = "Plugin2") (Dynlink.all_units ())))
