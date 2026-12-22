let () =
  let f = List.fold_left Z.mul Z.one (List.init 30 (fun i -> Z.of_int (i + 1))) in
  print_endline (Z.to_string f);
  let q = Q.make (Z.of_int 22) (Z.of_int 7) in
  Printf.printf "%s %s %b\n" (Q.to_string q) (Z.to_string (Z.pow (Z.of_int 3) 100)) (Z.probab_prime (Z.of_string "1000000007") 20 > 0);
  (* marshalling uses the C serialize/deserialize operations of zarith's custom blocks *)
  let s = Marshal.to_string [ f; Z.neg f; Z.zero ] [] in
  let back : Z.t list = Marshal.from_string s 0 in
  Printf.printf "%d %b %d\n" (String.length s) (back = [ f; Z.neg f; Z.zero ]) (Z.compare (List.hd back) f);
  Printf.printf "%d %d\n" (Hashtbl.hash f) (Hashtbl.hash (Z.of_int 42));
  (try ignore (Z.div f Z.zero) with Division_by_zero -> print_endline "Division_by_zero")
