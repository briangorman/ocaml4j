(ns parallelwordcount
  (:import (java.util HashMap Map$Entry)
           (java.util.concurrent Callable FutureTask)
           (java.util.function Function)))
(set! *warn-on-reflection* true)

(definterface MutableCount
  (^void addCount [^long amount])
  (^long countValue []))

(deftype Counter [^:unsynchronized-mutable ^long value]
  MutableCount
  (addCount [_ amount] (set! value (+ value amount)))
  (countValue [_] value))

(def ^:private new-counter
  (reify Function
    (apply [_ _] (Counter. 0))))

(defn add-count! [^HashMap counts word ^long amount]
  (.addCount ^MutableCount (.computeIfAbsent counts word new-counter) amount))

(defn count-slice ^HashMap [^objects corpus ^long lo ^long hi]
  (let [counts (HashMap. 512)]
    (loop [i lo]
      (when (< i hi)
        (add-count! counts (aget corpus i) 1)
        (recur (inc i))))
    counts))

(let [workers (Long/parseLong (or (System/getenv "BENCH_WORKERS") "1"))
      _ (when-not (#{1 2 4} workers) (throw (IllegalArgumentException. "BENCH_WORKERS")))
      ^objects words (into-array String (map #(str "word" %) (range 512)))
      corpus (object-array 524288)
      slice (quot (alength corpus) workers)]
  (loop [i 0 state 1]
    (when (< i (alength corpus))
      (let [next-state (bit-and (+ (* state 1664525) 1013904223) 0xFFFFFF)
            index (unsigned-bit-shift-right next-state 15)]
        (aset corpus i (aget words (if (< index 256) (bit-and index 15) (+ (- index 256) 16))))
        (recur (inc i) next-state))))
  (bench/run
   (fn []
     (let [tasks (mapv (fn [i]
                         (let [lo (* (long i) slice)
                               task (FutureTask. ^Callable (fn [] (count-slice corpus lo (+ lo slice))))]
                           (.start (Thread. task))
                           task))
                       (range workers))
           totals (HashMap. 512)]
       (doseq [^FutureTask task tasks
               ^Map$Entry entry (.entrySet ^HashMap (.get task))]
         (add-count! totals (.getKey entry) (.countValue ^MutableCount (.getValue entry))))
       (loop [i 0 count 0 checksum 0]
         (if (< i (alength words))
           (let [^MutableCount counter (.get totals (aget words i))
                 n (if (nil? counter) 0 (.countValue counter))]
             (recur (inc i) (+ count n) (+ checksum (* (inc i) n))))
           (str (.size totals) " " count " " checksum "\n")))))))
