;; hashtbl.ml in Clojure: the persistent hash-map, built and shrunk through transients.
(ns hashtbl)
(set! *warn-on-reflection* true)
(bench/run
 (fn []
   (let [n 200000
         h (persistent! (reduce (fn [h ^long i] (assoc! h (* i 7919) i)) (transient {}) (range n)))
         s (reduce (fn [^long s ^long r]
                     (reduce (fn [^long s ^long i] (+ s (* (long (h (* i 7919))) r))) s (range n)))
                   0 (range 1 6))
         h (persistent! (reduce (fn [h ^long i] (dissoc! h (* i 7919))) (transient h) (range (inc (quot n 2)))))]
     (str s " " (count h) "\n"))))
