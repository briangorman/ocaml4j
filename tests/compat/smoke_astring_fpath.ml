let () =
  print_endline (Astring.String.concat ~sep:"/" (Astring.String.cuts ~sep:"," "a,b,c"));
  let p = Fpath.(v "/usr" / "lib" / "ocaml" + "cma") in
  Printf.printf "%s %s %b\n" (Fpath.to_string p) (Fpath.basename p) (Fpath.is_abs p)
