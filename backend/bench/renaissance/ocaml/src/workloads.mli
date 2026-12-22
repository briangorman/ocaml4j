(** Renaissance workloads in OCaml, called from Java (the benchmark classes of
    backend/bench/renaissance). Results are opaque until validation, so that converting them to
    Java values is not part of the measured operation. *)

type phrases
(** The phrases a phone number spells. *)

val mnemonics : string list -> string -> phrases
(** [mnemonics dictionary number]: the mnemonics workload. *)

val par_mnemonics : string list -> string -> phrases
(** The par-mnemonics workload: the same, in parallel. *)

val phrases_list : phrases -> string list
(** For validation: the phrases, in any order. *)

type points
(** scala-kmeans' points. *)

type means
(** Cluster centres. *)

val kmeans_points : float array -> float array -> float array -> points
(** [kmeans_points xs ys zs]: the points (set-up, not measured). *)

val kmeans : points -> int array -> float -> means
(** [kmeans points initial eta]: the scala-kmeans workload, from the means [points.(i)] for
    each [i] of [initial] (an index drawn twice is the same mean, as in the original). *)

val means_coordinates : means -> float array
(** For validation: x, y, z of each mean in order. *)

type pool
(** A domainslib pool, fj-kmeans' fork/join pool. *)

type data
(** fj-kmeans' data. *)

type centroids
(** fj-kmeans' result. *)

val fj_pool : int -> pool
(** [fj_pool threads]: a pool of [threads] domains (the caller's and [threads - 1] more). *)

val fj_teardown : pool -> unit

val fj_data : float array -> int -> data
(** [fj_data coordinates dimension]: the elements, [dimension] coordinates each. *)

val fj_kmeans : pool -> data -> int array -> int -> centroids
(** [fj_kmeans pool data sample iterations]: the fj-kmeans workload, from the centroids
    [data.(i)] for each [i] of [sample]. *)

val centroids_coordinates : centroids -> float array
(** For validation: the centroids' coordinates, one centroid after another, in any order. *)
