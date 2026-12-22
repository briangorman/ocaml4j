;; spectralnorm.ml in Clojure: double arrays, primitive math.
(ns spectralnorm)
(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)
(defn eval-a ^double [^long i ^long j] (/ 1.0 (double (+ (quot (* (+ i j) (+ i j 1)) 2) i 1))))
(defn a-times-u [^doubles u ^doubles v]
  (let [n (alength v)]
    (dotimes [i n]
      (aset v i (double (loop [j 0 s 0.0] (if (< j n) (recur (inc j) (+ s (* (eval-a i j) (aget u j)))) s)))))))
(defn at-times-u [^doubles u ^doubles v]
  (let [n (alength v)]
    (dotimes [i n]
      (aset v i (double (loop [j 0 s 0.0] (if (< j n) (recur (inc j) (+ s (* (eval-a j i) (aget u j)))) s)))))))
(defn ata-times-u [^doubles u ^doubles v]
  (let [w (double-array (alength u))] (a-times-u u w) (at-times-u w v)))
(bench/run
 (fn []
   (let [n 400
         u (double-array n 1.0)
         v (double-array n)]
     (dotimes [_ 10] (ata-times-u u v) (ata-times-u v u))
     (loop [i 0 vv 0.0 vbv 0.0]
       (if (< i n)
         (recur (inc i) (+ vv (* (aget v i) (aget v i))) (+ vbv (* (aget u i) (aget v i))))
         (format "%.9f\n" (Math/sqrt (/ vbv vv))))))))
