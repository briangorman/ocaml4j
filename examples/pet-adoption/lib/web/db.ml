(* The PostgreSQL store, over JDBC with typed bindings (Java.Sql modules). Handlers run on several
   threads at once, so connections come from a HikariCP pool, configured and used from OCaml:
   borrowing is HikariDataSource.getConnection, returning is Connection.close, and Hikari checks
   connections and replaces broken ones (a database restart) itself. *)
open Petcore.Model
module HikariConfig = Com.Zaxxer.Hikari.HikariConfig
module HikariDataSource = Com.Zaxxer.Hikari.HikariDataSource

type config = { url : string; user : string; password : string; pool_size : int }

let getenv_or k d = match Sys.getenv_opt k with Some v when v <> "" -> v | _ -> d

let config_of_env () =
  { url = getenv_or "DB_URL" "jdbc:postgresql://127.0.0.1:5432/postgres";
    user = getenv_or "DB_USER" "postgres";
    password = getenv_or "DB_PASSWORD" "";
    pool_size = (match int_of_string_opt (getenv_or "DB_POOL_SIZE" "") with Some n when n > 0 -> n | _ -> 8) }

type t = { pool : HikariDataSource.t }

let make_pool c =
  (* Hikari skips its liveness check for connections used in the last 500 ms; checking every
     borrow means a database restart costs no failed requests (the pool replaces the connection) *)
  ignore [%jvm Java.Lang.System.setProperty "com.zaxxer.hikari.aliveBypassWindowMs" "0"];
  let hc = [%jvm HikariConfig.create ()] in
  hc#!setJdbcUrl c.url;
  hc#!setUsername c.user;
  hc#!setPassword c.password;
  hc#!setPoolName "pet-adoption";
  hc#!setMaximumPoolSize c.pool_size;
  hc#!setMinimumIdle c.pool_size;
  (* a request waits at most 10 s for a free connection, then fails (500) instead of hanging *)
  hc#!setConnectionTimeout 10_000L;
  hc#!addDataSourceProperty "ApplicationName" ([%jvm Java.Lang.String.create "ocamlj-pet-adoption"]);
  [%jvm HikariDataSource.create (hc : HikariConfig.t)]

(* try-with-resources *)
let using r f = Fun.protect ~finally:(fun () -> r#!Java.Lang.AutoCloseable.close ()) (fun () -> f r)

(* Borrows a connection for [f]; closing it gives it back to the pool. *)
let with_connection t f = using ((t.pool : HikariDataSource.t)#!getConnection ()) f

(* Runs [f] in a transaction: committed if it returns, rolled back if it raises. *)
let transaction (conn : Java.Sql.Connection.t) f =
  conn#!setAutoCommit false;
  Fun.protect ~finally:(fun () -> conn#!setAutoCommit true) (fun () ->
    match f conn with
    | v -> conn#!commit (); v
    | exception e -> (try conn#!rollback () with _ -> ()); raise e)

type param = S of string | I of int

let prepare (conn : Java.Sql.Connection.t) (sql : string) params =
  let ps = conn#!prepareStatement sql in
  List.iteri (fun k p -> match p with
    | S s -> ps#!setString (k + 1) s
    | I i -> ps#!setInt (k + 1) i) params;
  ps

let query conn sql params f =
  using (prepare conn sql params) (fun (ps : Java.Sql.PreparedStatement.t) ->
    using (ps#!executeQuery ()) (fun (rs : Java.Sql.ResultSet.t) ->
      let out = ref [] in
      while rs#!next () do out := f rs :: !out done;
      List.rev !out))

let update conn sql params = using (prepare conn sql params) (fun (ps : Java.Sql.PreparedStatement.t) -> ps#!executeUpdate ())

let exec (conn : Java.Sql.Connection.t) (sql : string) =
  using (conn#!createStatement ()) (fun (st : Java.Sql.Statement.t) -> ignore (st#!execute sql))

(* ---- schema ---- *)

let schema = [
  {|CREATE TABLE IF NOT EXISTS pet (
      id          SERIAL PRIMARY KEY,
      name        VARCHAR(60)   NOT NULL,
      species     VARCHAR(30)   NOT NULL,
      breed       VARCHAR(60)   NOT NULL DEFAULT '',
      age         INT           NOT NULL CHECK (age BETWEEN 0 AND 40),
      description VARCHAR(2000) NOT NULL DEFAULT '',
      status      VARCHAR(10)   NOT NULL DEFAULT 'available' CHECK (status IN ('available', 'adopted')))|};
  {|CREATE TABLE IF NOT EXISTS adoption_application (
      id             SERIAL PRIMARY KEY,
      pet_id         INT           NOT NULL REFERENCES pet (id),
      applicant_name VARCHAR(100)  NOT NULL,
      email          VARCHAR(254)  NOT NULL,
      message        VARCHAR(2000) NOT NULL DEFAULT '',
      created_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
      status         VARCHAR(10)   NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'approved', 'rejected')))|};
  "CREATE INDEX IF NOT EXISTS adoption_application_pet_id ON adoption_application (pet_id)";
]

let seed_pets = [
  { np_name = "Biscuit"; np_species = "dog"; np_breed = "Beagle"; np_age = 3;
    np_description = "Loves long walks and will follow his nose anywhere." };
  { np_name = "Miso"; np_species = "cat"; np_breed = "Tabby"; np_age = 2;
    np_description = "Curious, chatty, and an expert at finding sunny spots." };
  { np_name = "Pepper"; np_species = "dog"; np_breed = "Border Collie mix"; np_age = 5;
    np_description = "Smart and energetic; needs a home with a yard." };
  { np_name = "Clover"; np_species = "rabbit"; np_breed = "Holland Lop"; np_age = 1;
    np_description = "Gentle and quiet, enjoys fresh greens." };
  { np_name = "Ziggy"; np_species = "cat"; np_breed = "Siamese"; np_age = 7;
    np_description = "A calm senior who wants a warm lap." };
]

let pet_columns = "id, name, species, breed, age, description, status"

let pet_of_row (rs : Java.Sql.ResultSet.t) =
  { id = rs#!getInt "id";
    name = rs#!getString "name";
    species = rs#!getString "species";
    breed = rs#!getString "breed";
    age = rs#!getInt "age";
    description = rs#!getString "description";
    status = Option.value ~default:Available (pet_status_of_string (rs#!getString "status")) }

let app_columns =
  {|id, pet_id, applicant_name, email, message, status,
    to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"') AS created|}

let app_of_row (rs : Java.Sql.ResultSet.t) =
  { app_id = rs#!getInt "id";
    pet_id = rs#!getInt "pet_id";
    applicant_name = rs#!getString "applicant_name";
    email = rs#!getString "email";
    message = rs#!getString "message";
    created_at = rs#!getString "created";
    app_status = Option.value ~default:Pending (app_status_of_string (rs#!getString "status")) }

let insert_pet conn np =
  match query conn
          ("INSERT INTO pet (name, species, breed, age, description) VALUES (?, ?, ?, ?, ?) RETURNING " ^ pet_columns)
          [ S np.np_name; S np.np_species; S np.np_breed; I np.np_age; S np.np_description ] pet_of_row with
  | [ p ] -> p
  | _ -> failwith "INSERT ... RETURNING returned no row"

(* Creates the tables if they are missing and seeds a few pets into an empty database. *)
let init conn =
  transaction conn (fun conn ->
    (* two servers starting at once must not both seed *)
    exec conn "SELECT pg_advisory_xact_lock(4242)";
    List.iter (exec conn) schema;
    match query conn "SELECT COUNT(*) AS n FROM pet" [] (fun (rs : Java.Sql.ResultSet.t) -> rs#!getInt "n") with
    | [ 0 ] -> List.iter (fun np -> ignore (insert_pet conn np)) seed_pets; List.length seed_pets
    | _ -> 0)

(* ---- the store used by the router ---- *)

let get_pet_in conn ?(lock = false) id =
  match query conn ("SELECT " ^ pet_columns ^ " FROM pet WHERE id = ?" ^ if lock then " FOR UPDATE" else "")
          [ I id ] pet_of_row with
  | [ p ] -> Some p
  | _ -> None

let store t : Petcore.Router.store =
  let wc f = with_connection t f in
  { list_pets = (fun ~species ~status ->
        let conds, params = List.split (List.filter_map Fun.id [
            Option.map (fun s -> ("species = ?", S s)) species;
            Option.map (fun s -> ("status = ?", S (string_of_pet_status s))) status ]) in
        let where = if conds = [] then "" else " WHERE " ^ String.concat " AND " conds in
        wc (fun conn -> query conn ("SELECT " ^ pet_columns ^ " FROM pet" ^ where ^ " ORDER BY id") params pet_of_row));
    get_pet = (fun id -> wc (fun conn -> get_pet_in conn id));
    create_pet = (fun np -> wc (fun conn -> insert_pet conn np));
    list_applications = (fun pet_id ->
        wc (fun conn ->
          match get_pet_in conn pet_id with
          | None -> None
          | Some _ ->
            Some (query conn ("SELECT " ^ app_columns ^ " FROM adoption_application WHERE pet_id = ? ORDER BY id")
                    [ I pet_id ] app_of_row)));
    create_application = (fun pet_id na ->
        wc (fun conn -> transaction conn (fun conn ->
          (* FOR SHARE: the pet cannot be adopted between this check and the insert *)
          match query conn "SELECT status FROM pet WHERE id = ? FOR SHARE" [ I pet_id ]
                  (fun (rs : Java.Sql.ResultSet.t) -> rs#!getString "status") with
          | [] -> Error `No_pet
          | "adopted" :: _ -> Error `Pet_adopted
          | _ ->
            match query conn
                    ("INSERT INTO adoption_application (pet_id, applicant_name, email, message) VALUES (?, ?, ?, ?) RETURNING "
                     ^ app_columns)
                    [ I pet_id; S na.na_name; S na.na_email; S na.na_message ] app_of_row with
            | [ a ] -> Ok a
            | _ -> failwith "INSERT ... RETURNING returned no row")));
    approve = (fun app_id ->
        wc (fun conn -> transaction conn (fun conn ->
          (* Lock the pet row first: every approval for the same pet queues on it, so two
             approvals racing for one pet cannot both succeed (or deadlock). *)
          match query conn "SELECT pet_id FROM adoption_application WHERE id = ?" [ I app_id ]
                  (fun (rs : Java.Sql.ResultSet.t) -> rs#!getInt "pet_id") with
          | [] -> Error `No_application
          | pet_id :: _ ->
            let pet = get_pet_in conn ~lock:true pet_id in
            match query conn "SELECT status FROM adoption_application WHERE id = ? FOR UPDATE" [ I app_id ]
                    (fun (rs : Java.Sql.ResultSet.t) -> rs#!getString "status"), pet with
            | ("pending" :: _), Some { status = Available; _ } ->
              ignore (update conn "UPDATE adoption_application SET status = 'approved' WHERE id = ?" [ I app_id ]);
              ignore (update conn
                        "UPDATE adoption_application SET status = 'rejected' WHERE pet_id = ? AND id <> ? AND status = 'pending'"
                        [ I pet_id; I app_id ]);
              ignore (update conn "UPDATE pet SET status = 'adopted' WHERE id = ?" [ I pet_id ]);
              (match query conn ("SELECT " ^ app_columns ^ " FROM adoption_application WHERE id = ?") [ I app_id ]
                       app_of_row with
               | [ a ] -> Ok a
               | _ -> failwith "approved application vanished")
            | ("pending" :: _), _ -> Error `Pet_adopted
            | _ -> Error `Not_pending)));
  }

let connect config =
  let t = { pool = make_pool config } in
  (t, with_connection t init)

let close t = (t.pool : HikariDataSource.t)#!close ()
