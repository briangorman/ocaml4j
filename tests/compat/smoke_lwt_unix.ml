(* lwt.unix: its C stubs use otherlibs/unix's socket address helpers (getaddrinfo, bind, accept,
   sendto/recvfrom), its job threads, and Lwt_preemptive's systhreads. *)
open Lwt.Syntax

let show = function
  | Unix.ADDR_INET (a, _) -> Unix.string_of_inet_addr a
  | Unix.ADDR_UNIX p -> "unix:" ^ Filename.basename p

let tcp () =
  let* addrs = Lwt_unix.getaddrinfo "127.0.0.1" "0" [ Unix.AI_SOCKTYPE Unix.SOCK_STREAM ] in
  let addr = (List.hd addrs).Unix.ai_addr in
  Printf.printf "getaddrinfo: %s\n" (show addr);
  let server = Lwt_unix.socket Unix.PF_INET Unix.SOCK_STREAM 0 in
  Lwt_unix.setsockopt server Unix.SO_REUSEADDR true;
  let* () = Lwt_unix.bind server addr in
  Lwt_unix.listen server 1;
  let port = match Lwt_unix.getsockname server with Unix.ADDR_INET (_, p) -> p | _ -> assert false in
  let client = Lwt_unix.socket Unix.PF_INET Unix.SOCK_STREAM 0 in
  let* () = Lwt_unix.connect client (Unix.ADDR_INET (Unix.inet_addr_loopback, port))
  and* conn, peer = Lwt_unix.accept server in
  Printf.printf "accepted from %s\n" (show peer);
  let* _ = Lwt_unix.write_string client "hello over tcp" 0 14 in
  let buf = Bytes.create 64 in
  let* n = Lwt_unix.read conn buf 0 64 in
  Printf.printf "server read: %s\n" (Bytes.sub_string buf 0 n);
  let* () = Lwt_unix.close conn in
  let* () = Lwt_unix.close client in
  Lwt_unix.close server

let udp () =
  let a = Lwt_unix.socket Unix.PF_INET Unix.SOCK_DGRAM 0 in
  let b = Lwt_unix.socket Unix.PF_INET Unix.SOCK_DGRAM 0 in
  let* () = Lwt_unix.bind a (Unix.ADDR_INET (Unix.inet_addr_loopback, 0)) in
  let* () = Lwt_unix.bind b (Unix.ADDR_INET (Unix.inet_addr_loopback, 0)) in
  let* _ = Lwt_unix.sendto b (Bytes.of_string "datagram") 0 8 [] (Lwt_unix.getsockname a) in
  let buf = Bytes.create 64 in
  let* n, from = Lwt_unix.recvfrom a buf 0 64 [] in
  Printf.printf "udp %s from %s (sender port matches: %b)\n" (Bytes.sub_string buf 0 n) (show from)
    (from = Lwt_unix.getsockname b);
  let* () = Lwt_unix.close a in
  Lwt_unix.close b

let unix_socket () =
  let path = Filename.concat (Filename.get_temp_dir_name ())
      (Printf.sprintf "ocamlj-lwt-%d.sock" (Unix.getpid ())) in
  (try Unix.unlink path with Unix.Unix_error _ -> ());
  let s = Lwt_unix.socket Unix.PF_UNIX Unix.SOCK_STREAM 0 in
  let* () = Lwt_unix.bind s (Unix.ADDR_UNIX path) in
  Printf.printf "unix socket bound: %b\n" (Lwt_unix.getsockname s = Unix.ADDR_UNIX path);
  let* () = Lwt_unix.close s in
  Unix.unlink path;
  Lwt.return_unit

let ipv6 () =
  let* addrs = Lwt_unix.getaddrinfo "::1" "8080" [ Unix.AI_NUMERICHOST; Unix.AI_SOCKTYPE Unix.SOCK_STREAM ] in
  (match addrs with
   | { Unix.ai_addr = Unix.ADDR_INET (a, p); ai_family; _ } :: _ ->
       Printf.printf "ipv6: %s port %d (PF_INET6: %b)\n" (Unix.string_of_inet_addr a) p
         (ai_family = Unix.PF_INET6)
   | _ -> print_endline "ipv6: no address");
  Lwt.return_unit

let () =
  Lwt_main.run
    (let* () = tcp () in
     let* () = udp () in
     let* () = unix_socket () in
     let* () = ipv6 () in
     let* () = Lwt_unix.sleep 0.05 in
     let* sums = Lwt_list.map_p (fun n ->
         Lwt_preemptive.detach (fun n -> let s = ref 0 in for i = 1 to n do s := !s + i done; !s) n)
         [ 1000; 2000; 3000 ] in
     Printf.printf "preemptive: %s\n" (String.concat " " (List.map string_of_int sums));
     let* () = Lwt_unix.mkdir "ocamlj-lwt-dir" 0o755 in
     let* fd = Lwt_unix.openfile "ocamlj-lwt-dir/f" [ Unix.O_WRONLY; Unix.O_CREAT ] 0o644 in
     let* _ = Lwt_unix.write_string fd "x" 0 1 in
     let* () = Lwt_unix.close fd in
     let* st = Lwt_unix.stat "ocamlj-lwt-dir/f" in
     Printf.printf "file size: %d\n" st.Unix.st_size;
     let* () = Lwt_unix.unlink "ocamlj-lwt-dir/f" in
     Lwt_unix.rmdir "ocamlj-lwt-dir")
