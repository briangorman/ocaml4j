;; nbody.ml in Clojure: each body a double array [x y z vx vy vz mass], primitive math.
(ns nbody)
(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)
(def ^:const pi 3.141592653589793)
(def ^:const solar-mass (* 4.0 pi pi))
(def ^:const days 365.24)
(defn advance [^"[[D" bodies ^double dt]
  (let [n (alength bodies)]
    (dotimes [i n]
      (let [^doubles b (aget bodies i)]
        (loop [j (inc i)]
          (when (< j n)
            (let [^doubles c (aget bodies j)
                  dx (- (aget b 0) (aget c 0)) dy (- (aget b 1) (aget c 1)) dz (- (aget b 2) (aget c 2))
                  dist2 (+ (* dx dx) (* dy dy) (* dz dz))
                  mag (/ dt (* dist2 (Math/sqrt dist2)))
                  bm (* (aget b 6) mag) cm (* (aget c 6) mag)]
              (aset b 3 (- (aget b 3) (* dx cm))) (aset b 4 (- (aget b 4) (* dy cm))) (aset b 5 (- (aget b 5) (* dz cm)))
              (aset c 3 (+ (aget c 3) (* dx bm))) (aset c 4 (+ (aget c 4) (* dy bm))) (aset c 5 (+ (aget c 5) (* dz bm)))
              (recur (inc j)))))))
    (dotimes [i n]
      (let [^doubles b (aget bodies i)]
        (aset b 0 (+ (aget b 0) (* dt (aget b 3))))
        (aset b 1 (+ (aget b 1) (* dt (aget b 4))))
        (aset b 2 (+ (aget b 2) (* dt (aget b 5))))))))
(defn energy ^double [^"[[D" bodies]
  (let [n (alength bodies)]
    (loop [i 0 e 0.0]
      (if (< i n)
        (let [^doubles b (aget bodies i)
              e (+ e (* 0.5 (aget b 6) (+ (* (aget b 3) (aget b 3)) (* (aget b 4) (aget b 4)) (* (aget b 5) (aget b 5)))))
              e (double (loop [j (inc i) e e]
                  (if (< j n)
                    (let [^doubles c (aget bodies j)
                          dx (- (aget b 0) (aget c 0)) dy (- (aget b 1) (aget c 1)) dz (- (aget b 2) (aget c 2))]
                      (recur (inc j) (- e (/ (* (aget b 6) (aget c 6)) (Math/sqrt (+ (* dx dx) (* dy dy) (* dz dz)))))))
                    e)))]
          (recur (inc i) e))
        e))))
(defn offset-momentum [^"[[D" bodies]
  (let [px (areduce bodies i s 0.0 (let [^doubles b (aget bodies i)] (+ s (* (aget b 3) (aget b 6)))))
        py (areduce bodies i s 0.0 (let [^doubles b (aget bodies i)] (+ s (* (aget b 4) (aget b 6)))))
        pz (areduce bodies i s 0.0 (let [^doubles b (aget bodies i)] (+ s (* (aget b 5) (aget b 6)))))
        ^doubles s (aget bodies 0)]
    (aset s 3 (/ (- (double px)) solar-mass)) (aset s 4 (/ (- (double py)) solar-mass)) (aset s 5 (/ (- (double pz)) solar-mass))))
(defn system []
  (into-array
   (map double-array
        [[0 0 0 0 0 0 solar-mass]
         [4.84143144246472090e+00 -1.16032004402742839e+00 -1.03622044471123109e-01
          (* 1.66007664274403694e-03 days) (* 7.69901118419740425e-03 days) (* -6.90460016972063023e-05 days)
          (* 9.54791938424326609e-04 solar-mass)]
         [8.34336671824457987e+00 4.12479856412430479e+00 -4.03523417114321381e-01
          (* -2.76742510726862411e-03 days) (* 4.99852801234917238e-03 days) (* 2.30417297573763929e-05 days)
          (* 2.85885980666130812e-04 solar-mass)]
         [1.28943695621391310e+01 -1.51111514016986312e+01 -2.23307578892655734e-01
          (* 2.96460137564761618e-03 days) (* 2.37847173959480950e-03 days) (* -2.96589568540237556e-05 days)
          (* 4.36624404335156298e-05 solar-mass)]
         [1.53796971148509165e+01 -2.59193146099879641e+01 1.79258772950371181e-01
          (* 2.68067772490389322e-03 days) (* 1.62824170038242295e-03 days) (* -9.51592254519715870e-05 days)
          (* 5.15138902046611451e-05 solar-mass)]])))
(bench/run
 (fn []
   (let [bodies (system)]
     (offset-momentum bodies)
     (let [e0 (energy bodies)]
       (dotimes [_ 200000] (advance bodies 0.01))
       (format "%.9f\n%.9f\n" e0 (energy bodies))))))
