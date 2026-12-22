;; fib.ml in Clojure (primitive longs).
(ns fib)
(set! *warn-on-reflection* true)
(defn fib ^long [^long n] (if (< n 2) 1 (+ (fib (- n 1)) (fib (- n 2)))))
(bench/run (fn [] (str (fib 30) "\n")))
