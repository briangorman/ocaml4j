type shape = Circle of float | Rect of float * float | Empty
type 'a tree = Leaf | Node of 'a tree * 'a * 'a tree

let area = function
  | Circle r -> 3.14159 *. r *. r
  | Rect (w, h) -> w *. h
  | Empty -> 0.0

let rec insert x = function
  | Leaf -> Node (Leaf, x, Leaf)
  | Node (l, v, r) as t ->
    if x < v then Node (insert x l, v, r)
    else if x > v then Node (l, v, insert x r)
    else t

let rec to_list = function
  | Leaf -> []
  | Node (l, v, r) -> to_list l @ [v] @ to_list r

let () =
  List.iter (fun s -> Printf.printf "%.3f\n" (area s)) [Circle 1.0; Rect (2.0, 3.5); Empty];
  let t = List.fold_left (fun t x -> insert x t) Leaf [5; 3; 8; 1; 4; 7; 9; 2; 6] in
  print_endline (String.concat " " (List.map string_of_int (to_list t)));
  let opt = List.filter_map (fun x -> if x > 4 then Some (x * 10) else None) (to_list t) in
  print_endline (String.concat " " (List.map string_of_int opt));
  match List.find_opt (fun x -> x > 100) opt with
  | None -> print_endline "none"
  | Some x -> Printf.printf "found %d\n" x
