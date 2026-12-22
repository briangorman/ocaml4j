let () =
  let check name ok = Printf.printf "%s: %s\n" name (if ok then "ok" else "FAILED"); if not ok then exit 1 in
  check "factorial" (Z.equal (List.fold_left Z.mul Z.one (List.init 20 (fun i -> Z.of_int (i + 1))))
                       (Z.of_string "2432902008176640000"));
  check "division" (Z.equal (Z.div (Z.of_int 100) (Z.of_int 7)) (Z.of_int 14));
  check "gcd" (Z.equal (Z.gcd (Z.of_int 48) (Z.of_int 18)) (Z.of_int 6));
  check "compare with immediate" (Z.compare (Z.of_int 3) (Z.of_int 5) < 0);
  check "q" (Q.equal (Q.of_string "22/7") (Q.make (Z.of_int 22) (Z.of_int 7)));
  let x = Z.pow (Z.of_int 2) 1000 in
  check "marshal" (Z.equal (Marshal.from_string (Marshal.to_string x []) 0) x);
  check "hash" (Hashtbl.hash x = Hashtbl.hash (Z.pow (Z.of_int 2) 1000));
  (try ignore (Z.div x Z.zero); check "division by zero" false
   with Division_by_zero -> check "division by zero" true)
