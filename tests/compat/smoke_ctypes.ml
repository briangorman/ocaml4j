open Ctypes
open Foreign

let strlen = foreign "strlen" (string @-> returning size_t)
let abs_ = foreign "abs" (int @-> returning int)

(* qsort calls back into OCaml through a libffi closure *)
let qsort = foreign "qsort" (ptr void @-> size_t @-> size_t @-> funptr (ptr void @-> ptr void @-> returning int) @-> returning void)

let () =
  Printf.printf "%d %d\n" (Unsigned.Size_t.to_int (strlen "hello, world")) (abs_ (-42));
  let arr = CArray.of_list int [ 5; 3; 9; 1; 7 ] in
  let cmp a b = compare !@(from_voidp int a) !@(from_voidp int b) in
  qsort (to_voidp (CArray.start arr)) (Unsigned.Size_t.of_int 5) (Unsigned.Size_t.of_int (sizeof int)) cmp;
  print_endline (String.concat " " (List.map string_of_int (CArray.to_list arr)));
  let buf = allocate_n char ~count:16 in
  ignore buf;
  print_endline "ctypes ok"
