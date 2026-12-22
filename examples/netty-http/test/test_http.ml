(* Starts the server on a free port and talks to it with java.net.http.HttpClient,
   including concurrent requests from Java threads. Typed bindings throughout. *)
open Java.Util.Concurrent

let failures = ref 0
let check name cond = if not cond then (incr failures; Printf.printf "FAILED: %s\n%!" name)

let client = [%jvm Java.Net.Http.HttpClient.newHttpClient ()]

let request ?body port path =
  let uri = Java.Net.URI.create (Printf.sprintf "http://127.0.0.1:%d%s" port path) in
  let b = [%jvm Java.Net.Http.HttpRequest.newBuilder_URI uri] in
  let b = match body with
    | None -> b
    | Some body -> (b : Java.Net.Http.HttpRequest.Builder.t)#!post [%jvm Java.Net.Http.HttpRequest.BodyPublishers.ofString (body : string)] in
  let resp = client#!send ((b : Java.Net.Http.HttpRequest.Builder.t)#!build ()) [%jvm Java.Net.Http.HttpResponse.BodyHandlers.ofString ()] in
  (resp#!statusCode (), ((resp#!body ()) : Java.Lang.String.t)#!toString ())

let () =
  let server = Http_server.start () in
  let port = server.Http_server.port in
  check "root" (request port "/" = (200, "OCaml on Netty\n"));
  check "hello" (request port "/hello/jvm" = (200, {|{"greeting":"hello jvm"}|}));
  check "fib" (request port "/fib/25" = (200, {|{"n":25,"fib":75025}|}));
  check "fib bad" (fst (request port "/fib/x") = 400);
  check "404" (fst (request port "/nope") = 404);
  check "post" (request ~body:{|{"text":"first"}|} port "/notes" = (201, {|{"count":1}|}));
  check "post bad" (fst (request ~body:"{" port "/notes") = 400);
  (* 16 Java threads posting concurrently; each task is a Callable implemented in OCaml *)
  let pool : Java.Util.Concurrent.ExecutorService.t = [%jvm Java.Util.Concurrent.Executors.newFixedThreadPool 16] in
  let futures = List.init 16 (fun k ->
    pool#!submit_Callable
      (Callable.implement ~call:(fun () ->
         [%jvm Java.Lang.Integer.valueOf (fst (request ~body:(Printf.sprintf {|{"text":"note %d"}|} k) port "/notes") : int)]) ())) in
  let codes = List.map (fun (f : Java.Lang.Integer.t Java.Util.Concurrent.Future.t) -> (f#!get () : Java.Lang.Integer.t)#!intValue ()) futures in
  pool#!shutdown ();
  check "concurrent posts" (List.for_all (( = ) 201) codes);
  (match Yojson.Safe.from_string (snd (request port "/notes")) with
   | `List l -> check "17 notes" (List.length l = 17)
   | _ -> check "notes list" false);
  let st = request port "/stats" in
  (* 7 single requests, 16 concurrent posts, GET /notes, and this one *)
  check (Printf.sprintf "stats (got %s)" (snd st)) (st = (200, {|{"hits":25}|}));
  Http_server.stop server;
  if !failures > 0 then exit 1;
  print_endline "test_http: ok"
