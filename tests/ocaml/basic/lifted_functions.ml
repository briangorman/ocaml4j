(* Local functions that ocamljc lifts out of their enclosing function (lift_local_functions) or
   whose closures it does not build (unbox_closures), and others it must leave alone. *)

(* non-escaping local recursion that captures parameters and calls the enclosing function *)
let rec place n c (board : int array) =
  let rec try_row r =
    if r >= n then false
    else if Array.for_all (fun x -> x <> r) (Array.sub board 0 c) then begin
      board.(c) <- r;
      if c = n - 1 || place n (c + 1) board then true else try_row (r + 1)
    end
    else try_row (r + 1)
  in
  try_row 0

let () =
  let b = Array.make 6 (-1) in
  Printf.printf "place %b %s\n" (place 6 0 b) (String.concat "," (Array.to_list (Array.map string_of_int b)))

(* a local loop whose result is not a tail call, with a float and an int captured *)
let scale (xs : float list) (k : float) (off : int) =
  let rec go = function [] -> [] | x :: r -> (x *. k +. float_of_int off) :: go r in
  go xs

let () = List.iter (Printf.printf "%.2f ") (scale [ 1.; 2.5; -3. ] 1.5 2); print_newline ()

(* escaping local functions: returned, stored, partially applied, passed *)
let counter start =
  let rec next n = if n > 100 then n else n + start in
  next

let stored = ref (fun _ -> 0)

let store k =
  let rec f x = if x <= 0 then k else f (x - 1) + 1 in
  stored := f

let partial a =
  let rec add3 x y z = if x < 0 then add3 0 y z else a + x + y + z in
  add3 1

let passed l a =
  let rec f x = x * a in
  List.map f l

let () =
  store 7;
  Printf.printf "escaping %d %d %d %s\n" (counter 5 10) (!stored 3) (partial 10 2 3)
    (String.concat "," (List.map string_of_int (passed [ 1; 2; 3 ] 4)))

(* mutual local recursion with captures, and a function nested in a lifted one *)
let parity n bias =
  let rec even k = if k = 0 then bias else odd (k - 1)
  and odd k = if k = 0 then not bias else even (k - 1) in
  let rec outer i acc =
    let rec inner j acc = if j = 0 then acc else inner (j - 1) (acc + i * bias_int) in
    if i = 0 then acc else outer (i - 1) (inner 3 acc)
  and bias_int = if bias then 1 else 2 in
  (even n, odd n, outer n 0)
[@@ocaml.warning "-26"]

let () =
  let e, o, s = parity 7 true in
  Printf.printf "parity %b %b %d\n" e o s

(* captured mutable state: a ref, and a mutable record field *)
type acc = { mutable total : int }

let sum_refs l =
  let r = ref 0 and a = { total = 0 } in
  let rec go = function [] -> () | x :: t -> r := !r + x; a.total <- a.total + (2 * x); go t in
  go l;
  go [ 100 ];
  (!r, a.total)

let () = let r, t = sum_refs [ 1; 2; 3 ] in Printf.printf "refs %d %d\n" r t

(* a local function using a for loop's index and a catch's variable *)
let table n =
  let b = Buffer.create 16 in
  for i = 1 to n do
    let rec row j = if j > i then () else (Buffer.add_string b (string_of_int (i * j)); Buffer.add_char b ' '; row (j + 1)) in
    row 1;
    Buffer.add_char b '|'
  done;
  Buffer.contents b

let () = print_endline (table 4)

(* exceptions: raised in a lifted function, caught by the enclosing one or further out *)
exception Found of int

let find_first p l =
  let rec go i = function [] -> raise Not_found | x :: t -> if p x then raise (Found i) else go (i + 1) t in
  try go 0 l with Found i -> i

let () =
  Printf.printf "find %d\n" (find_first (fun x -> x > 3) [ 1; 5; 2; 7 ]);
  match find_first (fun x -> x > 30) [ 1; 5 ] with
  | _ -> print_endline "unexpected"
  | exception Not_found -> print_endline "not found"

(* closures given to iterators (inlined): captures of several kinds, exceptions through them *)
let iterators (a : int array) (f : float) (s : string) =
  let total = ref 0 and fl = ref 0. in
  Array.iter (fun x -> total := !total + x + String.length s; fl := !fl +. (f *. float_of_int x)) a;
  List.iter (fun x -> if x = 3 then total := !total * 2) (Array.to_list a);
  let found = Array.exists (fun x -> x * String.length s = 9) a in
  let ok = try List.iter (fun x -> if x > 2 then raise Exit) [ 1; 2; 3 ]; false with Exit -> true in
  Printf.printf "iterators %d %.1f %b %b\n" !total !fl found ok

let () = iterators [| 1; 2; 3 |] 0.5 "abc"

(* evaluation order of the arguments of a lifted function's calls *)
let order () =
  let k = 10 in
  let rec f a b c = if a > 0 then f (a - 1) b c else (a + b + c + k) in
  let p x = print_string (string_of_int x ^ " "); x in
  let r = f (p 1) (p 2) (p 3) in
  print_endline (string_of_int r)

let () = order ()

(* many free variables (more than are passed as parameters) *)
let many a b c d e f g h i j =
  let rec go n = if n = 0 then a + b + c + d + e + f + g + h + i + j else go (n - 1) + 1 in
  go 3

let () = Printf.printf "many %d\n" (many 1 2 3 4 5 6 7 8 9 10)

(* over-application: a local function returning a function *)
let over x =
  let rec f n = if n = 0 then (fun y -> x + y) else f (n - 1) in
  f 2 5

let () = Printf.printf "over %d\n" (over 37)

(* in a functor *)
module Make (X : sig val k : int end) = struct
  let sum l =
    let rec go acc = function [] -> acc | x :: t -> go (acc + (x * X.k)) t in
    go 0 l

  let rec depth l =
    let rec go acc = function [] -> acc | _ :: t -> go (acc + X.k) t in
    if l = [] then 0 else go 0 l + depth (List.tl l)
end

module M = Make (struct let k = 3 end)

let () = Printf.printf "functor %d %d\n" (M.sum [ 1; 2; 3 ]) (M.depth [ 1; 2; 3 ])

(* deep recursion: a lifted function and its enclosing function call each other in tail
   position, and a closure is called in tail position many times *)
let rec outer n acc =
  let rec inner i acc = if i = 0 then outer (n - 1) acc else inner (i - 1) (acc + n) in
  if n = 0 then acc else inner 3 acc

let rec count n acc = if n = 0 then acc else let k x = count (n - 1) (acc + x) in k 1

let () = Printf.printf "deep %d %d\n" (outer 1_000_000 0) (count 1_000_000 0)
