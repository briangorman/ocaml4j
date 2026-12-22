let () =
  let check name ok = Printf.printf "%s: %s\n" name (if ok then "ok" else "FAILED"); if not ok then exit 1 in
  check "factorial" (Z.equal (List.fold_left Z.mul Z.one (List.init 25 (fun i -> Z.of_int (i + 1))))
                       (Z.of_string "15511210043330985984000000"));
  check "small stays small" (Obj.is_int (Obj.repr (Z.add (Z.of_int 2) (Z.of_int 3))));
  check "normalised back to small" (Obj.is_int (Obj.repr (Z.sub (Z.pow (Z.of_int 2) 100) (Z.pow (Z.of_int 2) 100))));
  check "division" (Z.equal (Z.div (Z.of_string "1000000000000000000000") (Z.of_int 1000)) (Z.of_string "1000000000000000000"));
  check "negative" (Z.to_string (Z.neg (Z.pow (Z.of_int 10) 30)) = "-1" ^ String.make 30 '0');
  check "polymorphic compare" (compare (Z.pow (Z.of_int 2) 70) (Z.of_int 5) > 0);
  check "missing stub raises Failure"
    (match Z.probab_prime (Z.of_int 1000003) 10 with _ -> false | exception Failure _ -> true)
