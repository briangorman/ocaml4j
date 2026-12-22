(* ocamlc-flags: -I +unix unix.cma *)
(* in_channel_length / out_channel_length: C seeks to the end and back to the channel offset, without flushing. *)
let file = Filename.temp_file "ocamlj" ".txt"
let () =
  let oc = open_out_bin file in
  output_string oc "hello";
  Printf.printf "unflushed out length %d\n" (out_channel_length oc);
  flush oc;
  Printf.printf "flushed out length %d\n" (out_channel_length oc);
  output_string oc " world"; close_out oc;
  let ic = open_in_bin file in
  Printf.printf "first %c\n" (input_char ic);
  ignore (Unix.lseek (Unix.descr_of_in_channel ic) 0 Unix.SEEK_END);
  Printf.printf "in length %d\n" (in_channel_length ic);
  Printf.printf "rest %S\n" (really_input_string ic 4);
  let r, _ = Unix.pipe () in
  (try ignore (in_channel_length (Unix.in_channel_of_descr r)) with Sys_error m -> print_endline ("pipe: " ^ m))
let () = Sys.remove file
