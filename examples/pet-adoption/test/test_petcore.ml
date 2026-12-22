(* Unit tests without a database or a server: validation, JSON codecs, query strings, and
   the router against an in-memory store. *)
open Petcore
open Model

let failures = ref 0
let check name cond = if not cond then (incr failures; Printf.printf "FAILED: %s\n%!" name)

let fields = function Ok _ -> [] | Error errs -> List.map fst errs

(* ---- validation ---- *)
let () =
  (match validate_application {|{"applicant_name":"  Ada Lovelace ","email":"Ada@Example.org","message":"hi"}|} with
   | Ok na ->
     check "name trimmed" (na.na_name = "Ada Lovelace");
     check "email lowercased" (na.na_email = "ada@example.org");
     check "message" (na.na_message = "hi")
   | Error _ -> check "valid application accepted" false);
  (match validate_application {|{"applicant_name":"Ada","email":"ada@example.org"}|} with
   | Ok na -> check "message optional" (na.na_message = "")
   | Error _ -> check "message optional" false);
  check "missing everything" (fields (validate_application "{}") = [ "applicant_name"; "email" ]);
  check "not JSON" (fields (validate_application "{oops") = [ "body" ]);
  check "not an object" (fields (validate_application "[1,2]") = [ "body" ]);
  check "empty name" (fields (validate_application {|{"applicant_name":"   ","email":"a@b.co"}|}) = [ "applicant_name" ]);
  check "wrong types" (fields (validate_application {|{"applicant_name":3,"email":true,"message":[]}|})
                       = [ "applicant_name"; "email"; "message" ]);
  check "null is missing" (fields (validate_application {|{"applicant_name":null,"email":"a@b.co"}|}) = [ "applicant_name" ]);
  check "long message" (fields (validate_application
    (Printf.sprintf {|{"applicant_name":"A","email":"a@b.co","message":"%s"}|} (String.make 2001 'x'))) = [ "message" ]);
  (* 100 two-byte characters are 100 characters, not 200 *)
  check "utf-8 length" (fields (validate_application
    (Printf.sprintf {|{"applicant_name":"%s","email":"a@b.co"}|} (String.concat "" (List.init 100 (fun _ -> "é"))))) = []);
  check "control chars" (fields (validate_application {|{"applicant_name":"A\u0007","email":"a@b.co"}|}) = [ "applicant_name" ]);
  List.iter (fun e -> check ("bad email " ^ e) (not (valid_email e)))
    [ "plain"; "a@b"; "@b.co"; "a@.co"; "a@b."; "a b@c.co"; "a@b@c.co"; "" ];
  List.iter (fun e -> check ("good email " ^ e) (valid_email e)) [ "a@b.co"; "first.last+tag@sub.example.org" ];
  (match validate_pet {|{"name":"Rex","species":"Dog","age":4}|} with
   | Ok np -> check "pet defaults" (np.np_species = "dog" && np.np_breed = "" && np.np_description = "" && np.np_age = 4)
   | Error _ -> check "valid pet accepted" false);
  check "pet errors" (fields (validate_pet {|{"name":"","species":"big dog","age":41}|}) = [ "name"; "species"; "age" ]);
  check "pet age type" (fields (validate_pet {|{"name":"Rex","species":"dog","age":"4"}|}) = [ "age" ]);
  check "pet age missing" (fields (validate_pet {|{"name":"Rex","species":"dog"}|}) = [ "age" ]);
  check "errors JSON" (Yojson.Safe.to_string (json_of_errors [ "email", "is required" ])
                       = {|{"error":"validation failed","details":[{"field":"email","message":"is required"}]}|})

(* ---- codecs ---- *)
let rex = { id = 7; name = "Rex"; species = "dog"; breed = "Lab \"mix\""; age = 4; description = "Good boy\n"; status = Available }
let app = { app_id = 3; pet_id = 7; applicant_name = "Zoë"; email = "z@x.io"; message = "";
            created_at = "2026-12-03T10:00:00Z"; app_status = Pending }

let () =
  check "pet JSON" (Yojson.Safe.to_string (json_of_pet rex)
    = {|{"id":7,"name":"Rex","species":"dog","breed":"Lab \"mix\"","age":4,"description":"Good boy\n","status":"available"}|});
  check "pet round trip" (pet_of_json (Yojson.Safe.from_string (Yojson.Safe.to_string (json_of_pet rex))) = Some rex);
  check "application round trip"
    (application_of_json (Yojson.Safe.from_string (Yojson.Safe.to_string (json_of_application app))) = Some app);
  check "bad status" (pet_of_json (`Assoc [ "id", `Int 1; "status", `String "lost" ]) = None);
  check "statuses" (List.for_all (fun s -> pet_status_of_string (string_of_pet_status s) = Some s) [ Available; Adopted ]
                    && List.for_all (fun s -> app_status_of_string (string_of_app_status s) = Some s)
                         [ Pending; Approved; Rejected ])

(* ---- query strings ---- *)
let () =
  check "percent" (Router.percent_decode "a%20b+c%2Fd" = "a b c/d");
  check "bad percent kept" (Router.percent_decode "100%" = "100%" && Router.percent_decode "%zz%4" = "%zz%4");
  check "utf-8 percent" (Router.percent_decode "Zo%C3%AB" = "Zoë");
  check "split" (Router.split_uri "/api/pets?species=dog&status=&x" = ([ "api"; "pets" ], [ "species", "dog"; "status", ""; "x", "" ]));
  check "trailing slash" (fst (Router.split_uri "/api/pets/") = [ "api"; "pets" ]);
  check "ids" (Router.id_of "12" = Some 12 && Router.id_of "0" = None && Router.id_of "-1" = None
               && Router.id_of "012" = None && Router.id_of "1x" = None && Router.id_of "99999999999999999999" = None)

(* ---- router against an in-memory store ---- *)
let memory_store () : Router.store =
  let pets = ref [ rex; { rex with id = 8; name = "Tom"; species = "cat"; status = Adopted } ] in
  let apps = ref [] in
  let next = ref 100 in
  let fresh () = incr next; !next in
  let set_pet id st = pets := List.map (fun p -> if p.id = id then { p with status = st } else p) !pets in
  { list_pets = (fun ~species ~status ->
        List.filter (fun p -> Option.fold ~none:true ~some:(( = ) p.species) species
                              && Option.fold ~none:true ~some:(( = ) p.status) status) !pets);
    get_pet = (fun id -> List.find_opt (fun p -> p.id = id) !pets);
    create_pet = (fun np ->
        let p = { id = fresh (); name = np.np_name; species = np.np_species; breed = np.np_breed; age = np.np_age;
                  description = np.np_description; status = Available } in
        pets := !pets @ [ p ]; p);
    list_applications = (fun id ->
        if List.exists (fun p -> p.id = id) !pets then Some (List.filter (fun a -> a.pet_id = id) !apps) else None);
    create_application = (fun id na ->
        match List.find_opt (fun p -> p.id = id) !pets with
        | None -> Error `No_pet
        | Some { status = Adopted; _ } -> Error `Pet_adopted
        | Some _ ->
          let a = { app with app_id = fresh (); pet_id = id; applicant_name = na.na_name; email = na.na_email;
                             message = na.na_message } in
          apps := !apps @ [ a ]; Ok a);
    approve = (fun id ->
        match List.find_opt (fun a -> a.app_id = id) !apps with
        | None -> Error `No_application
        | Some a when a.app_status <> Pending -> Error `Not_pending
        | Some a ->
          apps := List.map (fun b ->
              if b.app_id = id then { b with app_status = Approved }
              else if b.pet_id = a.pet_id && b.app_status = Pending then { b with app_status = Rejected } else b) !apps;
          set_pet a.pet_id Adopted;
          Ok { a with app_status = Approved }) }

let () =
  let store = memory_store () in
  let req ?(body = "") meth uri =
    let r = Router.handle ~log:ignore store ~meth ~uri ~body in
    (r.status, (try Yojson.Safe.from_string r.body with _ -> `String r.body)) in
  let member k = function `Assoc l -> List.assoc_opt k l | _ -> None in
  let length = function `List l -> List.length l | _ -> -1 in
  check "index" (let r = Router.handle store ~meth:"GET" ~uri:"/" ~body:"" in
                 r.status = 200 && String.length r.body > 100 && String.sub r.body 0 15 = "<!DOCTYPE html>");
  check "list all" (snd (req "GET" "/api/pets") |> length = 2);
  check "list species" (snd (req "GET" "/api/pets?species=Cat") |> length = 1);
  check "list status" (snd (req "GET" "/api/pets?status=available") |> length = 1);
  check "list bad status" (fst (req "GET" "/api/pets?status=lost") = 400);
  check "get" (req "GET" "/api/pets/7" = (200, json_of_pet rex));
  check "get missing" (fst (req "GET" "/api/pets/999") = 404);
  check "get bad id" (fst (req "GET" "/api/pets/abc") = 404);
  check "405" (fst (req "DELETE" "/api/pets/7") = 405);
  check "404" (fst (req "GET" "/nope") = 404);
  let s, p = req ~body:{|{"name":"Kiwi","species":"bird","age":1}|} "POST" "/api/pets" in
  check "create pet" (s = 201 && member "name" p = Some (`String "Kiwi"));
  let s, e = req ~body:{|{"name":"Kiwi"}|} "POST" "/api/pets" in
  check "create pet invalid" (s = 400 && member "error" e = Some (`String "validation failed"));
  let s, e = req ~body:{|{"applicant_name":"Ada","email":"nope"}|} "POST" "/api/pets/7/applications" in
  check "apply invalid" (s = 400 && (match member "details" e with Some (`List [ d ]) -> member "field" d = Some (`String "email") | _ -> false));
  check "apply missing pet" (fst (req ~body:{|{"applicant_name":"Ada","email":"a@b.co"}|} "POST" "/api/pets/999/applications") = 404);
  check "apply adopted pet" (fst (req ~body:{|{"applicant_name":"Ada","email":"a@b.co"}|} "POST" "/api/pets/8/applications") = 409);
  let s, a1 = req ~body:{|{"applicant_name":"Ada","email":"a@b.co"}|} "POST" "/api/pets/7/applications" in
  check "apply" (s = 201 && member "status" a1 = Some (`String "pending"));
  let _, a2 = req ~body:{|{"applicant_name":"Bob","email":"b@b.co"}|} "POST" "/api/pets/7/applications" in
  check "applications" (snd (req "GET" "/api/pets/7/applications") |> length = 2);
  check "applications missing pet" (fst (req "GET" "/api/pets/999/applications") = 404);
  let id j = match member "id" j with Some (`Int n) -> n | _ -> -1 in
  let s, ok = req "POST" (Printf.sprintf "/api/applications/%d/approve" (id a1)) in
  check "approve" (s = 200 && member "status" ok = Some (`String "approved"));
  check "pet adopted" (member "status" (snd (req "GET" "/api/pets/7")) = Some (`String "adopted"));
  check "approve again" (fst (req "POST" (Printf.sprintf "/api/applications/%d/approve" (id a1))) = 409);
  check "other rejected" (fst (req "POST" (Printf.sprintf "/api/applications/%d/approve" (id a2))) = 409);
  check "approve missing" (fst (req "POST" "/api/applications/5555/approve") = 404);
  (* a handler that raises becomes a 500 with a JSON body, and the message is logged *)
  let logged = ref "" in
  let broken = { store with get_pet = (fun _ -> failwith "db down") } in
  let r = Router.handle ~log:(fun m -> logged := m) broken ~meth:"GET" ~uri:"/api/pets/7" ~body:"" in
  check "500" (r.status = 500 && r.body = {|{"error":"internal error"}|} && !logged <> "")

let () =
  if !failures > 0 then (Printf.printf "%d failures\n" !failures; exit 1);
  print_endline "test_petcore: ok"
