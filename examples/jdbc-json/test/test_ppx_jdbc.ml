(* The README's JDBC example in method-call syntax (ocamlj ppx), against H2. *)
let () =
  let conn = [%jvm Java.Sql.DriverManager.getConnection "jdbc:h2:mem:ppx"] in
  let st = conn#!createStatement () in
  ignore (st#!execute "CREATE TABLE t (id INT)");
  ignore (st#!executeUpdate "INSERT INTO t VALUES (1), (2), (3)");
  let rs = st#!executeQuery "SELECT COUNT(*) FROM t" in
  let count = ref 0 in
  while rs#!next () do count := rs#!getInt 1 done;
  conn#!close ();
  if !count <> 3 then (Printf.printf "FAIL count %d\n" !count; exit 1);
  print_endline "test_ppx_jdbc: ok"
