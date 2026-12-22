;; Port of Are We Fast Yet's Mandelbrot (benchmarks/Java/src/Mandelbrot.java; Copyright (C)
;; 2004-2013 Brent Fulgham, revised BSD license, see ../../LICENSE).
(ns awfy.mandelbrot)

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def ^:private expected
  {1 128, 30 13243, 50 37233, 80 84972, 130 232154, 220 639352, 370 1785368, 500 3233055,
   600 4605659, 750 7201862, 1000 12761391, 1700 36933170, 2800 99817673})

(defn- verify-result [^long result ^long inner-iterations]
  (if-let [e (expected inner-iterations)]
    (== result (long e))
    (do (println (str "No verification result for " inner-iterations " found"))
        (println (str "Result is: " result))
        false)))

;; one loop over the rows and their pixels, ci computed at the start of each row
(defn- mandelbrot ^long [^long size]
  (loop [y 0 x 0 ci (- (/ 0.0 size) 1.0) sum 0 byte-acc 0 bit-num 0]
    (cond
      (>= y size) sum
      (>= x size) (recur (inc y) 0 (- (/ (* 2.0 (inc y)) size) 1.0) sum byte-acc bit-num)
      :else
      (let [cr (- (/ (* 2.0 x) size) 1.5)
            escape (long (loop [zrzr 0.0 zi 0.0 zizi 0.0 z 0]
                     (if (< z 50)
                       (let [zr (+ (- zrzr zizi) cr)
                             zi (+ (* 2.0 zr zi) ci)
                             zrzr (* zr zr)
                             zizi (* zi zi)]
                         (if (> (+ zrzr zizi) 4.0)
                           1
                           (recur zrzr zi zizi (inc z))))
                       0)))
            byte-acc (+ (bit-shift-left byte-acc 1) escape)
            bit-num (inc bit-num)]
        (cond
          (== bit-num 8) (recur y (inc x) ci (+ sum byte-acc) 0 0)
          (== x (dec size)) (recur y (inc x) ci (+ sum (bit-shift-left byte-acc (- 8 bit-num))) 0 0)
          :else (recur y (inc x) ci sum byte-acc bit-num))))))

(defn make []
  (fn [^long inner-iterations]
    (verify-result (mandelbrot inner-iterations) inner-iterations)))
