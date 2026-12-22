(* The domain: pets and adoption applications, their JSON codecs and input validation.
   Pure OCaml (yojson only); the JDBC store and the Netty server live in lib/web. *)

type pet_status = Available | Adopted
type app_status = Pending | Approved | Rejected

let string_of_pet_status = function Available -> "available" | Adopted -> "adopted"
let pet_status_of_string = function "available" -> Some Available | "adopted" -> Some Adopted | _ -> None
let string_of_app_status = function Pending -> "pending" | Approved -> "approved" | Rejected -> "rejected"
let app_status_of_string = function
  | "pending" -> Some Pending | "approved" -> Some Approved | "rejected" -> Some Rejected | _ -> None

type pet = {
  id : int;
  name : string;
  species : string;
  breed : string;
  age : int;
  description : string;
  status : pet_status;
}

type application = {
  app_id : int;
  pet_id : int;
  applicant_name : string;
  email : string;
  message : string;
  created_at : string;  (* ISO 8601, UTC *)
  app_status : app_status;
}

(* Validated input for POST /api/pets and POST /api/pets/:id/applications *)
type new_pet = { np_name : string; np_species : string; np_breed : string; np_age : int; np_description : string }
type new_application = { na_name : string; na_email : string; na_message : string }

let json_of_pet p : Yojson.Safe.t =
  `Assoc [ "id", `Int p.id; "name", `String p.name; "species", `String p.species; "breed", `String p.breed;
           "age", `Int p.age; "description", `String p.description;
           "status", `String (string_of_pet_status p.status) ]

let json_of_application a : Yojson.Safe.t =
  `Assoc [ "id", `Int a.app_id; "pet_id", `Int a.pet_id; "applicant_name", `String a.applicant_name;
           "email", `String a.email; "message", `String a.message; "created_at", `String a.created_at;
           "status", `String (string_of_app_status a.app_status) ]

(* Decoding back from JSON (used by clients and tests; the server only encodes these). *)
let pet_of_json (j : Yojson.Safe.t) : pet option =
  match j with
  | `Assoc l -> (
      match List.assoc_opt "id" l, List.assoc_opt "name" l, List.assoc_opt "species" l, List.assoc_opt "breed" l,
            List.assoc_opt "age" l, List.assoc_opt "description" l, List.assoc_opt "status" l with
      | Some (`Int id), Some (`String name), Some (`String species), Some (`String breed), Some (`Int age),
        Some (`String description), Some (`String st) ->
        Option.map (fun status -> { id; name; species; breed; age; description; status }) (pet_status_of_string st)
      | _ -> None)
  | _ -> None

let application_of_json (j : Yojson.Safe.t) : application option =
  match j with
  | `Assoc l -> (
      match List.assoc_opt "id" l, List.assoc_opt "pet_id" l, List.assoc_opt "applicant_name" l,
            List.assoc_opt "email" l, List.assoc_opt "message" l, List.assoc_opt "created_at" l,
            List.assoc_opt "status" l with
      | Some (`Int app_id), Some (`Int pet_id), Some (`String applicant_name), Some (`String email),
        Some (`String message), Some (`String created_at), Some (`String st) ->
        Option.map (fun app_status -> { app_id; pet_id; applicant_name; email; message; created_at; app_status })
          (app_status_of_string st)
      | _ -> None)
  | _ -> None

(* ---- validation ---- *)

(* One message per offending field, in field order. *)
type errors = (string * string) list

let json_of_errors (errs : errors) : Yojson.Safe.t =
  `Assoc [ "error", `String "validation failed";
           "details", `List (List.map (fun (f, m) -> `Assoc [ "field", `String f; "message", `String m ]) errs) ]

let utf8_length s =
  let n = ref 0 in
  String.iter (fun c -> if Char.code c land 0xC0 <> 0x80 then incr n) s;
  !n

(* Reads a field from a JSON object: [`Missing], [`Wrong_type] or the value. *)
type field_result = [ `Missing | `Wrong_type | `Ok of Yojson.Safe.t ]

let field l name : field_result =
  match List.assoc_opt name l with None | Some `Null -> `Missing | Some v -> `Ok v

let string_field ~required ~max l name errs =
  match field l name with
  | `Missing when required -> (None, (name, "is required") :: errs)
  | `Missing -> (Some "", errs)
  | `Ok (`String s) ->
    let s = String.trim s in
    if required && s = "" then (None, (name, "must not be empty") :: errs)
    else if utf8_length s > max then (None, (name, Printf.sprintf "must be at most %d characters" max) :: errs)
    else if String.exists (fun c -> Char.code c < 32 && c <> '\n' && c <> '\r' && c <> '\t') s then
      (None, (name, "contains control characters") :: errs)
    else (Some s, errs)
  | `Ok _ | `Wrong_type -> (None, (name, "must be a string") :: errs)

(* Deliberately simple: local@domain.tld, no spaces, one '@', a dot in the domain. *)
let valid_email s =
  String.length s <= 254
  && (not (String.exists (fun c -> c = ' ' || Char.code c < 32) s))
  && match String.split_on_char '@' s with
     | [ local; domain ] ->
       local <> "" && domain <> ""
       && (match String.rindex_opt domain '.' with
           | Some k -> k > 0 && k < String.length domain - 1
           | None -> false)
     | _ -> false

let valid_species s = s <> "" && String.for_all (fun c -> (c >= 'a' && c <= 'z') || c = '-') s

let parse_object body =
  match Yojson.Safe.from_string body with
  | `Assoc l -> Ok l
  | _ -> Error [ "body", "must be a JSON object" ]
  | exception Yojson.Json_error _ -> Error [ "body", "is not valid JSON" ]

let finish errs v = if errs = [] then Ok (v ()) else Error (List.rev errs)

let validate_application body : (new_application, errors) result =
  match parse_object body with
  | Error e -> Error e
  | Ok l ->
    let name, errs = string_field ~required:true ~max:100 l "applicant_name" [] in
    let email, errs = string_field ~required:true ~max:254 l "email" errs in
    let errs = match email with
      | Some e when not (valid_email e) -> ("email", "is not a valid email address") :: errs
      | _ -> errs in
    let message, errs = string_field ~required:false ~max:2000 l "message" errs in
    finish errs (fun () ->
      { na_name = Option.get name; na_email = String.lowercase_ascii (Option.get email);
        na_message = Option.get message })

let validate_pet body : (new_pet, errors) result =
  match parse_object body with
  | Error e -> Error e
  | Ok l ->
    let name, errs = string_field ~required:true ~max:60 l "name" [] in
    let species, errs = string_field ~required:true ~max:30 l "species" errs in
    let species = Option.map String.lowercase_ascii species in
    let errs = match species with
      | Some s when not (valid_species s) -> ("species", "must be a word such as dog, cat or rabbit") :: errs
      | _ -> errs in
    let breed, errs = string_field ~required:false ~max:60 l "breed" errs in
    let age, errs = match field l "age" with
      | `Missing -> (None, ("age", "is required") :: errs)
      | `Ok (`Int a) when a >= 0 && a <= 40 -> (Some a, errs)
      | `Ok (`Int _) -> (None, ("age", "must be between 0 and 40") :: errs)
      | `Ok _ | `Wrong_type -> (None, ("age", "must be an integer") :: errs) in
    let description, errs = string_field ~required:false ~max:2000 l "description" errs in
    finish errs (fun () ->
      { np_name = Option.get name; np_species = Option.get species; np_breed = Option.get breed;
        np_age = Option.get age; np_description = Option.get description })
