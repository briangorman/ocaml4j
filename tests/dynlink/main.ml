let load f =
  try Dynlink.loadfile f with
  | Dynlink.Error e -> Printf.printf "load %s: %s\n" f (Dynlink.error_message e)

let () =
  Printf.printf "native: %b\n" Dynlink.is_native;
  load "plugin_a.cmo";
  load "plugin_b.cma";
  load "missing.cmo";
  load "bad.cmo";
  List.iter (fun (name, f) ->
    match f 10 with
    | v -> Printf.printf "%s 10 = %d\n" name v
    | exception Registry.Plugin_error m -> Printf.printf "%s raised Plugin_error %s\n" name m)
    (List.rev !Registry.plugins);
  Printf.printf "loaded units: %s\n" (String.concat "," (List.sort compare (Dynlink.all_units () |> List.filter (fun u -> String.length u > 6 && String.sub u 0 6 = "Plugin"))))
