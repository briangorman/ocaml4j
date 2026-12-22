;; Port of the Are We Fast Yet benchmarks' collection library (benchmarks/Java/src/som), based
;; on the SOM class library. Copyright (c) 2001-2016 see AUTHORS.md of
;; https://github.com/smarr/are-we-fast-yet; MIT License, see ../../LICENSE.
;;
;; As in the other ports, the benchmarks use these collections and not Clojure's own. The
;; mutable objects of every port are deftypes behind definterfaces, so that their methods take
;; and return primitives; callers give type hints, and no file has reflective calls or boxed
;; arithmetic (each sets *warn-on-reflection* and *unchecked-math* :warn-on-boxed).
(ns awfy.som
  (:refer-clojure :exclude [random vector set]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def ^:const initial-size 10)

(definterface IRandom
  (^long next []))

(deftype Random [^:unsynchronized-mutable ^long seed]
  IRandom
  (next [_]
    (set! seed (bit-and (+ (* seed 1309) 13849) 65535))
    seed))

(defn random ^awfy.som.Random [] (Random. 74755))

(definterface IVector
  (at [^long idx])
  (atPut [^long idx value])
  (append [elem])
  (^boolean isEmpty [])
  (forEach [f])
  (^boolean hasSome [f])
  (getOne [f])
  (first [])
  (removeFirst [])
  (^boolean remove [obj])
  (removeAll [])
  (^long size [])
  (^long capacity [])
  (sort [c]))

(defn- swap [^objects storage ^long i ^long j]
  (throw (UnsupportedOperationException. "not implemented")))

(deftype Vector [^:unsynchronized-mutable ^objects storage
                 ^:unsynchronized-mutable ^long first-idx
                 ^:unsynchronized-mutable ^long last-idx]
  IVector
  (at [_ idx]
    (when-not (or (nil? storage) (>= idx (alength storage)))
      (aget storage idx)))
  (atPut [_ idx value]
    (cond
      (nil? storage) (set! storage (object-array (max (inc idx) initial-size)))
      (>= idx (alength storage))
      (let [new-length (loop [n (alength storage)] (if (<= n idx) (recur (* n 2)) n))]
        (set! storage (java.util.Arrays/copyOf storage (int new-length)))))
    (aset storage idx value)
    (when (< last-idx (inc idx))
      (set! last-idx (inc idx)))
    nil)
  (append [_ elem]
    (cond
      (nil? storage) (set! storage (object-array initial-size))
      (>= last-idx (alength storage)) (set! storage (java.util.Arrays/copyOf storage (int (* 2 (alength storage))))))
    (aset storage last-idx elem)
    (set! last-idx (inc last-idx))
    nil)
  (isEmpty [_] (== last-idx first-idx))
  (forEach [_ f]
    (loop [i first-idx]
      (when (< i last-idx)
        (f (aget storage i))
        (recur (inc i)))))
  (hasSome [_ f]
    (loop [i first-idx]
      (cond
        (>= i last-idx) false
        (f (aget storage i)) true
        :else (recur (inc i)))))
  (getOne [_ f]
    (loop [i first-idx]
      (when (< i last-idx)
        (let [e (aget storage i)]
          (if (f e) e (recur (inc i)))))))
  (first [this]
    (when-not (.isEmpty this)
      (aget storage first-idx)))
  (removeFirst [this]
    (when-not (.isEmpty this)
      (set! first-idx (inc first-idx))
      (aget storage (dec first-idx))))
  (remove [this obj]
    (if (or (nil? storage) (.isEmpty this))
      false
      (let [new-array (object-array (.capacity this))
            new-last (long-array 1)
            found (boolean-array 1)]
        (.forEach this (fn [it]
                         (if (identical? it obj)
                           (aset found 0 true)
                           (do (aset new-array (aget new-last 0) it)
                               (aset new-last 0 (inc (aget new-last 0)))))))
        (set! storage new-array)
        (set! last-idx (aget new-last 0))
        (set! first-idx 0)
        (aget found 0))))
  (removeAll [_]
    (set! first-idx 0)
    (set! last-idx 0)
    (when storage
      (set! storage (object-array (alength storage))))
    nil)
  (size [_] (- last-idx first-idx))
  (capacity [_] (if (nil? storage) 0 (alength storage)))
  (sort [this c]
    ;; as Java's: its swap is not implemented (it throws), so only sorted ranges sort
    (when (pos? (.size this))
      (letfn [(sort-range [^long i ^long j]
                (let [n (- (inc j) i)]
                  (when (> n 1)
                    (let [di (aget storage i)
                          dj (aget storage j)]
                      (when (pos? (long (c di dj)))
                        (swap storage i j))
                      (when (> n 2)
                        (let [ij (quot (+ i j) 2)
                              dij (aget storage ij)
                              dij (if (<= (long (c di dij)) 0)
                                    (if (pos? (long (c dij dj)))
                                      (do (swap storage j ij) dj)
                                      dij)
                                    (do (swap storage i ij) di))]
                          (when (> n 3)
                            (let [^longs kl (loop [k i l (dec j)]
                                       (let [l (long (loop [l l]
                                                       (if (and (<= k l) (<= (long (c dij (aget storage l))) 0))
                                                         (recur (dec l))
                                                         l)))
                                             k (inc k)
                                             k (long (loop [k k]
                                                       (if (and (<= k l) (<= (long (c (aget storage k) dij)) 0))
                                                         (recur (inc k))
                                                         k)))]
                                         (if (> k l)
                                           (long-array [k l])
                                           (do (swap storage k l) (recur k l)))))]
                              (sort-range i (aget kl 1))
                              (sort-range (aget kl 0) j)))))))))]
        (sort-range first-idx (dec last-idx))))
    nil))

(defn vector
  (^awfy.som.Vector [] (Vector. nil 0 0))
  ;; (not a primitive parameter: a function with one does not keep its return type hint)
  (^awfy.som.Vector [size] (let [size (long size)] (Vector. (when-not (zero? size) (object-array size)) 0 0))))

(defn vector-with ^awfy.som.Vector [elem]
  (let [v ^awfy.som.Vector (vector 1)]
    (.append v elem)
    v))

(definterface ISet
  (^long size [])
  (forEach [f])
  (^boolean hasSome [f])
  (getOne [f])
  (add [obj])
  (collect [f])
  (^boolean contains [obj])
  (removeAll []))

;; a Set compares with =, an identity set with identical?
(deftype Set [^awfy.som.Vector items identity?]
  ISet
  (size [_] (.size items))
  (forEach [_ f] (.forEach items f))
  (hasSome [_ f] (.hasSome items f))
  (getOne [_ f] (.getOne items f))
  (add [this obj]
    (when-not (.contains this obj)
      (.append items obj)))
  (collect [this f]
    (let [coll (vector)]
      (.forEach this (fn [e] (.append coll (f e))))
      coll))
  (contains [this obj]
    (if identity?
      (.hasSome this (fn [e] (identical? e obj)))
      (.hasSome this (fn [e] (= e obj)))))
  (removeAll [_] (.removeAll items)))

(defn set ^awfy.som.Set [] (Set. (vector initial-size) false))
(defn identity-set ^awfy.som.Set [] (Set. (vector initial-size) true))

(definterface CustomHash
  (^long customHash []))

(definterface IEntry
  (^long hash [])
  (key [])
  (value [])
  (setValue [v])
  (next [])
  (setNext [e])
  (^boolean match [^long hash key]))

(deftype Entry [^long hash key ^:unsynchronized-mutable value ^:unsynchronized-mutable next]
  IEntry
  (hash [_] hash)
  (key [_] key)
  (value [_] value)
  (setValue [_ v] (set! value v) nil)
  (next [_] next)
  (setNext [_ e] (set! next e) nil)
  (match [_ h k] (and (== hash h) (= k key))))

(deftype IdEntry [^long hash key ^:unsynchronized-mutable value ^:unsynchronized-mutable next]
  IEntry
  (hash [_] hash)
  (key [_] key)
  (value [_] value)
  (setValue [_ v] (set! value v) nil)
  (next [_] next)
  (setNext [_ e] (set! next e) nil)
  (match [_ h k] (and (== hash h) (identical? k key))))

(defn- hash-of ^long [key]
  (if (nil? key)
    0
    (let [h (int (.customHash ^CustomHash key))]
      (long (bit-xor h (unsigned-bit-shift-right (bit-and h 0xFFFFFFFF) 16))))))

(defn- new-entry [identity? ^long h key value]
  (if identity? (IdEntry. h key value nil) (Entry. h key value nil)))

;; Dictionary.transferEntries and splitBucket: the entries of [old-storage] into [buckets],
;; twice its size
(defn- split-bucket [^objects old-storage ^objects buckets ^long i ^IEntry head]
  (let [old-length (alength old-storage)]
    (loop [^IEntry current head lo-head nil ^IEntry lo-tail nil hi-head nil ^IEntry hi-tail nil]
      (if current
        (if (zero? (bit-and (.hash current) old-length))
          (do (when lo-tail (.setNext lo-tail current))
              (recur (.next current) (or lo-head current) current hi-head hi-tail))
          (do (when hi-tail (.setNext hi-tail current))
              (recur (.next current) lo-head lo-tail (or hi-head current) current)))
        (do (when lo-tail
              (.setNext lo-tail nil)
              (aset buckets i lo-head))
            (when hi-tail
              (.setNext hi-tail nil)
              (aset buckets (+ i old-length) hi-head)))))))

(defn- transfer-entries [^objects old-storage ^objects buckets]
  (dotimes [i (alength old-storage)]
    (let [^IEntry current (aget old-storage i)]
      (when current
        (aset old-storage i nil)
        (if (nil? (.next current))
          (aset buckets (bit-and (.hash current) (dec (alength buckets))) current)
          (split-bucket old-storage buckets i current))))))

(definterface IDictionary
  (^long size [])
  (^boolean isEmpty [])
  (at [key])
  (^boolean containsKey [key])
  (atPut [key value])
  (removeAll [])
  (getKeys [])
  (getValues []))

(deftype Dictionary [^:unsynchronized-mutable ^objects buckets ^:unsynchronized-mutable ^long size identity?]
  IDictionary
  (size [_] size)
  (isEmpty [_] (zero? size))
  (at [_ key]
    (let [h (hash-of key)]
      (loop [e (aget buckets (bit-and (dec (alength buckets)) h))]
        (cond
          (nil? e) nil
          (.match ^IEntry e h key) (.value ^IEntry e)
          :else (recur (.next ^IEntry e))))))
  (containsKey [_ key]
    (let [h (hash-of key)]
      (loop [e (aget buckets (bit-and (dec (alength buckets)) h))]
        (cond
          (nil? e) false
          (.match ^IEntry e h key) true
          :else (recur (.next ^IEntry e))))))
  (atPut [this key value]
    (let [h (hash-of key)
          i (bit-and (dec (alength buckets)) h)
          current (aget buckets i)]
      (if (nil? current)
        (do (aset buckets i (new-entry identity? h key value))
            (set! size (inc size)))
        (loop [^IEntry current current]
          (cond
            (.match current h key) (.setValue current value)
            (nil? (.next current)) (do (set! size (inc size))
                                       (.setNext current (new-entry identity? h key value)))
            :else (recur (.next current)))))
      (when (> size (alength buckets))
        (let [old-storage buckets]
          (set! buckets (object-array (* (alength old-storage) 2)))
          (transfer-entries old-storage buckets)))
      nil))
  (removeAll [_]
    (set! buckets (object-array (alength buckets)))
    (set! size 0)
    nil)
  (getKeys [_]
    (let [^Vector keys (vector size)]
      (dotimes [i (alength buckets)]
        (loop [^IEntry current (aget buckets i)]
          (when current
            (.append keys (.key current))
            (recur (.next current)))))
      keys))
  (getValues [_]
    (let [^Vector values (vector size)]
      (dotimes [i (alength buckets)]
        (loop [^IEntry current (aget buckets i)]
          (when current
            (.append values (.value current))
            (recur (.next current)))))
      values)))

(defn dictionary ^awfy.som.Dictionary [] (Dictionary. (object-array 16) 0 false))
(defn identity-dictionary ^awfy.som.Dictionary [] (Dictionary. (object-array 16) 0 true))
