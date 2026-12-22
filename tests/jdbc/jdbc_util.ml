(* Small helpers shared by the JDBC tests, written against the untyped Jvm module. *)
let s = Jvm.of_string
let i = Jvm.of_int

let connect url = Jvm.call_static "java.sql.DriverManager" "getConnection" [| s url |]

let exec conn sql =
  Jvm.with_resource (Jvm.call conn "createStatement" [||]) (fun st ->
    ignore (Jvm.call st "execute" [| s sql |]))

let query_rows conn sql (f : Jvm.obj -> unit) =
  Jvm.with_resource (Jvm.call conn "createStatement" [||]) (fun st ->
    Jvm.with_resource (Jvm.call st "executeQuery" [| s sql |]) (fun rs ->
      while Jvm.to_bool (Jvm.call rs "next" [||]) do f rs done))

let count conn table =
  let n = ref 0 in
  query_rows conn ("SELECT COUNT(*) FROM " ^ table) (fun rs ->
    n := Jvm.to_int (Jvm.call rs "getInt" [| i 1 |]));
  !n
