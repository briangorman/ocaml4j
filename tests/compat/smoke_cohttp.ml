(* cohttp-lwt-unix: an HTTP/1.1 server and client over loopback TCP (conduit, lwt.unix). *)
open Lwt.Syntax
module Server = Cohttp_lwt_unix.Server
module Client = Cohttp_lwt_unix.Client

let free_port () =
  let s = Unix.socket Unix.PF_INET Unix.SOCK_STREAM 0 in
  Unix.bind s (Unix.ADDR_INET (Unix.inet_addr_loopback, 0));
  let port = match Unix.getsockname s with Unix.ADDR_INET (_, p) -> p | _ -> assert false in
  Unix.close s;
  port

let callback _conn req body =
  let* body = Cohttp_lwt.Body.to_string body in
  match Cohttp.Request.meth req, Uri.path (Cohttp.Request.uri req) with
  | `GET, "/hello" ->
      let name = Option.value ~default:"world" (Uri.get_query_param (Cohttp.Request.uri req) "name") in
      Server.respond_string ~status:`OK ~headers:(Cohttp.Header.of_list [ "x-smoke", "yes" ])
        ~body:(Printf.sprintf "hello %s" name) ()
  | `POST, "/echo" -> Server.respond_string ~status:`Created ~body:(String.uppercase_ascii body) ()
  | _ -> Server.respond_not_found ()

let () =
  let port = free_port () in
  let stop, stopper = Lwt.wait () in
  let server = Server.create ~stop ~mode:(`TCP (`Port port)) (Server.make ~callback ()) in
  let base = Printf.sprintf "http://127.0.0.1:%d" port in
  let show (resp, body) =
    let* body = Cohttp_lwt.Body.to_string body in
    Printf.printf "%s %s%s\n" (Cohttp.Code.string_of_status (Cohttp.Response.status resp)) body
      (match Cohttp.Header.get (Cohttp.Response.headers resp) "x-smoke" with Some v -> " (x-smoke: " ^ v ^ ")" | None -> "");
    Lwt.return_unit
  in
  let client =
    let* () = Lwt_unix.sleep 0.2 in
    let* () = Client.get (Uri.of_string (base ^ "/hello?name=ocamlj")) |> fun p -> Lwt.bind p show in
    let* () = Client.post ~body:(Cohttp_lwt.Body.of_string "post body") (Uri.of_string (base ^ "/echo")) |> fun p -> Lwt.bind p show in
    let* () = Client.get (Uri.of_string (base ^ "/missing")) |> fun p -> Lwt.bind p show in
    let* rs = Lwt_list.map_p (fun i -> Client.get (Uri.of_string (Printf.sprintf "%s/hello?name=%d" base i)) |> fun p -> Lwt.bind p (fun (_, b) -> Cohttp_lwt.Body.to_string b)) [ 1; 2; 3; 4 ] in
    print_endline (String.concat ", " rs);
    Lwt.wakeup stopper ();
    Lwt.return_unit
  in
  Lwt_main.run (Lwt.join [ server; client ])
