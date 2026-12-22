;; polylist.ml in Clojure: mapv, filterv and reduce over vectors of (boxed) longs.
(ns polylist)
(set! *warn-on-reflection* true)
(bench/run
 (fn []
   (let [l (vec (range 1000))]
     (loop [k 0 total 0]
       (if (< k 3000)
         (let [m (mapv (fn [^long x] (+ (* x 3) 1)) l)
               f (filterv (fn [^long x] (zero? (bit-and x 1))) m)]
           (recur (inc k) (+ total (long (reduce + 0 f)))))
         (str total "\n"))))))
