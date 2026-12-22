(* commit keeps rows, rollback discards them. *)
open Jdbc_util

let insert conn id =
  Jvm.with_resource (Jvm.call conn "prepareStatement" [| s "INSERT INTO acct VALUES (?)" |]) (fun ps ->
    ignore (Jvm.call ps "setInt" [| i 1; i id |]);
    ignore (Jvm.call ps "executeUpdate" [||]))

let () =
  Jvm.with_resource (connect "jdbc:h2:mem:tx") (fun conn ->
    exec conn "CREATE TABLE acct (id INT PRIMARY KEY)";
    ignore (Jvm.call conn "setAutoCommit" [| Jvm.of_bool false |]);
    insert conn 1;
    insert conn 2;
    ignore (Jvm.call conn "commit" [||]);
    Printf.printf "after commit: %d rows\n" (count conn "acct");
    insert conn 3;
    Printf.printf "before rollback: %d rows\n" (count conn "acct");
    ignore (Jvm.call conn "rollback" [||]);
    Printf.printf "after rollback: %d rows\n" (count conn "acct");
    let sp = Jvm.call conn "setSavepoint" [| s "sp1" |] in
    insert conn 4;
    ignore (Jvm.call conn "rollback" [| sp |]);
    ignore (Jvm.call conn "commit" [||]);
    Printf.printf "after savepoint rollback: %d rows\n" (count conn "acct"))
