let add3 a b c = a + b + c
let apply f x = f x
let compose f g x = f (g x)
let () =
  let add1 = add3 1 in
  let add12 = add1 2 in
  Printf.printf "%d %d %d\n" (add12 3) (add1 10 20) (add3 4 5 6);
  let f = compose (fun x -> x * 2) (add3 1 1) in
  Printf.printf "%d\n" (f 5);
  let pairs = List.map (fun x -> (x, add3 x x x)) [1; 2; 3] in
  List.iter (fun (a, b) -> Printf.printf "(%d,%d) " a b) pairs;
  print_newline ();
  (* over-application: a function returning a function *)
  let mk n = fun a -> fun b -> n + a + b in
  Printf.printf "%d\n" (mk 1 2 3);
  Printf.printf "%d\n" (apply (apply add3 1 2) 3);
  let k = List.fold_left (fun acc f -> f acc) 0 [add3 1 2; ( * ) 3; (fun x -> x - 1)] in
  Printf.printf "%d\n" k
