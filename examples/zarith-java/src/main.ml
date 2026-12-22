(* zarith on Java stubs: arbitrary precision with no C at all. *)
let () =
  let factorial n = List.fold_left (fun acc i -> Z.mul acc (Z.of_int i)) Z.one (List.init n (fun i -> i + 1)) in
  let f = factorial 100 in
  Printf.printf "100! has %d digits\n" (String.length (Z.to_string f));
  let sum = List.fold_left Z.add Z.zero (List.init 1000 (fun i -> Z.of_int (i * i))) in
  Printf.printf "sum of squares 0..999 = %s\n" (Z.to_string sum);
  let big = Z.of_string "123456789012345678901234567890" in
  Printf.printf "big / 7 = %s, big mod 7 = %s\n" (Z.to_string (Z.div big (Z.of_int 7))) (Z.to_string (Z.rem big (Z.of_int 7)));
  Printf.printf "compare: %d %d %b\n" (Z.compare big f) (Z.compare f big) (Z.equal big (Z.of_string "123456789012345678901234567890"));
  (* no Java stub was written for ml_z_probab_prime: the call raises Failure *)
  match Z.probab_prime big 25 with
  | n -> Printf.printf "probab_prime: %d\n" n
  | exception Failure m -> Printf.printf "probab_prime unavailable: %s\n" m
