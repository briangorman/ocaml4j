;; The scala-kmeans workload in Clojure: KmeansUtilities of Renaissance v0.16.2's
;; ScalaKmeans.scala (Copyright 2019, Charles University in Prague, Johannes Kepler University
;; Linz, Università della Svizzera italiana, Universidad Privada Boliviana; MIT License, see
;; LICENSE.MIT in backend/bench/renaissance) with persistent vectors and maps. As the original,
;; points are grouped by their closest mean, a Point (deftype) being its own identity.
(ns ocaml4j.kmeans)

(set! *warn-on-reflection* true)

(deftype Point [^double x ^double y ^double z])

(defn- square-distance ^double [^Point a ^Point b]
  (let [dx (- (.-x b) (.-x a)) dy (- (.-y b) (.-y a)) dz (- (.-z b) (.-z a))]
    (+ (* dx dx) (* dy dy) (* dz dz))))

(defn- find-closest [p means]
  (loop [ms (seq means) closest (first means) min-distance (square-distance p (first means))]
    (if-let [[m & more] ms]
      (let [d (square-distance p m)]
        (if (< d min-distance) (recur more m d) (recur more closest min-distance)))
      closest)))

(defn- classify [points means]
  (let [grouped (group-by #(find-closest % means) points)]
    ;; "unused" means too
    (reduce (fn [m mean] (if (contains? m mean) m (assoc m mean []))) grouped means)))

(defn- find-average [^Point old-mean points]
  (if (empty? points)
    old-mean
    (loop [ps (seq points) x 0.0 y 0.0 z 0.0]
      (if-let [[^Point p & more] ps]
        (recur more (+ x (.-x p)) (+ y (.-y p)) (+ z (.-z p)))
        (let [n (double (count points))] (Point. (/ x n) (/ y n) (/ z n)))))))

(defn- update-means [classified old-means]
  (mapv #(find-average % (classified %)) old-means))

(defn- converged? [^double eta old-means new-means]
  (every? true? (map #(<= (square-distance %1 %2) eta) old-means new-means)))

(defn kmeans [points means eta]
  (let [new-means (update-means (classify points means) means)]
    (if (converged? eta means new-means) new-means (recur points new-means eta))))

(defn points [^doubles xs ^doubles ys ^doubles zs]
  (mapv #(Point. (aget xs %) (aget ys %) (aget zs %)) (range (alength xs))))

(defn means [points ^ints initial] (mapv #(nth points %) initial))

(defn coordinates ^doubles [means]
  (double-array (mapcat (fn [^Point p] [(.-x p) (.-y p) (.-z p)]) means)))
