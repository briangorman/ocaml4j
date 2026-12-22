let check name cond = if not cond then (Printf.eprintf "FAILED: %s\n" name; exit 1)

let () =
  let conn : Java.Sql.Connection.t = Inventory.connect () in
  Inventory.setup conn;
  Inventory.insert_all conn Inventory.sample;
  let low = Inventory.low_stock conn 10 in
  check "low stock ids" (List.map (fun it -> it.Inventory.id) low = [ 2; 3 ]);
  check "total value" (abs_float (Inventory.total_value conn -. (12. *. 49.99 +. 3. *. 19.5 +. 140. *. 4.25)) < 1e-6);
  (* duplicate primary key: the SQLException surfaces as an OCaml exception, matched by type *)
  (match Inventory.insert_all conn [ List.hd Inventory.sample ] with
   | () -> check "duplicate key rejected" false
   | exception e ->
     (match Java.Sql.SQLException.of_exn e with
      | Some (ex : Java.Sql.SQLException.t) ->
        check "SQL state" (String.length (ex#!getSQLState ()) = 5);
        conn#!rollback ()
      | None -> raise e));
  check "still 4 rows" (List.length (Inventory.low_stock conn (Int32.to_int Int32.max_int)) = 4);
  conn#!close ();
  print_endline "test_inventory: ok"
