let () =
  let open CCList in
  Printf.printf "%s\n" (CCString.concat "," (map string_of_int (range 1 5)));
  let module M = CCMap.Make (String) in
  let t = M.of_list ["b", 2; "a", 1] in
  M.iter (fun k v -> Printf.printf "%s=%d\n" k v) t;
  Printf.printf "%s\n" (CCString.uppercase_ascii "containers");
  Printf.printf "%d\n" (CCInt.pow 2 10);
  let v = CCVector.of_list [3; 1; 2] in
  CCVector.sort' Stdlib.compare v;
  Printf.printf "%s\n" (CCVector.to_string string_of_int v)
