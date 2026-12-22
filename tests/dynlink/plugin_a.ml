let table = Hashtbl.create 8
let () =
  Hashtbl.replace table "seed" 7;
  Registry.register "square" (fun x -> x * x + Hashtbl.find table "seed" - 7);
  Printf.printf "plugin_a initialised (%d registered)\n" (List.length !Registry.plugins)
