(* 63-bit wrap-around in chains of arithmetic, which ocamljc wraps once per chain (unwrap63),
   and division by constants, which it does without the zero check. *)
let o = Sys.opaque_identity
let () =
  let m = o max_int and n = o min_int in
  Printf.printf "%d %d %d\n" (m + 1) (n - 1) (m + m + m);
  Printf.printf "%d %d\n" ((m + 1) * 3 + 7) (((m * 5) - (n * 3)) + 11);
  Printf.printf "%d %d\n" (- (n)) (- (m + 2));
  (* a wrapped value then divided, compared, shifted right, converted *)
  Printf.printf "%d %d\n" ((m + 5) / 2) ((m * 3) / 7);
  Printf.printf "%b %b\n" (m + 1 < 0) (m * 2 + 2 = 0);
  Printf.printf "%d %d\n" ((m + 1) asr 3) ((m + 1) lsr 3);
  Printf.printf "%.1f\n" (float_of_int (m + m));
  Printf.printf "%d %d %d\n" (n / o (-1)) (n / (-1)) (n mod (-1));
  Printf.printf "%d %d %d %d\n" ((m + 3) mod 10) (n / 3) (n mod 7) (- 17 / 4);
  (* stored and boxed after a chain *)
  let a = [| m + 1; m * 4 + 3; n - 5 |] in
  Array.iter (Printf.printf "%d ") a;
  let l = List.map (fun x -> (x * 3) + max_int) [ 1; 2; 3 ] in
  List.iter (Printf.printf "%d ") l;
  print_newline ();
  let i = o 123456789 and j = o 987654321 in
  Printf.printf "%d\n" (((i + j) * (i + j + 1) * (i + j + 2)) / 2 + i + 1);
  let half_product a b = ((a + b) * (a + b + 1)) / 2 in
  Printf.printf "%d %d %d %d\n"
    (half_product i j) (half_product m n) (half_product m 3) (half_product n n);
  Printf.printf "%d\n" ((o (-3) * o 3) / 2)
