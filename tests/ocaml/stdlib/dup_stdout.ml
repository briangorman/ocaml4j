(* ocamlc-flags: -I +unix unix.cma *)
(* Unix.dup / dup2 onto stdout redirect what the program prints, then restore it. *)
let file = Filename.temp_file "ocamlj" ".txt"
let () =
  let f = Unix.openfile file [ Unix.O_WRONLY; Unix.O_CREAT; Unix.O_TRUNC ] 0o644 in
  let saved = Unix.dup Unix.stdout in
  Unix.dup2 f Unix.stdout;
  print_endline "into the file (print_endline)";
  ignore (Unix.write_substring Unix.stdout "into the file (Unix.write)\n" 0 27);
  flush stdout;
  Unix.dup2 saved Unix.stdout;
  Unix.close saved; Unix.close f;
  print_endline "back on stdout";
  print_string (In_channel.with_open_text file In_channel.input_all)
let () = Sys.remove file
