;; binarytrees.ml in Clojure: a record per node, nil for a leaf.
(ns binarytrees)
(set! *warn-on-reflection* true)
(defrecord Node [l r])
(defn make [^long d] (if (zero? d) (->Node nil nil) (->Node (make (dec d)) (make (dec d)))))
(defn check ^long [t] (if (nil? t) 0 (+ 1 (check (:l t)) (check (:r t)))))
(bench/run
 (fn []
   (let [max-depth 16
         sb (StringBuilder.)
         long-lived (make max-depth)]
     (doseq [d (range 4 (inc max-depth) 2)]
       (let [iters (bit-shift-left 1 (+ (- max-depth d) 4))
             c (loop [i 0 c 0] (if (< i iters) (recur (inc i) (+ c (check (make d)))) c))]
         (.append sb (str iters " trees of depth " d " check " c "\n"))))
     (.append sb (str "long lived tree of depth " max-depth " check " (check long-lived) "\n"))
     (str sb))))
