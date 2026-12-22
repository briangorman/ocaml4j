;; The fj-kmeans workload in Clojure: a port of Renaissance v0.16.2's JavaKMeans (benchmarks/
;; jdk-concurrent, Apache License 2.0, see LICENSE.APACHE2 in backend/bench/renaissance) with
;; persistent vectors and reducers' fold, Clojure's fork/join: r/fold splits a vector in halves
;; until a part has at most n elements, on the common fork/join pool (its parallelism is the
;; number of processors minus one, and the calling thread works too). Groups are a vector
;; indexed by centroid, merged left then right; empty groups are dropped, as a centroid with no
;; elements is no key of the original's map.
(ns ocaml4j.fj-kmeans
  (:require [clojure.core.reducers :as r]))

(set! *warn-on-reflection* true)

;; JavaKMeans.forkThreshold
(defn fork-threshold ^long [^long dimension]
  (let [double-size (+ 8 8) pointer-size 8
        array-size (+ 8 4 (* dimension pointer-size))
        element-size (+ array-size (* dimension double-size))]
    (quot (* (/ 256 2) 1024) (+ element-size pointer-size))))

(defn- distance ^double [^doubles x ^doubles y]
  (loop [i 0 acc 0.0]
    (if (< i (alength x))
      (let [d (- (aget x i) (aget y i))] (recur (inc i) (+ acc (* d d))))
      acc)))

(defn- nearest ^long [centroids ^doubles e]
  (let [k (count centroids)]
    (loop [i 0 best 0 mn Double/MAX_VALUE]
      (if (< i k)
        (let [d (distance e (nth centroids i))]
          (if (< d mn) (recur (inc i) i d) (recur (inc i) best mn)))
        best))))

(defn- assign [threshold data centroids]
  (let [none (vec (repeat (count centroids) []))]
    (r/fold threshold
            (fn ([] none) ([l r] (mapv into l r)))
            (fn [groups e] (update groups (nearest centroids e) conj e))
            data)))

(defn- vector-sum [threshold ^long dimension elements]
  (r/fold threshold
          (fn ([] (double-array dimension))
            ([^doubles x ^doubles y] (amap x i _ (+ (aget x i) (aget y i)))))
          (fn [^doubles acc ^doubles e]
            (dotimes [i dimension] (aset acc i (+ (aget acc i) (aget e i))))
            acc)
          elements))

;; one task per group (UpdateTask's threshold is 2)
(defn- update-centroids [threshold dimension groups]
  (r/fold 1
          (fn ([] []) ([l r] (into l r)))
          (fn [acc g]
            (let [n (double (count g))]
              (conj acc (amap ^doubles (vector-sum threshold dimension g) i ret (/ (aget ret i) n)))))
          groups))

(defn kmeans [data ^ints sample ^long iterations ^long dimension]
  (let [threshold (fork-threshold dimension)]
    (loop [centroids (mapv #(nth data %) sample) i 0]
      (if (< i iterations)
        (let [groups (filterv seq (assign threshold data centroids))]
          (recur (update-centroids threshold dimension groups) (inc i)))
        centroids))))

(defn data [^doubles flat ^long dimension]
  (mapv #(java.util.Arrays/copyOfRange flat (int (* % dimension)) (int (* (inc %) dimension)))
        (range (quot (alength flat) dimension))))
