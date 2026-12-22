let () =
  let conn : Java.Sql.Connection.t = Inventory.connect () in
  Fun.protect ~finally:(fun () -> conn#!close ()) (fun () ->
    Inventory.setup conn;
    Inventory.insert_all conn Inventory.sample;
    let report : Yojson.Safe.t =
      `Assoc [ "database", `String (Inventory.product_name conn);
               "low_stock", `List (List.map Inventory.json_of_item (Inventory.low_stock conn 10));
               "total_value", `Float (Inventory.total_value conn) ] in
    print_endline (Yojson.Safe.pretty_to_string report))
