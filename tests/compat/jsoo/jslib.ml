open Js_of_ocaml
let () =
  let arr = Js.array [| 3; 1; 2 |] in
  let sorted = arr##sort (Js.wrap_callback (fun a b -> Js.float (float_of_int (compare a b)))) in
  Console.console##log (Js.string (Printf.sprintf "sorted: %s" (String.concat "," (List.map string_of_int (Array.to_list (Js.to_array sorted))))));
  let o = object%js val name = Js.string "ocamlj" val mutable n = 41 end in
  o##.n := o##.n + 1;
  Console.console##log (Js.string (Printf.sprintf "%s %d" (Js.to_string o##.name) o##.n));
  let j = Js._JSON##stringify (object%js val x = 1 val y = Js.string "two" end) in
  print_endline (Js.to_string j)
