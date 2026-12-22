;; Port of Are We Fast Yet's harness (benchmarks/Java/src/Harness.java, Run.java and
;; Benchmark.java; MIT License, see ../../LICENSE), with the same arguments and output:
;;   clojure.main -m awfy.harness BENCHMARK [NUM-ITERATIONS [INNER-ITERATIONS]]
;; A benchmark's namespace (awfy.<name in lower case>) has a function make, which returns the
;; benchmark's inner benchmark loop: a function of the inner iterations that verifies the result.
(ns awfy.harness
  (:require [clojure.string :as str]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(defn- benchmark-suite [^String name]
  (if (#{"Bounce" "CD" "DeltaBlue" "Havlak" "Json" "List" "Mandelbrot" "NBody" "Permute" "Queens"
         "Richards" "Sieve" "Storage" "Towers"} name)
    (requiring-resolve (symbol (str "awfy." (str/lower-case name)) "make"))
    (throw (RuntimeException. (str "No benchmark found with the name: " name)))))

(defn -main [& args]
  (when (empty? args)
    (println "Harness benchmark [num-iterations [inner-iter]]")
    (System/exit 1))
  (let [name (first args)
        num-iterations (if (> (count args) 1) (Long/parseLong (nth args 1)) 1)
        inner-iterations (if (> (count args) 2) (Long/parseLong (nth args 2)) 1)
        suite (benchmark-suite name)]
    (println (str "Starting " name " benchmark ..."))
    (let [bench (suite)
          total (loop [i 0 total 0]
                  (if (< i num-iterations)
                    (let [start-time (System/nanoTime)]
                      (when-not (bench inner-iterations)
                        (throw (RuntimeException. "Benchmark failed with incorrect result")))
                      (let [run-time (quot (- (System/nanoTime) start-time) 1000)]
                        (println (str name ": iterations=1 runtime: " run-time "us"))
                        (recur (inc i) (+ total run-time))))
                    total))]
      (println (str name ": iterations=" num-iterations " average: " (quot (long total) (long num-iterations))
                    "us total: " total "us\n"))
      (println)
      (println (str "Total Runtime: " total "us"))
      (flush))))
