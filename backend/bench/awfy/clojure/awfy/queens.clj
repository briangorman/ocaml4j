;; Port of Are We Fast Yet's Queens (benchmarks/Java/src/Queens.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.queens
  (:require [awfy.benchmark :as b]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(definterface IQueens
  (^boolean queens [])
  (^boolean placeQueen [^long c])
  (^boolean getRowColumn [^long r ^long c])
  (setRowColumn [^long r ^long c ^boolean v]))

(deftype Queens [^:unsynchronized-mutable ^booleans free-maxs ^:unsynchronized-mutable ^booleans free-rows
                 ^:unsynchronized-mutable ^booleans free-mins ^:unsynchronized-mutable ^ints queen-rows]
  IQueens
  (queens [this]
    (set! free-rows (boolean-array 8 true))
    (set! free-maxs (boolean-array 16 true))
    (set! free-mins (boolean-array 16 true))
    (set! queen-rows (int-array 8 -1))
    (.placeQueen this 0))
  (placeQueen [this c]
    (loop [r 0]
      (cond
        (>= r 8) false
        (.getRowColumn this r c)
        (do (aset queen-rows r (int c))
            (.setRowColumn this r c false)
            (cond
              (== c 7) true
              (.placeQueen this (inc c)) true
              :else (do (.setRowColumn this r c true)
                        (recur (inc r)))))
        :else (recur (inc r)))))
  (getRowColumn [_ r c]
    (and (aget free-rows r) (aget free-maxs (+ c r)) (aget free-mins (+ (- c r) 7))))
  (setRowColumn [_ r c v]
    (aset free-rows r v)
    (aset free-maxs (+ c r) v)
    (aset free-mins (+ (- c r) 7) v)
    nil))

(defn make []
  (let [q (Queens. nil nil nil nil)]
    (b/inner-loop (fn []
                    (loop [i 0 result true]
                      (if (< i 10)
                        (recur (inc i) (and result (.queens q)))
                        result)))
                  (fn [result] (boolean result)))))
