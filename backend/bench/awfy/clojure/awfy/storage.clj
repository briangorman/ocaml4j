;; Port of Are We Fast Yet's Storage (benchmarks/Java/src/Storage.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.storage
  (:require [awfy.som :as som]
            [awfy.benchmark :as b])
  (:import [awfy.som Random]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(defn- build-tree-depth [^longs count ^long depth ^Random random]
  (aset count 0 (inc (aget count 0)))
  (if (== depth 1)
    (object-array (inc (rem (.next random) 10)))
    (let [arr (object-array 4)]
      (dotimes [i 4]
        (aset arr i (build-tree-depth count (dec depth) random)))
      arr)))

(defn- benchmark []
  (let [random (som/random)
        count (long-array 1)]
    (build-tree-depth count 7 random)
    (aget count 0)))

(defn make [] (b/inner-loop benchmark (fn [result] (== 5461 (long result)))))
