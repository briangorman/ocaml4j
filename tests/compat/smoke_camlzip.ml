let () =
  let text = String.concat "\n" (List.init 200 (fun i -> Printf.sprintf "line %d: the quick brown fox" i)) in
  let compressed = Bytes.create (String.length text + 100) in
  (* raw zlib stream through the stubs *)
  let zs = Zlib.deflate_init 9 true in
  let _, used_in, used_out = Zlib.deflate_string zs text 0 (String.length text) compressed 0 (Bytes.length compressed) Zlib.Z_FINISH in
  Zlib.deflate_end zs;
  Printf.printf "in %d -> out %d (consumed %d)\n" (String.length text) used_out used_in;
  let out = Bytes.create (String.length text) in
  let zi = Zlib.inflate_init true in
  let _, _, n = Zlib.inflate zi compressed 0 used_out out 0 (Bytes.length out) Zlib.Z_SYNC_FLUSH in
  Zlib.inflate_end zi;
  Printf.printf "round trip %b (%d bytes)\n" (Bytes.sub_string out 0 n = text) n;
  Printf.printf "crc %ld\n" (Zlib.update_crc_string 0l text 0 (String.length text));
  (* gzip files go through channels *)
  let file = Filename.temp_file "smoke" ".gz" in
  let oc = Gzip.open_out file in
  Gzip.output_substring oc text 0 (String.length text);
  Gzip.close_out oc;
  let ic = Gzip.open_in file in
  let buf = Bytes.create 64 in
  let n = Gzip.input ic buf 0 64 in
  Gzip.close_in ic;
  Sys.remove file;
  print_endline (Bytes.sub_string buf 0 n)
