let () =
  let db = Sqlite3.db_open ":memory:" in
  let ok rc = if rc <> Sqlite3.Rc.OK && rc <> Sqlite3.Rc.DONE then failwith (Sqlite3.Rc.to_string rc) in
  ok (Sqlite3.exec db "CREATE TABLE t (id INTEGER PRIMARY KEY, name TEXT, score REAL)");
  let st = Sqlite3.prepare db "INSERT INTO t (name, score) VALUES (?, ?)" in
  List.iter (fun (n, s) ->
    ok (Sqlite3.bind_text st 1 n);
    ok (Sqlite3.bind_double st 2 s);
    ok (Sqlite3.step st);
    ok (Sqlite3.reset st)) [ "ada", 9.5; "grace", 8.25; "alan", 7.0 ];
  ok (Sqlite3.finalize st);
  (* exec with a callback: C calls back into OCaml for each row *)
  ok (Sqlite3.exec_not_null_no_headers db "SELECT name, score FROM t ORDER BY score DESC"
        ~cb:(fun row -> Printf.printf "%s %s\n" row.(0) row.(1)));
  (* a user-defined SQL function: the OCaml closure is kept in a global root *)
  Sqlite3.create_fun1 db "shout" (function
    | Sqlite3.Data.TEXT s -> Sqlite3.Data.TEXT (String.uppercase_ascii s ^ "!")
    | d -> d);
  let st = Sqlite3.prepare db "SELECT shout(name) FROM t WHERE id = 2" in
  ignore (Sqlite3.step st);
  print_endline (Sqlite3.Data.to_string_exn (Sqlite3.column st 0));
  ok (Sqlite3.finalize st);
  (match Sqlite3.exec db "SELECT * FROM missing" with
   | Sqlite3.Rc.ERROR -> Printf.printf "error: %s\n" (Sqlite3.errmsg db)
   | rc -> print_endline (Sqlite3.Rc.to_string rc));
  Printf.printf "closed %b\n" (Sqlite3.db_close db)
