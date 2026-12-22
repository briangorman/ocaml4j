(* Polymorphic folds over float arrays. ocamljc reads an element used as a float as a double
   (infer_floats, Rt.agetd) and keeps a float accumulator in a double; every storage of a float
   array, checked reads, maxima, GADT-refined elements, exceptions and accumulators that escape
   must behave as natively. *)

let fold_array f acc a =
  let r = ref acc in
  for i = 0 to Array.length a - 1 do r := f !r a.(i) done;
  !r

let fold_checked f acc a n =
  let r = ref acc in
  for i = 0 to n - 1 do r := f !r a.(i) done;
  !r

let max_by a =
  let best = ref neg_infinity in
  for i = 0 to Array.length a - 1 do
    let x = a.(i) in
    if x > !best then best := x
  done;
  !best

type point = { x : float; y : float }

type _ kind = F : float kind | I : int kind

let sum_kind : type a. a kind -> a array -> float =
 fun k a ->
  let r = ref 0. in
  for i = 0 to Array.length a - 1 do
    let v = a.(i) in
    match k with F -> r := !r +. v | I -> r := !r +. float_of_int v
  done;
  !r

let show x = Printf.sprintf "%h" x

let () =
  let sum = fold_array (fun acc x -> acc +. x) 0. in
  print_endline (String.concat " " (List.map show
    [ sum [| 1.5; 2.25; -0.125 |];
      sum (Array.make 1000 0.1);
      sum (Array.init 100 (fun i -> float_of_int i /. 3.));
      sum (Array.of_list [ nan; 1. ]);
      sum [||];
      sum (Obj.magic { x = 1.25; y = 3.5 } : float array);
      sum (Array.sub (Array.append [| 1e300 |] [| 1e300; -1e300 |]) 0 3);
      fold_array (fun acc x -> acc *. x) 1. [| 2.; 0.5; infinity |];
      max_by [| 3.; -1.; 7.5; 7.25 |];
      max_by [||];
      sum_kind F [| 0.5; 0.25 |];
      sum_kind I [| 1; 2; 3 |] ]));
  (* a checked read out of bounds, after some of the sum *)
  (try ignore (fold_checked (fun acc x -> acc +. x) 0. [| 1.; 2. |] 3)
   with Invalid_argument m -> print_endline m);
  (* an exception from the callback leaves the accumulator as it was *)
  let seen = ref 0. in
  (try
     ignore (fold_array (fun acc x -> if x < 0. then raise Exit; seen := acc +. x; acc +. x) 0. [| 1.; 2.; -1.; 4. |])
   with Exit -> Printf.printf "exit %s\n" (show !seen));
  (* an accumulator that also goes where a value is expected *)
  let kept = ref [] in
  let total = fold_array (fun acc x -> kept := acc :: !kept; acc +. x) 0. [| 1.; 2.; 3. |] in
  Printf.printf "%s %s\n" (show total) (String.concat "," (List.map show !kept));
  (* a polymorphic fold used for floats and for strings *)
  Printf.printf "%s %s\n" (fold_array ( ^ ) "" [| "a"; "b" |]) (show (fold_array ( +. ) 0.5 [| 0.25 |]))
