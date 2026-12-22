;; Port of Are We Fast Yet's List (benchmarks/Java/src/List.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.list
  (:require [awfy.benchmark :as b]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(definterface IElement
  (^long length [])
  (getVal [])
  (getNext [])
  (setNext [e]))

(deftype Element [v ^:unsynchronized-mutable next]
  IElement
  (length [_] (if (nil? next) 1 (inc (.length ^IElement next))))
  (getVal [_] v)
  (getNext [_] next)
  (setNext [_ e] (set! next e) nil))

(defn- make-list [^long length]
  (when-not (zero? length)
    (let [e (Element. length nil)]
      (.setNext e (make-list (dec length)))
      e)))

(defn- shorter-than? [x y]
  (loop [x-tail x y-tail y]
    (cond
      (nil? y-tail) false
      (nil? x-tail) true
      :else (recur (.getNext ^IElement x-tail) (.getNext ^IElement y-tail)))))

(defn- tail [x y z]
  (if (shorter-than? y x)
    (tail (tail (.getNext ^IElement x) y z)
          (tail (.getNext ^IElement y) z x)
          (tail (.getNext ^IElement z) x y))
    z))

(defn- benchmark []
  (.length ^IElement (tail (make-list 15) (make-list 10) (make-list 6))))

(defn make [] (b/inner-loop benchmark (fn [result] (== 10 (long result)))))
