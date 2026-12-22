(* Functions with int and float parameters and int results (ocamljc compiles them to methods with
   long/double parameters and a long result): exceptions raised through
   int-returning functions, a try inside one, deep mutual tail recursion between them, their use
   as closures and from the stdlib, float parameters, and ints at the edges of the range. *)
exception Found of int

let rec depth n = if n = 0 then raise (Found 42) else 1 + depth (n - 1)

let rec find_index p i = function
  | [] -> raise Not_found
  | x :: r -> if p x then i else find_index p (i + 1) r

let safe_div a b = try a / b with Division_by_zero -> min_int

let rec even n = if n = 0 then 1 else odd (n - 1)
and odd n = if n = 0 then 0 else even (n - 1)

let scale (k : float) (x : float) (n : int) = int_of_float (k *. x) + n

let edge n = if n > 0 then max_int - n + 1 else min_int + n

let () =
  (match depth 1000 with v -> Printf.printf "depth: %d\n" v | exception Found k -> Printf.printf "Found %d\n" k);
  Printf.printf "find_index: %d\n" (find_index (fun x -> x > 5) 0 [ 1; 3; 7; 9 ]);
  (match find_index (fun x -> x > 50) 0 [ 1; 3 ] with
   | i -> Printf.printf "unexpected %d\n" i
   | exception Not_found -> print_endline "Not_found");
  Printf.printf "safe_div: %d %d\n" (safe_div 7 2) (safe_div 1 0);
  Printf.printf "even 1_000_001: %d\n" (even 1_000_001);
  Printf.printf "closures: %s\n" (String.concat "," (List.map string_of_int (List.map (scale 1.5 2.0) [ 1; 2; 3 ])));
  let fs = [ depth; (fun n -> n) ] in
  List.iter
    (fun f -> match f 3 with v -> Printf.printf "closure %d\n" v | exception Found k -> Printf.printf "closure Found %d\n" k)
    fs;
  Printf.printf "edges: %d %d %d %d\n" (edge 1) (edge 0) (edge 5) (edge (-1));
  Printf.printf "fold: %d\n" (List.fold_left (fun a x -> a + edge x) 0 [ 1; 2 ])
