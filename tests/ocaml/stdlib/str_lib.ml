(* ocamlc-flags: -I +str str.cma *)
let () =
  let re = Str.regexp "\\([a-z]+\\)@\\([a-z]+\\)\\.com" in
  let s = "contact: alice@example.com, bob@test.com" in
  let pos = Str.search_forward re s 0 in
  Printf.printf "found at %d: %s / %s\n" pos (Str.matched_group 1 s) (Str.matched_group 2 s);
  print_endline (Str.global_replace re "<\\2:\\1>" s);
  print_endline (String.concat "|" (Str.split (Str.regexp "[ ,]+") "a, b  c,d"));
  Printf.printf "%b %b\n" (Str.string_match (Str.regexp "h.*o$") "hello" 0) (Str.string_match (Str.regexp_case_fold "HELLO") "hello" 0);
  Printf.printf "%d\n" (Str.search_backward (Str.regexp "o") "foo boo" 6);
  print_endline (Str.global_substitute (Str.regexp "[0-9]+") (fun s -> string_of_int (2 * int_of_string (Str.matched_string s))) "a1 b22 c333");
  print_endline (Str.replace_first (Str.regexp "\\bcat\\b") "dog" "concat cat category");
  Printf.printf "%b\n" (Str.string_partial_match (Str.regexp "abcdef") "abc" 0)
