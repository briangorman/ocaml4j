(* Marshal output must be byte-identical to ocamlrun; Digest; Bigarray; Weak. *)
type t = { name : string; xs : int list; f : float; shared : string * string; big : int; i64 : int64 }
let () =
  let s = "shared!" in
  let v = { name = "rec"; xs = [1; 2; 300; 70000; -5; max_int; min_int]; f = 3.25;
            shared = (s, s); big = 1 lsl 40; i64 = 1234567890123L } in
  let m = Marshal.to_string v [] in
  print_endline (Digest.to_hex (Digest.string m));
  Printf.printf "size=%d data_size=%d\n" (String.length m) (Marshal.data_size (Bytes.of_string m) 0);
  let v' : t = Marshal.from_string m 0 in
  Printf.printf "roundtrip=%b shared=%b\n" (v = v') (fst v'.shared == snd v'.shared);
  let m2 = Marshal.to_string v [Marshal.No_sharing] in
  print_endline (Digest.to_hex (Digest.string m2));
  let fa = [| 1.5; 2.5; nan |] in
  print_endline (Digest.to_hex (Digest.string (Marshal.to_string (fa, 7l, 9n, Some [||]) [])));
  (try ignore (Marshal.to_string (fun x -> x) []) with Invalid_argument m -> print_endline m);
  print_endline (Digest.to_hex (Digest.string ""));
  print_endline (Digest.BLAKE256.to_hex (Digest.BLAKE256.string "abc"));
  print_endline (Digest.BLAKE512.to_hex (Digest.BLAKE512.string (String.make 300 'x')));
  let open Bigarray in
  let a = Array2.create float64 c_layout 3 4 in
  for i = 0 to 2 do for j = 0 to 3 do a.{i, j} <- float (i * 10 + j) done done;
  let row = Array2.slice_left a 1 in
  Printf.printf "row1 = %g %g %g %g\n" row.{0} row.{1} row.{2} row.{3};
  let f = Array1.of_array int16_signed fortran_layout [| 1; -2; 30000 |] in
  Printf.printf "fortran %d %d %d dim=%d\n" f.{1} f.{2} f.{3} (Array1.dim f);
  print_endline (Digest.to_hex (Digest.string (Marshal.to_string a [])));
  let z = Array2.create float64 c_layout 3 4 in
  Array2.fill z 0.0;
  Printf.printf "hash=%d cmp=%d\n" (Hashtbl.hash a) (compare a z);
  let r = Random.State.make [| 42 |] in
  Printf.printf "random %d %d %f\n" (Random.State.int r 1000) (Random.State.int r 1000) (Random.State.float r 1.0);
  let w = Weak.create 3 in
  Weak.set w 0 (Some 17);
  Printf.printf "weak int kept=%b\n" (Weak.get w 0 = Some 17);
  let ws = Weak.create 2 in
  Weak.set ws 1 (Some (String.make 3 'k'));
  Gc.full_major ();
  Printf.printf "weak string collected=%b\n" (Weak.get ws 1 = None)
