let () =
  let s = "Hello, World" in
  Printf.printf "%d %s %s\n" (String.length s) (String.uppercase_ascii s) (String.lowercase_ascii s);
  Printf.printf "%s|%s\n" (String.sub s 0 5) (String.trim "  padded  ");
  print_endline (String.concat "/" (String.split_on_char ',' "a,b,,c"));
  Printf.printf "%d %b %b\n" (String.index s 'o') (String.contains s 'W') (String.equal "a" "a");
  Printf.printf "%d %d\n" (compare "abc" "abd") (compare "b" "a");
  print_endline (String.make 3 'x' ^ String.init 4 (fun i -> Char.chr (65 + i)));
  print_endline (String.map Char.uppercase_ascii "mixed Case");
  Printf.printf "%s\n" (String.escaped "tab\there\n");
  Printf.printf "%d %s\n" (int_of_string "0x1F") (string_of_int (int_of_string "-123"));
  Printf.printf "%f\n" (float_of_string "3.5e2");
  (match int_of_string_opt "abc" with None -> print_endline "none" | Some _ -> ());
  Printf.printf "%b\n" (String.starts_with ~prefix:"Hel" s);
  let words = ["banana"; "apple"; "cherry"] in
  print_endline (String.concat " " (List.sort String.compare words))
