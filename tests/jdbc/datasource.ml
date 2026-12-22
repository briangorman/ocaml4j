(* DataSource and iteration over results. *)
open Jdbc_util

let () =
  let ds = Jvm.new_ "org.h2.jdbcx.JdbcDataSource" [||] in
  ignore (Jvm.call ds "setURL" [| s "jdbc:h2:mem:ds;DB_CLOSE_DELAY=-1" |]);
  Jvm.with_resource (Jvm.call ds "getConnection" [||]) (fun conn ->
    exec conn "CREATE TABLE langs (name VARCHAR(20), yr INT)";
    exec conn "INSERT INTO langs VALUES ('OCaml', 1996), ('Java', 1995), ('ML', 1973)";
    let rows = ref [] in
    query_rows conn "SELECT name, yr FROM langs ORDER BY yr" (fun rs ->
      rows := (Jvm.to_string (Jvm.call rs "getString" [| i 1 |]),
               Jvm.to_int (Jvm.call rs "getInt" [| i 2 |])) :: !rows);
    List.iter (fun (n, y) -> Printf.printf "%s (%d)\n" n y) (List.rev !rows))
