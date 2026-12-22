(* connect, create, insert with a prepared statement, select. *)
open Jdbc_util

let () =
  Jvm.with_resource (connect "jdbc:h2:mem:users") (fun conn ->
    exec conn "CREATE TABLE users (id INT PRIMARY KEY, name VARCHAR(50))";
    Jvm.with_resource
      (Jvm.call conn "prepareStatement" [| s "INSERT INTO users VALUES (?, ?)" |])
      (fun ps ->
        List.iter (fun (id, name) ->
          ignore (Jvm.call ps "setInt" [| i 1; i id |]);
          ignore (Jvm.call ps "setString" [| i 2; s name |]);
          let n = Jvm.to_int (Jvm.call ps "executeUpdate" [||]) in
          Printf.printf "inserted %d row(s) for %s\n" n name)
          [ (1, "ada"); (2, "grace"); (3, "barbara") ]);
    Jvm.with_resource
      (Jvm.call conn "prepareStatement" [| s "SELECT id, name FROM users WHERE id >= ? ORDER BY id" |])
      (fun ps ->
        ignore (Jvm.call ps "setInt" [| i 1; i 2 |]);
        Jvm.with_resource (Jvm.call ps "executeQuery" [||]) (fun rs ->
          while Jvm.to_bool (Jvm.call rs "next" [||]) do
            Printf.printf "%d %s\n"
              (Jvm.to_int (Jvm.call rs "getInt" [| i 1 |]))
              (Jvm.to_string (Jvm.call rs "getString" [| s "name" |]))
          done));
    let md = Jvm.call conn "getMetaData" [||] in
    Printf.printf "driver: %s\n" (Jvm.to_string (Jvm.call md "getDatabaseProductName" [||])))
