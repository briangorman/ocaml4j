(* Port of Renaissance's fj-kmeans workload (JavaKMeans.java and FjKmeans.scala,
   renaissance-benchmarks/renaissance v0.16.2, Apache License 2.0, see ../../LICENSE.APACHE2):
   k-means with fork/join parallelism, here on a domainslib pool ([Task.async]/[Task.await] for
   the original's fork/join).

   As the original: an assignment task splits the data until a range is below the threshold,
   finds each element's nearest centroid and groups the elements by centroid, merging the
   groups of the two halves (left then right); an update task averages each group, the sums
   themselves split by range as well; the averages are the next centroids. Groups are an array
   of lists indexed by centroid, in place of the original's map keyed by centroid (by identity);
   empty groups are dropped, as a centroid with no elements is not a key there. *)

module T = Domainslib.Task

type pool = T.pool

(* JavaKMeans.forkThreshold: a range's elements (boxed in the original) fit in half a 256 KiB L2 *)
let fork_threshold dimension =
  let double_size = 8 + 8 and pointer_size = 8 in
  let array_size = 8 + 4 + (dimension * pointer_size) in
  let element_size = array_size + (dimension * double_size) in
  128 * 1024 / (element_size + pointer_size)

(* fork/join over [lo, hi): split in halves until a range is smaller than [threshold] *)
let rec ranged pool threshold lo hi ~leaf ~combine =
  if hi - lo < threshold then leaf lo hi
  else
    let mid = lo + ((hi - lo) / 2) in
    let l = T.async pool (fun () -> ranged pool threshold lo mid ~leaf ~combine) in
    let r = T.async pool (fun () -> ranged pool threshold mid hi ~leaf ~combine) in
    combine (T.await pool l) (T.await pool r)

let distance (x : float array) (y : float array) =
  let r = ref 0. in
  for i = 0 to Array.length x - 1 do
    let d = x.(i) -. y.(i) in
    r := !r +. (d *. d)
  done;
  !r

let nearest centroids element =
  let best = ref 0 and min = ref max_float in
  for i = 0 to Array.length centroids - 1 do
    let d = distance element centroids.(i) in
    if d < !min then begin
      best := i;
      min := d
    end
  done;
  !best

let merge l r = Array.map2 ( @ ) l r

(* the elements closest to each centroid, in the data's order *)
let assign pool threshold data centroids =
  ranged pool threshold 0 (Array.length data) ~combine:merge ~leaf:(fun lo hi ->
      let groups = Array.make (Array.length centroids) [] in
      for i = hi - 1 downto lo do
        let c = nearest centroids data.(i) in
        groups.(c) <- data.(i) :: groups.(c)
      done;
      groups)

let vector_sum pool threshold dimension (elements : float array array) =
  ranged pool threshold 0 (Array.length elements)
    ~combine:(fun x y -> Array.init dimension (fun i -> x.(i) +. y.(i)))
    ~leaf:(fun lo hi ->
      let acc = Array.make dimension 0. in
      for j = lo to hi - 1 do
        let e = elements.(j) in
        for i = 0 to dimension - 1 do
          acc.(i) <- acc.(i) +. e.(i)
        done
      done;
      acc)

(* the average of each group (UpdateTask: one task per group) *)
let update pool threshold dimension groups =
  ranged pool 2 0 (Array.length groups) ~combine:Array.append ~leaf:(fun lo hi ->
      Array.init (hi - lo) (fun k ->
          let elements = Array.of_list groups.(lo + k) in
          let n = float_of_int (Array.length elements) in
          Array.map (fun s -> s /. n) (vector_sum pool threshold dimension elements)))

let kmeans pool dimension data sample iterations =
  let threshold = fork_threshold dimension in
  T.run pool (fun () ->
      let centroids = ref (Array.map (fun i -> data.(i)) sample) in
      for _ = 1 to iterations do
        let groups = assign pool threshold data !centroids in
        let groups = Array.of_list (List.filter (function [] -> false | _ -> true) (Array.to_list groups)) in
        centroids := update pool threshold dimension groups
      done;
      !centroids)

let setup_pool threads = T.setup_pool ~num_domains:(threads - 1) ()
let teardown_pool = T.teardown_pool

let data flat dimension = Array.init (Array.length flat / dimension) (fun i -> Array.sub flat (i * dimension) dimension)
