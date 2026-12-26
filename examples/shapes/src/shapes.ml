type point = { x : float; y : float }

type shape =
  | Circle of point * float
  | Rect of { corner : point; width : float; height : float }
  | Polygon of point list
  | Empty

type 'a tree = Leaf | Node of 'a tree * 'a * 'a tree
type labelled = { label : string; shape : shape; tags : string list; weight : int option }
type counter = int ref

let pi = 4. *. atan 1.

let dist a b = sqrt (((a.x -. b.x) ** 2.) +. ((a.y -. b.y) ** 2.))

let edges = function
  | [] -> []
  | first :: _ as ps ->
      let rec go = function a :: (b :: _ as rest) -> (a, b) :: go rest | [ last ] -> [ (last, first) ] | [] -> [] in
      go ps

let area = function
  | Circle (_, r) -> pi *. r *. r
  | Rect { width; height; _ } -> width *. height
  | Polygon ps ->
      abs_float (List.fold_left (fun acc (a, b) -> acc +. ((a.x *. b.y) -. (b.x *. a.y))) 0. (edges ps)) /. 2.
  | Empty -> 0.

let perimeter = function
  | Circle (_, r) -> 2. *. pi *. r
  | Rect { width; height; _ } -> 2. *. (width +. height)
  | Polygon ps -> List.fold_left (fun acc (a, b) -> acc +. dist a b) 0. (edges ps)
  | Empty -> 0.

let bounding_box = function
  | Circle (c, r) -> Some ({ x = c.x -. r; y = c.y -. r }, { x = c.x +. r; y = c.y +. r })
  | Rect { corner; width; height } -> Some (corner, { x = corner.x +. width; y = corner.y +. height })
  | Polygon [] | Empty -> None
  | Polygon (p :: ps) ->
      let lo, hi =
        List.fold_left
          (fun (lo, hi) q -> ({ x = min lo.x q.x; y = min lo.y q.y }, { x = max hi.x q.x; y = max hi.y q.y }))
          (p, p) ps
      in
      Some (lo, hi)

let largest = function
  | [] -> None
  | s :: rest -> Some (List.fold_left (fun best s -> if area s > area best then s else best) s rest)

let describe l =
  Printf.sprintf "%s: area %.2f, tags [%s]%s" l.label (area l.shape) (String.concat ", " l.tags)
    (match l.weight with Some w -> Printf.sprintf ", weight %d" w | None -> "")

let label_all prefix shapes =
  List.mapi (fun i s -> { label = Printf.sprintf "%s%d" prefix i; shape = s; tags = [ prefix ]; weight = Some i }) shapes

let scale ~by = function
  | Circle (c, r) -> Circle ({ x = c.x *. by; y = c.y *. by }, r *. by)
  | Rect { corner; width; height } ->
      Rect { corner = { x = corner.x *. by; y = corner.y *. by }; width = width *. by; height = height *. by }
  | Polygon ps -> Polygon (List.map (fun p -> { x = p.x *. by; y = p.y *. by }) ps)
  | Empty -> Empty

let make_counter ?(start = 0) () = ref start
let next c = incr c; !c

let rec insert t v =
  match t with
  | Leaf -> Node (Leaf, v, Leaf)
  | Node (l, w, r) -> if v < w then Node (insert l v, w, r) else Node (l, w, insert r v)

let tree_of_list l = List.fold_left insert Leaf l
let rec tree_map f = function Leaf -> Leaf | Node (l, v, r) -> Node (tree_map f l, f v, tree_map f r)
let rec tree_to_list = function Leaf -> [] | Node (l, v, r) -> tree_to_list l @ (v :: tree_to_list r)
let apply_twice f x = f (f x)
let adder a =
  let captured = ref a in
  fun b -> !captured + b
let combine f l = String.concat "," (List.mapi (fun i s -> f s i) l)
let char_code = Char.code
let sum_floats a = Array.fold_left ( +. ) 0. a
let fail_with msg = failwith msg
let version = "shapes 0.1.0"
let java_string_length s = Java.Lang.String.length s

exception Invalid_radius of string * float
exception No_shape
exception Bad_point of { index : int; point : point }
let check_radius r =
  if r < 0. then raise (Invalid_radius ("negative", r))
  else if r = 0. then raise No_shape
let check_point index point = raise (Bad_point { index; point })

module type Transform = sig
  val offset : int
  val apply : int -> int
end
module Increment = struct
  let offset = 1
  let apply x = x + offset
end
module Twice (X : Transform) = struct
  let offset = 2 * X.offset
  let apply x = if x < 0 then raise No_shape else X.apply (X.apply x)
end
