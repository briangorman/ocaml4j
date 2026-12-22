(* ocamlj run   -- configured by PORT (default 8080), DB_URL, DB_USER, DB_PASSWORD *)
let () =
  let port = match Sys.getenv_opt "PORT" with
    | Some p when p <> "" -> (match int_of_string_opt p with Some n -> n | None -> failwith ("bad PORT: " ^ p))
    | _ -> 8080 in
  let config = Petsite.Db.config_of_env () in
  Printf.printf "connecting to %s as %s\n%!" config.url config.user;
  let db, seeded = Petsite.Db.connect config in
  if seeded > 0 then Printf.printf "created schema, seeded %d pets\n%!" seeded;
  let server = Petsite.Server.start ~port (Petsite.Db.store db) in
  Printf.printf "pet adoption site listening on http://localhost:%d/\n%!" server.port;
  Petsite.Server.wait server;
  Petsite.Db.close db
