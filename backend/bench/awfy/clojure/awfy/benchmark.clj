;; Are We Fast Yet's Benchmark class (MIT License, see ../../LICENSE): the inner benchmark loop
;; of a benchmark that runs [benchmark] and checks each result with [verify-result].
(ns awfy.benchmark)

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(defn inner-loop [benchmark verify-result]
  (fn [^long inner-iterations]
    (loop [i 0]
      (cond
        (>= i inner-iterations) true
        (verify-result (benchmark)) (recur (inc i))
        :else false))))
