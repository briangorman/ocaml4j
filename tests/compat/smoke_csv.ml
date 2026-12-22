let () =
  let rows = Csv.of_string "name,lang\nalice,ocaml\n\"bob, jr\",java\n" |> Csv.input_all in
  List.iter (fun r -> print_endline (String.concat " | " r)) rows;
  Csv.print [["a"; "b,c"]; ["1"; "2"]]
