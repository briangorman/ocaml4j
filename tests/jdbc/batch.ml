(* batch insert of 10k rows. *)
open Jdbc_util

let () =
  Jvm.with_resource (connect "jdbc:h2:mem:batch") (fun conn ->
    exec conn "CREATE TABLE b (id INT PRIMARY KEY, v VARCHAR(20))";
    ignore (Jvm.call conn "setAutoCommit" [| Jvm.of_bool false |]);
    Jvm.with_resource (Jvm.call conn "prepareStatement" [| s "INSERT INTO b VALUES (?, ?)" |]) (fun ps ->
      for k = 1 to 10_000 do
        ignore (Jvm.call ps "setInt" [| i 1; i k |]);
        ignore (Jvm.call ps "setString" [| i 2; s ("v" ^ string_of_int k) |]);
        ignore (Jvm.call ps "addBatch" [||]);
        if k mod 1000 = 0 then ignore (Jvm.call ps "executeBatch" [||])
      done);
    ignore (Jvm.call conn "commit" [||]);
    Printf.printf "rows: %d\n" (count conn "b");
    query_rows conn "SELECT SUM(id), MAX(v) FROM b" (fun rs ->
      Printf.printf "sum=%d max=%s\n"
        (Jvm.to_int (Jvm.call rs "getLong" [| i 1 |]))
        (Jvm.to_string (Jvm.call rs "getString" [| i 2 |]))))
