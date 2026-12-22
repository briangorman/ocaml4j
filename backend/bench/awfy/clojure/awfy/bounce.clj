;; Port of Are We Fast Yet's Bounce (benchmarks/Java/src/Bounce.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.bounce
  (:require [awfy.som :as som]
            [awfy.benchmark :as b])
  (:import [awfy.som Random]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(definterface IBall
  (^boolean bounce []))

(deftype Ball [^:unsynchronized-mutable ^long x ^:unsynchronized-mutable ^long y
               ^:unsynchronized-mutable ^long x-vel ^:unsynchronized-mutable ^long y-vel]
  IBall
  (bounce [_]
    (let [x-limit 500
          y-limit 500]
      (set! x (+ x x-vel))
      (set! y (+ y y-vel))
      (let [b1 (if (> x x-limit) (do (set! x x-limit) (set! x-vel (- 0 (Math/abs x-vel))) true) false)
            b2 (if (< x 0) (do (set! x 0) (set! x-vel (Math/abs x-vel)) true) false)
            b3 (if (> y y-limit) (do (set! y y-limit) (set! y-vel (- 0 (Math/abs y-vel))) true) false)
            b4 (if (< y 0) (do (set! y 0) (set! y-vel (Math/abs y-vel)) true) false)]
        (or b1 b2 b3 b4)))))

(defn- ball ^Ball [^Random random]
  (let [x (rem (.next random) 500)
        y (rem (.next random) 500)
        x-vel (- (rem (.next random) 300) 150)
        y-vel (- (rem (.next random) 300) 150)]
    (Ball. x y x-vel y-vel)))

(defn- benchmark []
  (let [random (som/random)
        ball-count 100
        balls (object-array ball-count)]
    (dotimes [i ball-count]
      (aset balls i (ball random)))
    (loop [i 0 bounces 0]
      (if (< i 50)
        (recur (inc i) (long (areduce balls j acc bounces (if (.bounce ^Ball (aget balls j)) (inc acc) acc))))
        bounces))))

(defn make [] (b/inner-loop benchmark (fn [result] (== 1331 (long result)))))
