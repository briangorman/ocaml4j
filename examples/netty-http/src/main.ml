(* ocamlj run [PORT]   (default 8080) *)
let () =
  let port = if Array.length Sys.argv > 1 then int_of_string Sys.argv.(1) else 8080 in
  let server = Http_server.start ~port () in
  Printf.printf "listening on http://localhost:%d/  (try /hello/you, /fib/30, /stats)\n%!" server.Http_server.port;
  Http_server.wait server
