;; The benchmark driver of bench.ml in Clojure: BENCH_ITERS runs of the work, each iteration's
;; time on stderr ("iter I MS"), the last result on stdout. Loaded before each program.
(ns bench)
(defn run [work]
  (let [iters (Long/parseLong (or (System/getenv "BENCH_ITERS") "10"))]
    (loop [i 1 r ""]
      (if (> i iters)
        (do (print r) (flush))
        (let [t0 (System/nanoTime)
              r (work)]
          (binding [*out* *err*]
            (println (format "iter %d %.3f" i (/ (- (System/nanoTime) t0) 1e6))))
          (recur (inc i) r))))))
