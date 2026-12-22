(* Lists of ints made and read by inlined polymorphic code, whose cells hold the int itself
   (ocamljc's infer_ints), seen through everything that treats a cell as an ordinary block. *)
let show l = print_endline (String.concat " " (List.map string_of_int l))

(* a cell's int next to boxed ones *)
let base = List.init 12 (fun i -> i * 1000)
let mapped k = List.map (fun x -> x * 3 + k) base
let evens l = List.filter (fun x -> x land 1 = 0) l
let sum l = List.fold_left ( + ) 0 l

let () =
  let m = mapped 1 in
  show m; show (evens m); show (evens (mapped 2));
  Printf.printf "%d %d\n" (sum m) (sum (evens (mapped 2)));
  (* generic consumers *)
  let opaque = Sys.opaque_identity m in
  let copy = List.map Fun.id opaque in
  Printf.printf "%b %d %b %b\n" (copy = opaque) (compare copy opaque) (copy == opaque)
    (Hashtbl.hash copy = Hashtbl.hash opaque);
  Printf.printf "%d %b %d\n" (List.length opaque) (List.mem 3001 opaque) (List.nth opaque 4);
  show (List.rev_append opaque [ 7 ]); show (List.sort (fun a b -> compare b a) opaque);
  let decoded : int list = Marshal.from_string (Marshal.to_string opaque []) 0 in
  Printf.printf "%b %d\n" (decoded = opaque) (sum decoded);
  (* the uniform view *)
  let r = Obj.repr opaque in
  Printf.printf "%d %d %d %b\n" (Obj.tag r) (Obj.size r) (Obj.obj (Obj.field r 0) : int)
    (Obj.field r 1 == Obj.repr (List.tl opaque));
  let d = Obj.dup r in
  Printf.printf "%b %b\n" (d == r) (Obj.obj d = opaque);
  (* sharing survives Marshal *)
  let (a, b) : int list * int list = Marshal.from_string (Marshal.to_string (opaque, opaque) []) 0 in
  Printf.printf "%b\n" (a == b);
  let w = Weak.create 1 in
  Weak.set w 0 (Some opaque);
  Printf.printf "%b\n" (match Weak.get w 0 with Some l -> l == opaque | None -> false);
  (* 63-bit values *)
  show (List.map (fun x -> x + max_int) [ 0; 1; 2 ]);
  show (List.map (fun x -> x - 1) [ min_int; 0 ])

(* a field that is an int only in one branch must not be read as one *)
type _ ty = I : int ty | S : string ty
type any = Any : 'a * 'a ty -> any
let[@inline never] describe (Any (v, t)) =
  match t with I -> string_of_int (v + 1) | S -> String.uppercase_ascii v
let[@inline never] any_int n = Any (n * 2, I)
let () = List.iter (fun x -> print_endline (describe x)) [ any_int 4000; Any ("text", S); Any (5, I) ]

let[@inline never] dynamic (o, rest) =
  if Obj.is_int o then (Obj.obj o : int) + List.length rest else String.length (Obj.obj o)
let () =
  Printf.printf "%d %d\n" (dynamic (Obj.repr 41, [ () ])) (dynamic (Obj.repr "four", []))

(* a parameter whose use as an int follows an effect *)
let[@inline never] checked check (x : Obj.t) = check x; (Obj.obj x : int) + 1
let () =
  let check o = if not (Obj.is_int o) then failwith "not an int" in
  Printf.printf "%d\n" (checked check (Obj.repr 1));
  match checked check (Obj.repr "s") with _ -> assert false | exception Failure m -> print_endline m

(* accumulators that start as an int and do not stay one, and ones that do *)
let last l = List.fold_left (fun _ x -> Some x) None l
let longest l = List.fold_left (fun m s -> max m (String.length s)) 0 l
let () =
  (match last (mapped 5) with Some x -> Printf.printf "%d\n" x | None -> print_endline "none");
  Printf.printf "%d\n" (longest [ "a"; "abc"; "ab" ])

(* constructors whose mutable cell is filled later, in either field, and exceptions on the way *)
type t = Leaf | Left of t * int | Two of int * t
let[@tail_mod_cons] rec left n = if n = 0 then Leaf else Left (left (n - 1), n * 500)
let[@tail_mod_cons] rec two n = if n = 0 then Leaf else Two (n * 500, two (n - 1))
let rec weight = function Leaf -> 0 | Left (t, n) -> n + weight t | Two (n, t) -> n - weight t
let () =
  Printf.printf "%d %d\n" (weight (left 9)) (weight (two 9));
  (match List.map (fun x -> if x > 5000 then raise Exit else x + 1) base with
   | _ -> assert false | exception Exit -> print_endline "exit");
  match List.map (fun x -> 10000 / (x - 4000)) base with
  | _ -> assert false | exception Division_by_zero -> print_endline "div"

(* results unboxed past an arm that raises *)
let[@inline never] index a x = if Array.length a > 2 then x land (Array.length a - 1) else invalid_arg "index"
let () =
  Printf.printf "%d\n" (index [| 0; 0; 0; 0 |] 7);
  match index [||] 7 with _ -> assert false | exception Invalid_argument m -> print_endline m

(* effects captured while a list is being built *)
type _ Effect.t += Ask : int -> int Effect.t
let () =
  let r = Effect.Deep.match_with (fun () -> List.map (fun x -> Effect.perform (Ask x) + 1) base) ()
      { retc = Fun.id; exnc = raise;
        effc = (fun (type a) (e : a Effect.t) -> match e with
          | Ask n -> Some (fun (k : (a, _) Effect.Deep.continuation) -> Effect.Deep.continue k (n * 2))
          | _ -> None) } in
  show r; Printf.printf "%d\n" (sum r)

(* a unit's own recursive functions, private so that their lists stay in the unit *)
module _ : sig end = struct
  let rec upto i n = if i >= n then [] else (i * 7919 mod 1009) :: upto (i + 1) n
  let rec part p lo = function [] -> lo | (x : int) :: l -> part p (if x < p then x :: lo else lo) l
  let rec sum acc = function [] -> acc | x :: l -> if x > 1005 then raise Exit else sum (acc + x) l
  let rec alternate a b = match a with [] -> b | x :: a' -> (x + 1) :: alternate b a'
  let () =
    Printf.printf "%d\n" (sum 0 (part 500 [] (upto 0 100)));
    Printf.printf "%d\n" (sum 0 (alternate (upto 0 10) (upto 5 25)));
    (match sum 0 (upto 0 1009) with _ -> assert false | exception Exit -> print_endline "large");
    (* long enough to recurse through the trampoline and the polls *)
    Printf.printf "%d\n" (List.fold_left ( + ) 0 (List.map (fun x -> x + 1) (part 900 [] (upto 0 200_000))))
end
