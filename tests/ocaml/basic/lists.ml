let () =
  let l = List.init 20 (fun i -> i * i) in
  print_endline (String.concat "," (List.map string_of_int l));
  Printf.printf "sum=%d len=%d\n" (List.fold_left ( + ) 0 l) (List.length l);
  let evens = List.filter (fun x -> x mod 2 = 0) l in
  Printf.printf "evens=%s\n" (String.concat " " (List.map string_of_int evens));
  let sorted = List.sort compare [5; 3; 9; 1; 4; 1; 8] in
  List.iter (Printf.printf "%d ") sorted; print_newline ();
  let rev = List.rev sorted in
  Printf.printf "rev head=%d\n" (List.hd rev);
  let assoc = [("a", 1); ("b", 2); ("c", 3)] in
  Printf.printf "assoc b=%d mem z=%b\n" (List.assoc "b" assoc) (List.mem_assoc "z" assoc);
  let big = List.init 200_000 (fun i -> i) in
  Printf.printf "big sum=%d\n" (List.fold_left ( + ) 0 (List.map (fun x -> x + 1) big))
