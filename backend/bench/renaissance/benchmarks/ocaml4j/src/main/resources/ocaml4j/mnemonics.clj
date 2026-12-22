;; The mnemonics workloads in Clojure: a port of Renaissance v0.16.2's MnemonicsCoderWithStream
;; (benchmarks/jdk-streams; Copyright 2019, Charles University in Prague, Johannes Kepler
;; University Linz, Università della Svizzera italiana, Universidad Privada Boliviana; MIT
;; License, see LICENSE.MIT in backend/bench/renaissance) with Clojure's persistent collections.
;; As the original, the map from digit strings to words is rebuilt on every call of encode.
(ns ocaml4j.mnemonics)

(set! *warn-on-reflection* true)

(def ^:private mnemonics
  {\2 "ABC" \3 "DEF" \4 "GHI" \5 "JKL" \6 "MNO" \7 "PQRS" \8 "TUV" \9 "WXYZ"})

;; \A ... \Z to \2 ... \9
(def ^:private char-code
  (into {} (for [[digit letters] mnemonics, letter letters] [letter digit])))

;; "Java" -> "5282"
(defn- word-code ^String [^String word]
  (let [sb (StringBuilder. (.length word))]
    (doseq [c word] (.append sb (char (char-code (Character/toUpperCase (char c))))))
    (.toString sb)))

;; digit strings to the words that represent them
(defn- words-for-num [words] (group-by word-code words))

(declare encode)

(defn- phrases [words ^String number current ^String x]
  (let [intermediate (encode words (subs number 0 (- (.length number) (.length x)))
                             (into #{} (map #(str x %)) current))]
    (if (= (.length x) (.length number))
      #{x}
      (into #{} (map #(str % " " x)) intermediate))))

(defn- candidates [words ^String number]
  (for [[^String code ws] (words-for-num words) :when (.endsWith number code), w ws] w))

(defn encode [words ^String number current]
  (into #{} (mapcat #(phrases words number current %)) (candidates words number)))

(defn translate [words number] (encode words number #{}))

;; par-mnemonics: the words ending the number are encoded in parallel (futures on Clojure's
;; agent pool)
(defn parallel-translate [words number]
  (->> (candidates words number)
       (mapv #(future (phrases words number #{} %)))
       (into #{} (mapcat deref))))
