let () =
  let j = Yojson.Safe.from_string {|{"name": "ocaml", "versions": [4.14, 5.2], "jvm": true, "nested": {"x": null}}|} in
  print_endline (Yojson.Safe.pretty_to_string j);
  let open Yojson.Safe.Util in
  Printf.printf "name=%s jvm=%b n=%d\n" (j |> member "name" |> to_string) (j |> member "jvm" |> to_bool)
    (j |> member "versions" |> to_list |> List.length);
  print_endline (Yojson.Safe.to_string (`List [`Int 1; `String "two"; `Float 3.5; `Assoc ["k", `Null]]))
