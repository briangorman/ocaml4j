let () =
  let u = Uri.of_string "https://user@example.com:8443/a/b?x=1&y=two#frag" in
  Printf.printf "%s %s %d %s %s\n" (Option.get (Uri.scheme u)) (Option.get (Uri.host u))
    (Option.get (Uri.port u)) (Uri.path u) (Option.get (Uri.get_query_param u "y"));
  print_endline (Uri.to_string (Uri.with_path u "/c"))
