;; knucleotide.ml in Clojure: generate the same input, count substrings, and sort all frequencies.
(ns knucleotide
  (:import [java.util Map$Entry HashMap]))
(set! *warn-on-reflection* true)

(defn generate-sequence ^String []
  (let [sequence (char-array 250000)]
    (loop [i 0 state 42]
      (if (< i (alength sequence))
        (let [state (rem (+ (* state 3877) 29573) 139968)
              r (/ (double state) 139968.0)]
          (aset-char sequence i (cond (< r 0.3) \a (< r 0.5) \c (< r 0.7) \g :else \t))
          (recur (inc i) state))
        (String. sequence)))))

(defn frequencies-for [^String sequence ^long k]
  (let [counts (HashMap. 4096)
        end (- (.length sequence) k)]
    (loop [i 0]
      (when (<= i end)
        (let [key (.substring sequence i (+ i k))]
          (if-let [^ints count (.get counts key)]
            (aset-int count 0 (inc (aget count 0)))
            (.put counts key (int-array 1 1))))
        (recur (inc i))))
    (.entrySet counts)))

(defn compare-counts [^Map$Entry a ^Map$Entry b]
  (let [a-count (aget ^ints (.getValue a) 0)
        b-count (aget ^ints (.getValue b) 0)]
    (if (= a-count b-count)
      (.compareTo ^String (.getKey a) ^String (.getKey b))
      (Integer/compare b-count a-count))))

(defn work []
  (let [sequence (generate-sequence)
        result (StringBuilder.)]
    (doseq [k [1 2 3 4 6 12 18]
            ^Map$Entry entry (take 3 (sort compare-counts (frequencies-for sequence k)))]
      (doto result
        (.append ^String (.getKey entry))
        (.append \space)
        (.append (aget ^ints (.getValue entry) 0))
        (.append \newline)))
    (.toString result)))

(bench/run work)
