let () =
  let open Num in
  let f = List.fold_left ( */ ) (Int 1) (List.init 25 (fun i -> Int (i + 1))) in
  print_endline (string_of_num f);
  print_endline (string_of_num (Int 22 // Int 7 +/ Int 1));
  print_endline (Big_int.string_of_big_int (Big_int.power_int_positive_int 2 100))
