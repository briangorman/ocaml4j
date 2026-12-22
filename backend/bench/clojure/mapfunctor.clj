;; mapfunctor.ml in Clojure: the persistent sorted-map (a red-black tree), as OCaml's Map.
(ns mapfunctor)
(set! *warn-on-reflection* true)
(defn key-of ^long [^long i] (bit-and (+ (* i 1103515245) 12345) 0xFFFFFF))
(bench/run
 (fn []
   (let [n 200000
         m (reduce (fn [m i] (assoc m (key-of i) i)) (sorted-map) (range n))
         s (reduce (fn [^long s i] (if-let [v (get m (key-of i))] (+ s (long v)) s)) 0 (range n))
         acc (reduce-kv (fn [^long acc k _] (bit-and (+ acc (long k)) 0xFFFFFFF)) 0 m)]
     (str (count m) " " s " " acc "\n"))))
