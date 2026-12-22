(* HTTP routing and handlers, independent of both Netty and JDBC: a request goes in, a response
   comes out, and the data comes from a [store] (PostgreSQL in Petsite.Db, a list in the tests). *)
open Model

type response = { status : int; content_type : string; body : string }

let json ?(status = 200) j = { status; content_type = "application/json"; body = Yojson.Safe.to_string j }
let error status msg = json ~status (`Assoc [ "error", `String msg ])
let html body = { status = 200; content_type = "text/html; charset=utf-8"; body }

type approve_error = [ `No_application | `Not_pending | `Pet_adopted ]

type store = {
  list_pets : species:string option -> status:pet_status option -> pet list;
  get_pet : int -> pet option;
  create_pet : new_pet -> pet;
  (* [None] if the pet does not exist *)
  list_applications : int -> application list option;
  create_application : int -> new_application -> (application, [ `No_pet | `Pet_adopted ]) result;
  (* Approves one application, rejects the pet's other pending ones and marks the pet adopted,
     in one transaction. Returns the approved application. *)
  approve : int -> (application, approve_error) result;
}

(* ---- query strings ---- *)

let hex c = match c with
  | '0' .. '9' -> Some (Char.code c - 48)
  | 'a' .. 'f' -> Some (Char.code c - 87)
  | 'A' .. 'F' -> Some (Char.code c - 55)
  | _ -> None

(* application/x-www-form-urlencoded decoding; malformed escapes are kept as they are *)
let percent_decode s =
  let b = Buffer.create (String.length s) in
  let n = String.length s in
  let escape i =
    if i + 2 < n then
      match hex s.[i + 1], hex s.[i + 2] with Some h, Some l -> Some (Char.chr (h * 16 + l)) | _ -> None
    else None in
  let rec go i =
    if i < n then
      match s.[i] with
      | '+' -> Buffer.add_char b ' '; go (i + 1)
      | '%' -> (
          match escape i with
          | Some c -> Buffer.add_char b c; go (i + 3)
          | None -> Buffer.add_char b '%'; go (i + 1))
      | c -> Buffer.add_char b c; go (i + 1) in
  go 0;
  Buffer.contents b

let parse_query q =
  String.split_on_char '&' q
  |> List.filter (( <> ) "")
  |> List.map (fun kv ->
       match String.index_opt kv '=' with
       | Some k -> (percent_decode (String.sub kv 0 k), percent_decode (String.sub kv (k + 1) (String.length kv - k - 1)))
       | None -> (percent_decode kv, ""))

(* "/api/pets?species=dog" -> (["api"; "pets"], [("species", "dog")]) *)
let split_uri uri =
  let path, query = match String.index_opt uri '?' with
    | Some k -> (String.sub uri 0 k, String.sub uri (k + 1) (String.length uri - k - 1))
    | None -> (uri, "") in
  (List.filter (( <> ) "") (String.split_on_char '/' path), parse_query query)

let id_of s = match int_of_string_opt s with Some n when n > 0 && string_of_int n = s -> Some n | _ -> None

(* ---- handlers ---- *)

let list_pets store query =
  let opt k = match List.assoc_opt k query with Some "" | None -> None | Some v -> Some v in
  match Option.map pet_status_of_string (opt "status") with
  | Some None -> error 400 "status must be available or adopted"
  | st ->
    let species = Option.map String.lowercase_ascii (opt "species") in
    let pets = store.list_pets ~species ~status:(Option.join st) in
    json (`List (List.map json_of_pet pets))

let with_id s f = match id_of s with Some id -> f id | None -> error 404 "not found"

let route store ~meth ~uri ~body =
  let path, query = split_uri uri in
  match meth, path with
  | "GET", [] | "GET", [ "index.html" ] -> html Static.index_html
  | "GET", [ "api"; "health" ] -> json (`Assoc [ "status", `String "ok" ])
  | "GET", [ "api"; "pets" ] -> list_pets store query
  | "POST", [ "api"; "pets" ] -> (
      match validate_pet body with
      | Error errs -> json ~status:400 (json_of_errors errs)
      | Ok np -> json ~status:201 (json_of_pet (store.create_pet np)))
  | "GET", [ "api"; "pets"; id ] ->
    with_id id (fun id ->
      match store.get_pet id with Some p -> json (json_of_pet p) | None -> error 404 "no such pet")
  | "GET", [ "api"; "pets"; id; "applications" ] ->
    with_id id (fun id ->
      match store.list_applications id with
      | Some apps -> json (`List (List.map json_of_application apps))
      | None -> error 404 "no such pet")
  | "POST", [ "api"; "pets"; id; "applications" ] ->
    with_id id (fun id ->
      match validate_application body with
      | Error errs -> json ~status:400 (json_of_errors errs)
      | Ok na -> (
          match store.create_application id na with
          | Ok a -> json ~status:201 (json_of_application a)
          | Error `No_pet -> error 404 "no such pet"
          | Error `Pet_adopted -> error 409 "this pet has already been adopted"))
  | "POST", [ "api"; "applications"; id; "approve" ] ->
    with_id id (fun id ->
      match store.approve id with
      | Ok a -> json (json_of_application a)
      | Error `No_application -> error 404 "no such application"
      | Error `Not_pending -> error 409 "application is not pending"
      | Error `Pet_adopted -> error 409 "this pet has already been adopted")
  | _, ([] | [ "index.html" ] | [ "api"; ("health" | "pets") ] | [ "api"; "pets"; _ ]
       | [ "api"; "pets"; _; "applications" ] | [ "api"; "applications"; _; "approve" ]) ->
    error 405 ("method not allowed: " ^ meth)
  | _ -> error 404 "not found"

(* Wraps [route]: a handler that raises becomes a 500 with a JSON body (the message is logged,
   not sent to the client). *)
let handle ?(log = prerr_endline) store ~meth ~uri ~body =
  try route store ~meth ~uri ~body
  with e ->
    log (Printf.sprintf "%s %s failed: %s" meth uri (Printexc.to_string e));
    error 500 "internal error"
