(* ocamlc-flags: -I +unix unix.cma *)
let () =
  let dir = Filename.concat (Filename.get_temp_dir_name ()) (Printf.sprintf "ocamlj-unix-%d" (Unix.getpid ())) in
  Unix.mkdir dir 0o755;
  let file = Filename.concat dir "data.txt" in
  (* files through Unix descriptors *)
  let fd = Unix.openfile file [Unix.O_WRONLY; Unix.O_CREAT; Unix.O_TRUNC] 0o644 in
  let msg = Bytes.of_string "hello unix\nsecond line\n" in
  Printf.printf "wrote %d\n" (Unix.write fd msg 0 (Bytes.length msg));
  Unix.close fd;
  let st = Unix.stat file in
  Printf.printf "size=%d kind=%s perm=%o\n" st.Unix.st_size
    (match st.Unix.st_kind with Unix.S_REG -> "reg" | _ -> "other") st.Unix.st_perm;
  (* the same file through a Stdlib channel made from a Unix descriptor *)
  let ic = Unix.in_channel_of_descr (Unix.openfile file [Unix.O_RDONLY] 0) in
  Printf.printf "line: %s\n" (input_line ic);
  close_in ic;
  (* stdlib and Unix agree on descriptors and the working directory *)
  let oc = open_out (Filename.concat dir "b.txt") in
  output_string oc "x";
  close_out oc;
  let entries = List.sort compare (Array.to_list (Sys.readdir dir)) in
  Printf.printf "entries: %s\n" (String.concat "," entries);
  Unix.chdir dir;
  Printf.printf "after chdir, exists b.txt: %b\n" (Sys.file_exists "b.txt");
  (* errors *)
  (try ignore (Unix.openfile "/nonexistent/x" [Unix.O_RDONLY] 0)
   with Unix.Unix_error (e, fn, arg) -> Printf.printf "error: %s %s %s\n" (Unix.error_message e) fn arg);
  (* pipes and a child process *)
  let r, w = Unix.pipe () in
  let pid = Unix.create_process "/bin/echo" [| "echo"; "from child" |] Unix.stdin w Unix.stderr in
  Unix.close w;
  let ic = Unix.in_channel_of_descr r in
  Printf.printf "child said: %s\n" (input_line ic);
  (match Unix.waitpid [] pid with
   | _, Unix.WEXITED c -> Printf.printf "child exit %d\n" c
   | _ -> print_endline "child: other");
  (* time *)
  let tm = Unix.gmtime 86400.5 in
  Printf.printf "gmtime: %d-%02d-%02d %d\n" (tm.Unix.tm_year + 1900) (tm.Unix.tm_mon + 1) tm.Unix.tm_mday tm.Unix.tm_wday;
  let t, _ = Unix.mktime { tm with Unix.tm_hour = 0 } in
  Printf.printf "mktime positive: %b\n" (t > 0.);
  (* sockets: a TCP echo on localhost *)
  let srv = Unix.socket Unix.PF_INET Unix.SOCK_STREAM 0 in
  Unix.setsockopt srv Unix.SO_REUSEADDR true;
  Unix.bind srv (Unix.ADDR_INET (Unix.inet_addr_loopback, 0));
  Unix.listen srv 1;
  let port = match Unix.getsockname srv with Unix.ADDR_INET (_, p) -> p | _ -> 0 in
  let cli = Unix.socket Unix.PF_INET Unix.SOCK_STREAM 0 in
  Unix.connect cli (Unix.ADDR_INET (Unix.inet_addr_loopback, port));
  let conn, _ = Unix.accept srv in
  ignore (Unix.send cli (Bytes.of_string "ping") 0 4 []);
  let buf = Bytes.create 16 in
  let n = Unix.recv conn buf 0 16 [] in
  Printf.printf "server got: %s\n" (Bytes.sub_string buf 0 n);
  let rd, _, _ = Unix.select [conn] [] [] 0.1 in
  Printf.printf "select readable: %d\n" (List.length rd);
  List.iter Unix.close [cli; conn; srv];
  Printf.printf "inet: %s\n" (Unix.string_of_inet_addr (Unix.inet_addr_of_string "10.1.2.3"));
  Sys.remove "b.txt"; Unix.unlink file; Unix.chdir "/"; Unix.rmdir dir;
  print_endline "done"
