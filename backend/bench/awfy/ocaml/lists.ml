(* Port of Are We Fast Yet's List (benchmarks/Java/src/List.java; based on the SOM class
   library, MIT License, see ../LICENSE). The file is lists.ml, as a module List would hide
   the standard library's. Java's null-terminated list of elements is a variant here. *)

type element = Nil | Element of { value : int; mutable next : element }

let rec length = function Nil -> 0 | Element e -> 1 + length e.next

let next = function Element e -> e.next | Nil -> invalid_arg "next"

let rec make_list length =
  if length = 0 then Nil
  else
    let e = Element { value = length; next = Nil } in
    (match e with Element r -> r.next <- make_list (length - 1) | Nil -> ());
    e

let is_shorter_than x y =
  let rec go x_tail y_tail =
    match y_tail with
    | Nil -> false
    | Element y -> ( match x_tail with Nil -> true | Element x -> go x.next y.next)
  in
  go x y

let rec tail x y z =
  if is_shorter_than y x then tail (tail (next x) y z) (tail (next y) z x) (tail (next z) x y) else z

let benchmark () = length (tail (make_list 15) (make_list 10) (make_list 6))
let make () = Benchmark.make ~benchmark ~verify_result:(fun result -> result = 10)
