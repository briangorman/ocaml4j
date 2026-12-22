(* The same algorithm over a polymorphic vector defined outside the functor, as Dynarray is:
   the storage stays a generic array of boxed elements. *)
module type ORDERED = sig type t val compare : t -> t -> int end
module V = struct
  type 'a t = { mutable arr : 'a array; mutable length : int }
  let create () = { arr = [||]; length = 0 }
  let get h i = if i >= h.length then invalid_arg "get" else h.arr.(i)
  let set h i x = if i >= h.length then invalid_arg "set" else h.arr.(i) <- x
  let add_last h x =
    if h.length = Array.length h.arr then begin
      let d = Array.make (max 8 (2 * h.length)) x in
      Array.blit h.arr 0 d 0 h.length; h.arr <- d end;
    h.arr.(h.length) <- x; h.length <- h.length + 1
  let pop_last h = let n = h.length - 1 in h.length <- n; h.arr.(n)
end
module Make (E : ORDERED) = struct
  let get = V.get let set = V.set let add_last = V.add_last let pop_last = V.pop_last
  let create () : E.t V.t = V.create ()
  let is_empty (h : E.t V.t) = h.V.length = 0
  let rec sift_up h i x =
    if i = 0 then set h 0 x else
    let p = (i - 1) / 2 in
    let y = get h p in
    if E.compare x y < 0 then (set h i y; sift_up h p x) else set h i x
  let add h x = let i = h.V.length in add_last h x; if i > 0 then sift_up h i x
  let lt h i j = E.compare (get h i) (get h j) < 0
  let rec sift_down h ~len i x =
    let left = 2 * i + 1 in
    if left >= len then set h i x else
    let smallest = let right = 2 * i + 2 in
      if right >= len then left else if lt h left right then left else right in
    let y = get h smallest in
    if E.compare y x < 0 then (set h i y; sift_down h ~len smallest x) else set h i x
  let pop_min_opt h =
    let n = h.V.length in
    if n = 0 then None else
    let x = pop_last h in
    if n = 1 then Some x else (let r = get h 0 in sift_down h ~len:(n - 1) 0 x; Some r)
end
module Q = struct
  module P = Make (Int)
  let create = P.create let is_empty = P.is_empty let add = P.add
  let pop_min q = match P.pop_min_opt q with Some x -> x | None -> raise Not_found
end
(* Dijkstra on a deterministic, connected graph, as backend/bench/programs/shortest.ml. *)
let () =
  Bench.run (fun () ->
    let n = 65536 in
    let d = Array.make n max_int in
    let q = Q.create () in
    d.(0) <- 0;
    Q.add q 0;
    let popped = ref 0 and digest = ref 0 in
    while not (Q.is_empty q) do
      let x = Q.pop_min q in
      incr popped;
      digest := (!digest * 65599 + x) land 0x3fff_ffff;
      let u = x land 65535 and du = x lsr 16 in
      if du = d.(u) then
        for j = 0 to 5 do
          let z = (u * 1103515245 + j * 2654435761 + 12345) land 0x3fff_ffff in
          let v = if j = 0 then (u + 1) land 65535 else z land 65535 in
          let dv = du + 1 + ((z lsr 16) land 255) in
          if dv < d.(v) then begin
            d.(v) <- dv;
            Q.add q ((dv lsl 16) lor v)
          end
        done
    done;
    Printf.sprintf "%d %d %d\n" !popped !digest (Array.fold_left (+) 0 d))
