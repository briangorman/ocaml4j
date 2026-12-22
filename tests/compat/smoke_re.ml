let () =
  let re = Re.Perl.compile_pat "(\\w+)@(\\w+)\\.com" in
  let s = "alice@example.com bob@test.com" in
  Re.all re s |> List.iter (fun g -> Printf.printf "%s at %s\n" (Re.Group.get g 1) (Re.Group.get g 2));
  print_endline (Re.replace_string (Re.Posix.compile_pat "[0-9]+") ~by:"#" "a1b22c333");
  Printf.printf "%b\n" (Re.execp (Re.Glob.glob "*.ml" |> Re.compile) "main.ml")
