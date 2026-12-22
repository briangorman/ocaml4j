let generic_set a i x = a.(i) <- x
let generic_get a i = a.(i)
let show a = Array.iter (fun b -> print_char (if b then '1' else '0')) a; print_newline ()
let () =
  let flags = Array.make 16 true in
  let alias = Sys.opaque_identity flags in
  generic_set alias 2 false;
  flags.(3) <- false;
  Array.fill flags 4 2 false;
  Array.blit flags 1 alias 3 8;
  show flags;
  let copy = Array.copy flags in
  let plain = [|false; true; false|] in
  Array.blit flags 0 plain 0 3;
  Array.blit plain 0 flags 9 3;
  show (Array.concat [plain; Array.sub copy 1 5; flags]);
  let decoded : bool array = Marshal.from_string (Marshal.to_string flags []) 0 in
  Printf.printf "%b %b %d\n" (flags = decoded) (Hashtbl.hash flags = Hashtbl.hash decoded)
    (compare flags decoded);
  decoded.(0) <- not (generic_get flags 0);
  show decoded;
  let ints = Array.make 5 1 in
  ints.(1) <- max_int;
  Printf.printf "%d %b\n" ints.(1) (Array.length (Array.make 0 true) = 0);
  List.iter (fun i -> try ignore flags.(i) with Invalid_argument _ -> print_endline "bounds")
    [-1; 16; 1 lsl 32];
  try ignore (Array.make (-1) true) with Invalid_argument _ -> print_endline "negative"
