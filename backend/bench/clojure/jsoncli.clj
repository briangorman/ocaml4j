(ns jsoncli
  (:require [bench] [clojure.string :as string])
  (:import [java.nio.file Files Path]))

(def record-pattern #"\{\"group\":([0-9]+),\"score\":([0-9]+),\"active\":(true|false)\}")

(defn aggregate [lines]
  (let [totals (int-array 32)]
    (doseq [line lines]
      (let [[_ group score active] (or (re-matches record-pattern line)
                                       (throw (IllegalArgumentException. (str "Invalid record: " line))))
            index (Integer/parseInt ^String group)
            amount (Integer/parseInt ^String score)]
        (when (and (= active "true") (>= amount 50))
          (aset-int totals index (+ (aget totals index) amount)))))
    (str (string/join "," totals) "\n")))

(let [lines (Files/readAllLines (Path/of (System/getenv "BENCH_JSON_INPUT") (make-array String 0)))]
  (bench/run #(aggregate lines)))
