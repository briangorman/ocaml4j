(* Port of Renaissance's scala-kmeans workload (ScalaKmeans.scala, renaissance-benchmarks/
   renaissance v0.16.2; Copyright 2019, Charles University in Prague, Johannes Kepler University
   Linz, Università della Svizzera italiana, Universidad Privada Boliviana; MIT License, see
   ../../LICENSE.MIT): k-means over 3-D points with immutable values.

   As the original, every iteration groups the points by their closest mean (here an array of
   lists, indexed by mean, in place of Scala's Map from mean to Seq), averages each group, and
   stops when no mean moved by more than eta. The original's map is keyed by the mean's
   identity: an initial mean drawn twice is one key, which both of its slots read; the second
   slot's own group is empty from then on, as [find_closest] keeps the first of equal means. *)

type point = { x : float; y : float; z : float }

let square v = v *. v
let square_distance a b = square (b.x -. a.x) +. square (b.y -. a.y) +. square (b.z -. a.z)

(* the index of the closest mean (the first of equally close ones) *)
let find_closest p means =
  let closest = ref 0 and min_distance = ref (square_distance p means.(0)) in
  for i = 1 to Array.length means - 1 do
    let d = square_distance p means.(i) in
    if d < !min_distance then begin
      min_distance := d;
      closest := i
    end
  done;
  !closest

(* the points closest to each mean, in the points' order *)
let classify points means =
  let groups = Array.make (Array.length means) [] in
  for i = Array.length points - 1 downto 0 do
    let p = points.(i) in
    let c = find_closest p means in
    groups.(c) <- p :: groups.(c)
  done;
  groups

let find_average old_mean = function
  | [] -> old_mean
  | points ->
      let rec sum n x y z = function
        | [] ->
            let n = float_of_int n in
            { x = x /. n; y = y /. n; z = z /. n }
        | p :: rest -> sum (n + 1) (x +. p.x) (y +. p.y) (z +. p.z) rest
      in
      sum 0 0. 0. 0. points

(* the slot that holds the same mean (physically: the original's map key) first *)
let key means i =
  let rec go j = if means.(j) == means.(i) then j else go (j + 1) in
  go 0

let update_means groups means = Array.mapi (fun i mean -> find_average mean groups.(key means i)) means

let converged eta old_means new_means =
  Array.for_all2 (fun o n -> square_distance o n <= eta) old_means new_means

let rec kmeans points means eta =
  let new_means = update_means (classify points means) means in
  if converged eta means new_means then new_means else kmeans points new_means eta

let points xs ys zs = Array.init (Array.length xs) (fun i -> { x = xs.(i); y = ys.(i); z = zs.(i) })

let coordinates means = Array.concat (Array.to_list (Array.map (fun p -> [| p.x; p.y; p.z |]) means))
