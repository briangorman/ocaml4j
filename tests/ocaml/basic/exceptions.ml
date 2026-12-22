exception My_error of string * int
exception Simple

let risky n =
  if n = 0 then raise Simple
  else if n = 1 then raise (My_error ("one", 1))
  else if n = 2 then failwith "two"
  else if n = 3 then invalid_arg "three"
  else if n = 4 then raise Not_found
  else if n = 5 then 1 / 0
  else if n = 6 then [| 1 |].(5)
  else n

let () =
  for i = 0 to 7 do
    let r =
      try string_of_int (risky i) with
      | Simple -> "Simple"
      | My_error (s, k) -> Printf.sprintf "My_error(%s,%d)" s k
      | Failure m -> "Failure " ^ m
      | Invalid_argument m -> "Invalid_argument " ^ m
      | Not_found -> "Not_found"
      | Division_by_zero -> "Division_by_zero"
    in
    print_endline r
  done;
  let nested () =
    try (try raise Simple with Not_found -> "inner") with Simple -> "outer"
  in
  print_endline (nested ());
  let r = ref 0 in
  (try
     Fun.protect ~finally:(fun () -> incr r) (fun () -> raise Simple)
   with Simple -> ());
  Printf.printf "finally ran %d\n" !r;
  print_endline (Printexc.to_string (My_error ("x", 42)));
  print_endline (Printexc.to_string (Failure "boom"))
