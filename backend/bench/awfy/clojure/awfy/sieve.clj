;; Port of Are We Fast Yet's Sieve (benchmarks/Java/src/Sieve.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.sieve
  (:require [awfy.benchmark :as b]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(defn- sieve ^long [^booleans flags ^long size]
  (loop [i 2 prime-count 0]
    (if (<= i size)
      (if (aget flags (dec i))
        (do (loop [k (+ i i)]
              (when (<= k size)
                (aset flags (dec k) false)
                (recur (+ k i))))
            (recur (inc i) (inc prime-count)))
        (recur (inc i) prime-count))
      prime-count)))

(defn- benchmark []
  (sieve (boolean-array 5000 true) 5000))

(defn make [] (b/inner-loop benchmark (fn [result] (== 669 (long result)))))
