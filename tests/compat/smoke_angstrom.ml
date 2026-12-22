open Angstrom
let integer = take_while1 (function '0' .. '9' -> true | _ -> false) >>| int_of_string
let expr = sep_by1 (char '+') integer >>| List.fold_left ( + ) 0
let () =
  match parse_string ~consume:All expr "1+22+333" with
  | Ok n -> Printf.printf "sum = %d\n" n
  | Error e -> print_endline e
