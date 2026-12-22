type phrases = Mnemonics.SS.t

let mnemonics = Mnemonics.translate
let par_mnemonics = Mnemonics.parallel_translate
let phrases_list = Mnemonics.SS.elements

type points = Kmeans.point array
type means = Kmeans.point array

let kmeans_points = Kmeans.points
let kmeans points initial eta = Kmeans.kmeans points (Array.map (fun i -> points.(i)) initial) eta
let means_coordinates = Kmeans.coordinates

type pool = Fj_kmeans.pool
type data = int * float array array
type centroids = float array array

let fj_pool = Fj_kmeans.setup_pool
let fj_teardown = Fj_kmeans.teardown_pool
let fj_data flat dimension = (dimension, Fj_kmeans.data flat dimension)
let fj_kmeans pool (dimension, data) sample iterations = Fj_kmeans.kmeans pool dimension data sample iterations
let centroids_coordinates c = Array.concat (Array.to_list c)
