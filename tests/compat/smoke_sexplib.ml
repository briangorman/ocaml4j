let () =
  let s = Sexplib.Sexp.of_string "(config (name ocaml) (ports (80 443)) (debug true))" in
  print_endline (Sexplib.Sexp.to_string_hum s);
  match s with
  | Sexplib.Sexp.List (_ :: fields) -> Printf.printf "%d fields\n" (List.length fields)
  | _ -> ()
