(* parameter and column types, including NULL, decimal and timestamp. *)
open Jdbc_util

let () =
  Jvm.with_resource (connect "jdbc:h2:mem:types") (fun conn ->
    exec conn
      "CREATE TABLE t (id BIGINT, label VARCHAR(20), qty INT, price DECIMAL(10,2), \
       ratio DOUBLE, active BOOLEAN, created TIMESTAMP, data VARBINARY(16))";
    Jvm.with_resource
      (Jvm.call conn "prepareStatement" [| s "INSERT INTO t VALUES (?, ?, ?, ?, ?, ?, ?, ?)" |])
      (fun ps ->
        let decimal = Jvm.new_ "java.math.BigDecimal" [| s "1234.56" |] in
        let ts = Jvm.call_static "java.sql.Timestamp" "valueOf" [| s "2026-12-01 10:30:00" |] in
        ignore (Jvm.call ps "setLong" [| i 1; Jvm.of_int64 9_000_000_000L |]);
        ignore (Jvm.call ps "setString" [| i 2; s "first" |]);
        ignore (Jvm.call ps "setInt" [| i 3; i 7 |]);
        ignore (Jvm.call ps "setBigDecimal" [| i 4; decimal |]);
        ignore (Jvm.call ps "setDouble" [| i 5; Jvm.of_float 0.25 |]);
        ignore (Jvm.call ps "setBoolean" [| i 6; Jvm.of_bool true |]);
        ignore (Jvm.call ps "setTimestamp" [| i 7; ts |]);
        ignore (Jvm.call ps "setBytes" [| i 8; Jvm.of_bytes (Bytes.of_string "\x00\x01\xff") |]);
        ignore (Jvm.call ps "executeUpdate" [||]);
        (* second row: NULLs *)
        let types = Jvm.get_static "java.sql.Types" "INTEGER" in
        ignore (Jvm.call ps "setLong" [| i 1; Jvm.of_int64 2L |]);
        ignore (Jvm.call ps "setNull" [| i 2; Jvm.get_static "java.sql.Types" "VARCHAR" |]);
        ignore (Jvm.call ps "setNull" [| i 3; types |]);
        ignore (Jvm.call ps "setNull" [| i 4; Jvm.get_static "java.sql.Types" "DECIMAL" |]);
        ignore (Jvm.call ps "setNull" [| i 5; Jvm.get_static "java.sql.Types" "DOUBLE" |]);
        ignore (Jvm.call ps "setNull" [| i 6; Jvm.get_static "java.sql.Types" "BOOLEAN" |]);
        ignore (Jvm.call ps "setNull" [| i 7; Jvm.get_static "java.sql.Types" "TIMESTAMP" |]);
        ignore (Jvm.call ps "setNull" [| i 8; Jvm.get_static "java.sql.Types" "VARBINARY" |]);
        ignore (Jvm.call ps "executeUpdate" [||]));
    query_rows conn "SELECT * FROM t ORDER BY id DESC" (fun rs ->
      let id = Jvm.to_int64 (Jvm.call rs "getLong" [| s "id" |]) in
      let label = Jvm.to_string_opt (Jvm.call rs "getString" [| s "label" |]) in
      let qty = Jvm.to_int (Jvm.call rs "getInt" [| s "qty" |]) in
      let qty_null = Jvm.to_bool (Jvm.call rs "wasNull" [||]) in
      let price = Jvm.call rs "getBigDecimal" [| s "price" |] in
      let ratio = Jvm.to_float (Jvm.call rs "getDouble" [| s "ratio" |]) in
      let active = Jvm.to_bool (Jvm.call rs "getBoolean" [| s "active" |]) in
      let created = Jvm.call rs "getTimestamp" [| s "created" |] in
      let data = Jvm.call rs "getBytes" [| s "data" |] in
      Printf.printf "id=%Ld label=%s qty=%s price=%s ratio=%g active=%b created=%s data=%s\n"
        id
        (Option.value label ~default:"NULL")
        (if qty_null then "NULL" else string_of_int qty)
        (if Jvm.is_null price then "NULL" else Jvm.to_java_string price)
        ratio active
        (if Jvm.is_null created then "NULL" else Jvm.to_java_string created)
        (if Jvm.is_null data then "NULL"
         else String.concat "," (List.map (fun c -> string_of_int (Char.code c))
                                   (List.of_seq (Bytes.to_seq (Jvm.to_bytes data)))))))
