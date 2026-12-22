let () =
  let rex = Pcre2.regexp ~flags:[ `CASELESS ] "(\\w+)@(\\w+)\\.com" in
  let groups = Pcre2.exec ~rex "Ada@Example.COM" in
  Printf.printf "%s %s %s\n" (Pcre2.get_substring groups 0) (Pcre2.get_substring groups 1)
    (Pcre2.get_substring groups 2);
  Printf.printf "%d\n" (Array.length (Pcre2.extract ~rex "Ada@example.com"));
  print_endline (String.concat "," (Pcre2.split ~rex:(Pcre2.regexp "[ ,]+") "a, b  c"));
  print_endline (Pcre2.replace ~rex:(Pcre2.regexp "a(b+)") ~templ:"x$1y" "abbb ac");
  (* substitution calls back into OCaml from C for each match *)
  print_endline
    (Pcre2.substitute ~rex:(Pcre2.regexp "\\$\\{([a-z]+)\\}") ~subst:(fun name -> String.uppercase_ascii name)
       "hi ${bob}, ${ada}");
  (try ignore (Pcre2.exec ~rex "no match here") with Not_found -> print_endline "Not_found")
