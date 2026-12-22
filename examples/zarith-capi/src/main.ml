(* Arbitrary-precision arithmetic in an opam package whose stubs are C.
   Z values are native custom blocks: they cross the bridge without copying. *)

let () =
  let factorial n = List.fold_left (fun acc i -> Z.mul acc (Z.of_int i)) Z.one (List.init n (fun i -> i + 1)) in
  let f = factorial 100 in
  Printf.printf "100! has %d digits\n" (String.length (Z.to_string f));
  let sum = List.fold_left Z.add Z.zero (List.init 1000 (fun i -> Z.of_int (i * i))) in
  Printf.printf "sum of squares 0..999 = %s\n" (Z.to_string sum);
  let q = Q.make (Z.of_int 22) (Z.of_int 7) in
  Printf.printf "22/7 = %s\n" (Q.to_string q);
  Printf.printf "2^100 / 3 = %s (remainder %s)\n"
    (Z.to_string (Z.div (Z.pow (Z.of_int 2) 100) (Z.of_int 3)))
    (Z.to_string (Z.rem (Z.pow (Z.of_int 2) 100) (Z.of_int 3)));
  Printf.printf "1000000007 is prime: %b\n" (Z.probab_prime (Z.of_string "1000000007") 25 > 0);
  (* Marshal uses the custom block's own serialize/deserialize operations *)
  let back : Z.t = Marshal.from_string (Marshal.to_string f []) 0 in
  Printf.printf "marshal round trip: %b\n" (Z.equal back f)
