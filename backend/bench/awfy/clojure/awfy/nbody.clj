;; Port of Are We Fast Yet's NBody (benchmarks/Java/src/NBody.java and nbody/; from the
;; Computer Language Benchmarks Game, revised BSD license, see ../../LICENSE).
(ns awfy.nbody)

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def ^:const pi 3.141592653589793)
(def ^:const solar-mass (* 4.0 pi pi))
(def ^:const days-per-year 365.24)

(definterface IBody
  (^double getX []) (^double getY []) (^double getZ [])
  (^double getVX []) (^double getVY []) (^double getVZ []) (^double getMass [])
  (setX [^double v]) (setY [^double v]) (setZ [^double v])
  (setVX [^double v]) (setVY [^double v]) (setVZ [^double v])
  (offsetMomentum [^double px ^double py ^double pz]))

(deftype Body [^:unsynchronized-mutable ^double x ^:unsynchronized-mutable ^double y
               ^:unsynchronized-mutable ^double z ^:unsynchronized-mutable ^double vx
               ^:unsynchronized-mutable ^double vy ^:unsynchronized-mutable ^double vz ^double mass]
  IBody
  (getX [_] x) (getY [_] y) (getZ [_] z)
  (getVX [_] vx) (getVY [_] vy) (getVZ [_] vz) (getMass [_] mass)
  (setX [_ v] (set! x v) nil) (setY [_ v] (set! y v) nil) (setZ [_ v] (set! z v) nil)
  (setVX [_ v] (set! vx v) nil) (setVY [_ v] (set! vy v) nil) (setVZ [_ v] (set! vz v) nil)
  (offsetMomentum [_ px py pz]
    (set! vx (- 0.0 (/ px solar-mass)))
    (set! vy (- 0.0 (/ py solar-mass)))
    (set! vz (- 0.0 (/ pz solar-mass)))
    nil))

;; (a function with primitive parameters takes at most four; this one runs five times a run)
(defn- body ^Body [x y z vx vy vz mass]
  (Body. (double x) (double y) (double z) (* (double vx) days-per-year) (* (double vy) days-per-year)
         (* (double vz) days-per-year) (* (double mass) solar-mass)))

(defn- jupiter []
  (body 4.84143144246472090e+00 -1.16032004402742839e+00 -1.03622044471123109e-01
        1.66007664274403694e-03 7.69901118419740425e-03 -6.90460016972063023e-05 9.54791938424326609e-04))

(defn- saturn []
  (body 8.34336671824457987e+00 4.12479856412430479e+00 -4.03523417114321381e-01
        -2.76742510726862411e-03 4.99852801234917238e-03 2.30417297573763929e-05 2.85885980666130812e-04))

(defn- uranus []
  (body 1.28943695621391310e+01 -1.51111514016986312e+01 -2.23307578892655734e-01
        2.96460137564761618e-03 2.37847173959480950e-03 -2.96589568540237556e-05 4.36624404335156298e-05))

(defn- neptune []
  (body 1.53796971148509165e+01 -2.59193146099879641e+01 1.79258772950371181e-01
        2.68067772490389322e-03 1.62824170038242295e-03 -9.51592254519715870e-05 5.15138902046611451e-05))

(defn- sun [] (body 0.0 0.0 0.0 0.0 0.0 0.0 1.0))

(defn- create-bodies ^objects []
  (let [bodies (object-array [(sun) (jupiter) (saturn) (uranus) (neptune)])
        px (areduce bodies i acc 0.0 (let [b ^Body (aget bodies i)] (+ acc (* (.getVX b) (.getMass b)))))
        py (areduce bodies i acc 0.0 (let [b ^Body (aget bodies i)] (+ acc (* (.getVY b) (.getMass b)))))
        pz (areduce bodies i acc 0.0 (let [b ^Body (aget bodies i)] (+ acc (* (.getVZ b) (.getMass b)))))]
    (.offsetMomentum ^Body (aget bodies 0) px py pz)
    bodies))

(defn- advance [^objects bodies ^double dt]
  (let [n (alength bodies)]
    (dotimes [i n]
      (let [i-body ^Body (aget bodies i)]
        (loop [j (inc i)]
          (when (< j n)
            (let [j-body ^Body (aget bodies j)
                  dx (- (.getX i-body) (.getX j-body))
                  dy (- (.getY i-body) (.getY j-body))
                  dz (- (.getZ i-body) (.getZ j-body))
                  d-squared (+ (* dx dx) (* dy dy) (* dz dz))
                  distance (Math/sqrt d-squared)
                  mag (/ dt (* d-squared distance))]
              (.setVX i-body (- (.getVX i-body) (* dx (.getMass j-body) mag)))
              (.setVY i-body (- (.getVY i-body) (* dy (.getMass j-body) mag)))
              (.setVZ i-body (- (.getVZ i-body) (* dz (.getMass j-body) mag)))
              (.setVX j-body (+ (.getVX j-body) (* dx (.getMass i-body) mag)))
              (.setVY j-body (+ (.getVY j-body) (* dy (.getMass i-body) mag)))
              (.setVZ j-body (+ (.getVZ j-body) (* dz (.getMass i-body) mag)))
              (recur (inc j)))))))
    (dotimes [i n]
      (let [body ^Body (aget bodies i)]
        (.setX body (+ (.getX body) (* dt (.getVX body))))
        (.setY body (+ (.getY body) (* dt (.getVY body))))
        (.setZ body (+ (.getZ body) (* dt (.getVZ body))))))))

(defn- energy ^double [^objects bodies]
  (let [n (alength bodies)]
    (loop [i 0 e 0.0]
      (if (< i n)
        (let [i-body ^Body (aget bodies i)
              e (+ e (* 0.5 (.getMass i-body)
                        (+ (* (.getVX i-body) (.getVX i-body))
                           (* (.getVY i-body) (.getVY i-body))
                           (* (.getVZ i-body) (.getVZ i-body)))))
              e (double (loop [j (inc i) e e]
                  (if (< j n)
                    (let [j-body ^Body (aget bodies j)
                          dx (- (.getX i-body) (.getX j-body))
                          dy (- (.getY i-body) (.getY j-body))
                          dz (- (.getZ i-body) (.getZ j-body))
                          distance (Math/sqrt (+ (* dx dx) (* dy dy) (* dz dz)))]
                      (recur (inc j) (- e (/ (* (.getMass i-body) (.getMass j-body)) distance))))
                    e)))]
          (recur (inc i) e))
        e))))

(defn- verify-result [^double result ^long inner-iterations]
  (cond
    (== inner-iterations 250000) (== result -0.1690859889909308)
    (== inner-iterations 1) (== result -0.16907495402506745)
    :else (do (println (str "No verification result for " inner-iterations " found"))
              (println (str "Result is: " result))
              false)))

(defn make []
  (fn [^long inner-iterations]
    (let [system (create-bodies)]
      (dotimes [_ inner-iterations]
        (advance system 0.01))
      (verify-result (energy system) inner-iterations))))
