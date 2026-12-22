(* A small inventory service over JDBC, using generated Java bindings. *)
module Connection = Java.Sql.Connection
module ResultSet = Java.Sql.ResultSet
module BigDecimal = Java.Math.BigDecimal

let getenv_or k d = match Sys.getenv_opt k with Some v when v <> "" -> v | _ -> d

(* try-with-resources *)
let using r f = Fun.protect ~finally:(fun () -> r#!Java.Lang.AutoCloseable.close ()) (fun () -> f r)

let connect () : Connection.t =
  let url = getenv_or "DB_URL" "jdbc:h2:mem:inventory;DB_CLOSE_DELAY=-1" in
  let props = [%jvm Java.Util.Properties.create ()] in
  ignore (props#!setProperty "user" (getenv_or "DB_USER" "sa"));
  ignore (props#!setProperty "password" (getenv_or "DB_PASSWORD" ""));
  [%jvm Java.Sql.DriverManager.getConnection (url : string) props]

let product_name (conn : Connection.t) = (conn#!getMetaData () : Java.Sql.DatabaseMetaData.t)#!getDatabaseProductName ()

let exec (conn : Connection.t) (sql : string) =
  using (conn#!createStatement ()) (fun (st : Java.Sql.Statement.t) -> ignore (st#!execute sql))

let setup conn =
  exec conn "DROP TABLE IF EXISTS item";
  exec conn "CREATE TABLE item (id INT PRIMARY KEY, name VARCHAR(100) NOT NULL, qty INT NOT NULL, price DECIMAL(10,2) NOT NULL)"

type item = { id : int; name : string; qty : int; price : float }

(* Inserts in one transaction with a batched prepared statement. *)
let insert_all (conn : Connection.t) items =
  conn#!setAutoCommit false;
  using (conn#!prepareStatement "INSERT INTO item (id, name, qty, price) VALUES (?, ?, ?, ?)")
    (fun (ps : Java.Sql.PreparedStatement.t) ->
      List.iter (fun it ->
        ps#!setInt 1 it.id;
        ps#!setString 2 it.name;
        ps#!setInt 3 it.qty;
        ps#!setBigDecimal 4 ([%jvm BigDecimal.valueOf (it.price : float)]);
        ps#!addBatch ()) items;
      ignore (ps#!executeBatch ()));
  conn#!commit ();
  conn#!setAutoCommit true

let query (conn : Connection.t) (sql : string) (params : int list) f =
  using (conn#!prepareStatement sql) (fun (ps : Java.Sql.PreparedStatement.t) ->
    List.iteri (fun k p -> ps#!setInt (k + 1) p) params;
    using (ps#!executeQuery ()) (fun (rs : ResultSet.t) ->
      let out = ref [] in
      while rs#!next () do out := f rs :: !out done;
      List.rev !out))

let item_of_row (rs : ResultSet.t) =
  { id = rs#!getInt "id";
    name = rs#!getString "name";
    qty = rs#!getInt "qty";
    price = (rs#!getBigDecimal "price")#!doubleValue () }

let low_stock conn limit =
  query conn "SELECT id, name, qty, price FROM item WHERE qty < ? ORDER BY id" [ limit ] item_of_row

let total_value conn =
  match query conn "SELECT SUM(qty * price) AS v FROM item" [] (fun (rs : ResultSet.t) ->
      (rs#!getBigDecimal "v")#!doubleValue ()) with
  | [ v ] -> v
  | _ -> 0.

let json_of_item it : Yojson.Safe.t =
  `Assoc [ "id", `Int it.id; "name", `String it.name; "qty", `Int it.qty; "price", `Float it.price ]

let sample =
  [ { id = 1; name = "keyboard"; qty = 12; price = 49.99 };
    { id = 2; name = "mouse"; qty = 3; price = 19.5 };
    { id = 3; name = "monitor"; qty = 0; price = 189.0 };
    { id = 4; name = "cable"; qty = 140; price = 4.25 } ]
