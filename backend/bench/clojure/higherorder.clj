(ns higherorder
  (:import (clojure.lang IFn$LL)))
(set! *warn-on-reflection* true)

(def ^:const iterations 1000000)
(defn step ^long [^long x ^long bias]
  (bit-and (+ (* x 33) bias) 0xFFFFFF))
(defn first-step ^long [^long x] (step x 17))
(defn second-step ^long [^long x] (step x 29))

(defn known []
  (loop [i 0 state 1]
    (if (< i iterations)
      (recur (inc i) (first-step state))
      state)))

(defn dynamic []
  (loop [i 0 state 1]
    (if (< i iterations)
      (let [^IFn$LL call (if (zero? (bit-and state 128)) first-step second-step)]
        (recur (inc i) (.invokePrim call state)))
      state)))

(defn escaping []
  (let [calls (object-array 256)]
    (dotimes [i (alength calls)]
      (let [bias (+ (* 2 i) 17)]
        (aset calls i (fn ^long [^long x] (step x bias)))))
    (loop [i 0 state 1]
      (if (< i iterations)
        (let [^IFn$LL call (aget calls (bit-and (unsigned-bit-shift-right state 8) 255))]
          (recur (inc i) (.invokePrim call state)))
        state))))

(let [mode (or (System/getenv "BENCH_CALL_MODE") "known")
      work (case mode
             "known" known
             "dynamic" dynamic
             "escaping" escaping
             (throw (IllegalArgumentException. "BENCH_CALL_MODE")))]
  (bench/run #(str mode " " (work) "\n")))
