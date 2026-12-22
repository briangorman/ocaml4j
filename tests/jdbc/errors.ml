(* SQLException with SQL state, resources closed after exceptions. *)
open Jdbc_util

let () =
  Jvm.with_resource (connect "jdbc:h2:mem:errors") (fun conn ->
    exec conn "CREATE TABLE k (id INT PRIMARY KEY)";
    exec conn "INSERT INTO k VALUES (1)";
    (try exec conn "INSERT INTO k VALUES (1)"
     with Jvm.Java_exception e when Jvm.instance_of e "java.sql.SQLException" ->
       Printf.printf "duplicate key: SQLState=%s errorCode=%d\n"
         (Jvm.to_string (Jvm.call e "getSQLState" [||]))
         (Jvm.to_int (Jvm.call e "getErrorCode" [||])));
    (try exec conn "SELECT * FROM missing_table"
     with Jvm.Java_exception e -> Printf.printf "missing table: SQLState=%s\n"
                                     (Jvm.to_string (Jvm.call e "getSQLState" [||])));
    (* the statement must be closed even though the body raised *)
    let st = Jvm.call conn "createStatement" [||] in
    (try Jvm.with_resource st (fun _ -> failwith "body failed")
     with Failure m -> Printf.printf "caught: %s\n" m);
    Printf.printf "statement closed: %b\n" (Jvm.to_bool (Jvm.call st "isClosed" [||]));
    (* OCaml exceptions pass through Java frames unchanged when raised by OCaml code *)
    match Jvm.call conn "isClosed" [||] |> Jvm.to_bool with
    | false -> print_endline "connection still open"
    | true -> print_endline "connection closed?")
