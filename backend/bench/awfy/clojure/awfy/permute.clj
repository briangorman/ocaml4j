;; Port of Are We Fast Yet's Permute (benchmarks/Java/src/Permute.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.permute
  (:require [awfy.benchmark :as b]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(definterface IPermute
  (^long benchmark [])
  (permute [^long n])
  (swap [^long i ^long j]))

(deftype Permute [^:unsynchronized-mutable ^long count ^:unsynchronized-mutable ^ints v]
  IPermute
  (benchmark [this]
    (set! count 0)
    (set! v (int-array 6))
    (.permute this 6)
    count)
  (permute [this n]
    (set! count (inc count))
    (when-not (zero? n)
      (let [n1 (dec n)]
        (.permute this n1)
        (loop [i n1]
          (when (>= i 0)
            (.swap this n1 i)
            (.permute this n1)
            (.swap this n1 i)
            (recur (dec i))))))
    nil)
  (swap [_ i j]
    (let [tmp (aget v i)]
      (aset v i (aget v j))
      (aset v j tmp))
    nil))

(defn make []
  (let [p (Permute. 0 nil)]
    (b/inner-loop (fn [] (.benchmark p)) (fn [result] (== 8660 (long result))))))
