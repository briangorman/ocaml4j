;; Port of Are We Fast Yet's DeltaBlue (benchmarks/Java/src/DeltaBlue.java and deltablue/),
;; derived from Mario Wolczko's Smalltalk version of the DeltaBlue constraint solver; see
;; ../../LICENSE.
;;
;; The constraint classes are deftypes behind one interface; what Java's abstract classes share
;; (satisfy, inputsKnown) and the planner's methods are functions. Directions are keywords.
(ns awfy.deltablue
  (:require [awfy.som :as som])
  (:import [awfy.som CustomHash Vector]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(deftype Sym [^long hash]
  CustomHash
  (customHash [_] hash))

(def absolute-strongest (Sym. 0))
(def required-sym (Sym. 1))
(def strong-preferred (Sym. 2))
(def preferred (Sym. 3))
(def strong-default (Sym. 4))
(def default-sym (Sym. 5))
(def weak-default (Sym. 6))
(def absolute-weakest-sym (Sym. 7))

(deftype Strength [^long arithmetic-value symbolic-value])

(defn- stronger? [^Strength a ^Strength b] (< (.arithmetic-value a) (.arithmetic-value b)))
(defn- weaker? [^Strength a ^Strength b] (> (.arithmetic-value a) (.arithmetic-value b)))
(defn- same-as? [^Strength a ^Strength b] (== (.arithmetic-value a) (.arithmetic-value b)))
(defn- weakest ^Strength [^Strength a ^Strength s] (if (weaker? s a) s a))

(def ^:private ^awfy.som.Dictionary strength-table
  (doto (som/identity-dictionary)
    (.atPut absolute-strongest -10000)
    (.atPut required-sym -800)
    (.atPut strong-preferred -600)
    (.atPut preferred -400)
    (.atPut strong-default -200)
    (.atPut default-sym 0)
    (.atPut weak-default 500)
    (.atPut absolute-weakest-sym 10000)))

(def ^:private ^awfy.som.Dictionary strength-constant
  (let [c (som/identity-dictionary)]
    (.forEach ^Vector (.getKeys strength-table)
              (fn [key] (.atPut c key (Strength. (long (.at strength-table key)) key))))
    c))

(defn- strength-of ^Strength [sym] (.at strength-constant sym))

(def ^:private ^Strength absolute-weakest (strength-of absolute-weakest-sym))
(def ^:private ^Strength required (strength-of required-sym))

(definterface IVariable
  (^long getValue []) (setValue [^long v])
  (getConstraints [])
  (getDeterminedBy []) (setDeterminedBy [c])
  (^long getMark []) (setMark [^long m])
  (getWalkStrength []) (setWalkStrength [s])
  (^boolean getStay []) (setStay [^boolean s])
  (addConstraint [c])
  (removeConstraint [c]))

(deftype Variable [^:unsynchronized-mutable ^long value ^Vector constraints
                   ^:unsynchronized-mutable determined-by ^:unsynchronized-mutable ^long mark
                   ^:unsynchronized-mutable walk-strength ^:unsynchronized-mutable stay]
  IVariable
  (getValue [_] value) (setValue [_ v] (set! value v) nil)
  (getConstraints [_] constraints)
  (getDeterminedBy [_] determined-by) (setDeterminedBy [_ c] (set! determined-by c) nil)
  (getMark [_] mark) (setMark [_ m] (set! mark m) nil)
  (getWalkStrength [_] walk-strength) (setWalkStrength [_ s] (set! walk-strength s) nil)
  (getStay [_] (boolean stay)) (setStay [_ s] (set! stay s) nil)
  (addConstraint [_ c] (.append constraints c))
  (removeConstraint [_ c]
    (.remove constraints c)
    (when (identical? determined-by c)
      (set! determined-by nil))
    nil))

(defn- variable ^Variable [] (Variable. 0 (som/vector 2) nil 0 absolute-weakest true))
(defn- variable-value ^Variable [^long v] (doto (variable) (.setValue v)))

(definterface IConstraint
  (getStrength [])
  (^boolean isInput [])
  (^boolean isSatisfied [])
  (addToGraph [])
  (removeFromGraph [])
  (chooseMethod [^long mark])
  (execute [])
  (inputsDo [f])
  (^boolean inputsHasOne [f])
  (markUnsatisfied [])
  (getOutput [])
  (recalculate []))

;; UnaryConstraint: an edit constraint is an input, a stay constraint is not; both do nothing
(deftype UnaryConstraint [^Strength strength ^Variable output input? ^:unsynchronized-mutable satisfied]
  IConstraint
  (getStrength [_] strength)
  (isInput [_] (boolean input?))
  (isSatisfied [_] (boolean satisfied))
  (addToGraph [this]
    (.addConstraint output this)
    (set! satisfied false)
    nil)
  (removeFromGraph [this]
    (when output
      (.removeConstraint output this))
    (set! satisfied false)
    nil)
  (chooseMethod [_ mark]
    (set! satisfied (and (not (== (.getMark output) mark))
                         (stronger? strength (.getWalkStrength output))))
    nil)
  (execute [_] nil)
  (inputsDo [_ f] nil)
  (inputsHasOne [_ f] false)
  (markUnsatisfied [_] (set! satisfied false) nil)
  (getOutput [_] output)
  (recalculate [this]
    (.setWalkStrength output strength)
    (.setStay output (not input?))
    (when (.getStay output)
      (.execute this))
    nil))

;; BinaryConstraint.chooseMethod
(defn- choose-direction [^Strength strength ^Variable v1 ^Variable v2 ^long mark]
  (cond
    (== (.getMark v1) mark)
    (when (and (not (== (.getMark v2) mark)) (stronger? strength (.getWalkStrength v2))) :forward)
    (== (.getMark v2) mark)
    (when (and (not (== (.getMark v1) mark)) (stronger? strength (.getWalkStrength v1))) :backward)
    (weaker? (.getWalkStrength v1) (.getWalkStrength v2))
    (when (stronger? strength (.getWalkStrength v1)) :backward)
    :else
    (when (stronger? strength (.getWalkStrength v2)) :forward)))

(deftype EqualityConstraint [^Strength strength ^Variable v1 ^Variable v2 ^:unsynchronized-mutable direction]
  IConstraint
  (getStrength [_] strength)
  (isInput [_] false)
  (isSatisfied [_] (some? direction))
  (addToGraph [this]
    (.addConstraint v1 this)
    (.addConstraint v2 this)
    (set! direction nil)
    nil)
  (removeFromGraph [this]
    (when v1 (.removeConstraint v1 this))
    (when v2 (.removeConstraint v2 this))
    (set! direction nil)
    nil)
  (chooseMethod [_ mark] (set! direction (choose-direction strength v1 v2 mark)) nil)
  (execute [_]
    (if (identical? direction :forward)
      (.setValue v2 (.getValue v1))
      (.setValue v1 (.getValue v2))))
  (inputsDo [_ f] (if (identical? direction :forward) (f v1) (f v2)))
  (inputsHasOne [_ f] (boolean (if (identical? direction :forward) (f v1) (f v2))))
  (markUnsatisfied [_] (set! direction nil) nil)
  (getOutput [_] (if (identical? direction :forward) v2 v1))
  (recalculate [this]
    (let [forward? (identical? direction :forward)
          in (if forward? v1 v2)
          out (if forward? v2 v1)]
      (.setWalkStrength out (weakest strength (.getWalkStrength in)))
      (.setStay out (.getStay in))
      (when (.getStay out)
        (.execute this)))
    nil))

(deftype ScaleConstraint [^Strength strength ^Variable v1 ^Variable v2 ^Variable scale ^Variable offset
                          ^:unsynchronized-mutable direction]
  IConstraint
  (getStrength [_] strength)
  (isInput [_] false)
  (isSatisfied [_] (some? direction))
  (addToGraph [this]
    (.addConstraint v1 this)
    (.addConstraint v2 this)
    (.addConstraint scale this)
    (.addConstraint offset this)
    (set! direction nil)
    nil)
  (removeFromGraph [this]
    (when v1 (.removeConstraint v1 this))
    (when v2 (.removeConstraint v2 this))
    (when scale (.removeConstraint scale this))
    (when offset (.removeConstraint offset this))
    (set! direction nil)
    nil)
  (chooseMethod [_ mark] (set! direction (choose-direction strength v1 v2 mark)) nil)
  (execute [_]
    (if (identical? direction :forward)
      (.setValue v2 (+ (* (.getValue v1) (.getValue scale)) (.getValue offset)))
      (.setValue v1 (quot (- (.getValue v2) (.getValue offset)) (.getValue scale)))))
  (inputsDo [_ f]
    (if (identical? direction :forward)
      (do (f v1) (f scale) (f offset))
      (do (f v2) (f scale) (f offset))))
  ;; Java's ScaleConstraint does not override BinaryConstraint.inputsHasOne
  (inputsHasOne [_ f] (boolean (if (identical? direction :forward) (f v1) (f v2))))
  (markUnsatisfied [_] (set! direction nil) nil)
  (getOutput [_] (if (identical? direction :forward) v2 v1))
  (recalculate [this]
    (let [forward? (identical? direction :forward)
          in (if forward? v1 v2)
          out (if forward? v2 v1)]
      (.setWalkStrength out (weakest strength (.getWalkStrength in)))
      (.setStay out (and (.getStay in) (.getStay scale) (.getStay offset)))
      (when (.getStay out)
        (.execute this)))
    nil))

(definterface IPlanner
  (^long newMark []))

(deftype Planner [^:unsynchronized-mutable ^long current-mark]
  IPlanner
  (newMark [_]
    (set! current-mark (inc current-mark))
    current-mark))

(defn- inputs-known? [^IConstraint c ^long mark]
  (not (.inputsHasOne c (fn [^Variable v]
                          (not (or (== (.getMark v) mark) (.getStay v) (nil? (.getDeterminedBy v))))))))

(defn- add-constraints-consuming-to [^Variable v ^Vector coll]
  (let [determining-c (.getDeterminedBy v)]
    (.forEach ^Vector (.getConstraints v)
              (fn [^IConstraint c]
                (when (and (not (identical? c determining-c)) (.isSatisfied c))
                  (.append coll c))))))

(defn- constraints-consuming [^Variable v f]
  (let [determining-c (.getDeterminedBy v)]
    (.forEach ^Vector (.getConstraints v)
              (fn [^IConstraint c]
                (when (and (not (identical? c determining-c)) (.isSatisfied c))
                  (f c))))))

(defn- remove-propagate-from ^Vector [^Variable out]
  (let [unsatisfied (som/vector)
        todo (som/vector-with out)]
    (.setDeterminedBy out nil)
    (.setWalkStrength out absolute-weakest)
    (.setStay out true)
    (while (not (.isEmpty todo))
      (let [^Variable v (.removeFirst todo)]
        (.forEach ^Vector (.getConstraints v)
                  (fn [^IConstraint c]
                    (when-not (.isSatisfied c)
                      (.append unsatisfied c))))
        (constraints-consuming v (fn [^IConstraint c]
                                   (.recalculate c)
                                   (.append todo (.getOutput c))))))
    (.sort unsatisfied (fn [^IConstraint c1 ^IConstraint c2]
                         (if (stronger? (.getStrength c1) (.getStrength c2)) -1 1)))
    unsatisfied))

(declare add-propagate)

(defn- satisfy [^IConstraint c ^long mark planner]
  (.chooseMethod c mark)
  (if (.isSatisfied c)
    (do (.inputsDo c (fn [^Variable in] (.setMark in mark)))
        (let [out ^Variable (.getOutput c)
              overridden (.getDeterminedBy out)]
          (when overridden
            (.markUnsatisfied ^IConstraint overridden))
          (.setDeterminedBy out c)
          (when-not (add-propagate planner c mark)
            (throw (RuntimeException. "Cycle encountered")))
          (.setMark out mark)
          overridden))
    (do (when (same-as? (.getStrength c) required)
          (throw (RuntimeException. "Could not satisfy a required constraint")))
        nil)))

(defn- incremental-add [^Planner planner c]
  (let [mark (.newMark planner)]
    (loop [overridden (satisfy c mark planner)]
      (when overridden
        (recur (satisfy overridden mark planner))))))

(defn- incremental-remove [planner ^IConstraint c]
  (let [out (.getOutput c)]
    (.markUnsatisfied c)
    (.removeFromGraph c)
    (.forEach (remove-propagate-from out) (fn [u] (incremental-add planner u)))))

(defn- add-propagate [planner ^IConstraint c ^long mark]
  (let [todo (som/vector-with c)]
    (loop []
      (if (.isEmpty todo)
        true
        (let [^IConstraint d (.removeFirst todo)]
          (if (== (.getMark ^Variable (.getOutput d)) mark)
            (do (incremental-remove planner c)
                false)
            (do (.recalculate d)
                (add-constraints-consuming-to (.getOutput d) todo)
                (recur))))))))

(defn- add-constraint [planner ^IConstraint c]
  (.addToGraph c)
  (incremental-add planner c)
  c)

(defn- destroy-constraint [planner ^IConstraint c]
  (when (.isSatisfied c)
    (incremental-remove planner c))
  (.removeFromGraph c))

(defn- edit-constraint [v sym planner] (add-constraint planner (UnaryConstraint. (strength-of sym) v true false)))
(defn- stay-constraint [v sym planner] (add-constraint planner (UnaryConstraint. (strength-of sym) v false false)))

(defn- equality-constraint [v1 v2 sym planner]
  (add-constraint planner (EqualityConstraint. (strength-of sym) v1 v2 nil)))

(defn- scale-constraint [src scale offset dest sym planner]
  (add-constraint planner (ScaleConstraint. (strength-of sym) src dest scale offset nil)))

;; a plan: Java's Plan, a Vector of initial capacity 15
(defn- make-plan ^Vector [^Planner planner ^Vector sources]
  (let [mark (.newMark planner)
        plan (som/vector 15)
        todo sources]
    (while (not (.isEmpty todo))
      (let [^IConstraint c (.removeFirst todo)]
        (when (and (not (== (.getMark ^Variable (.getOutput c)) mark)) (inputs-known? c mark))
          (.append plan c)
          (.setMark ^Variable (.getOutput c) mark)
          (add-constraints-consuming-to (.getOutput c) todo))))
    plan))

(defn- extract-plan-from-constraints ^Vector [planner ^Vector constraints]
  (let [sources (som/vector)]
    (.forEach constraints (fn [^IConstraint c]
                            (when (and (.isInput c) (.isSatisfied c))
                              (.append sources c))))
    (make-plan planner sources)))

(defn- execute-plan [^Vector plan]
  (.forEach plan (fn [^IConstraint c] (.execute c))))

(defn- change [planner ^Variable v ^long new-value]
  (let [edit-c (edit-constraint v preferred planner)
        plan (extract-plan-from-constraints planner (som/vector-with edit-c))]
    (dotimes [_ 10]
      (.setValue v new-value)
      (execute-plan plan))
    (destroy-constraint planner edit-c)))

(defn- chain-test [^long n]
  (let [planner (Planner. 1)
        vars (object-array (inc n))]
    (dotimes [i (inc n)]
      (aset vars i (variable)))
    (dotimes [i n]
      (equality-constraint (aget vars i) (aget vars (inc i)) required-sym planner))
    (stay-constraint (aget vars n) strong-default planner)
    (let [edit-c (edit-constraint (aget vars 0) preferred planner)
          plan (extract-plan-from-constraints planner (som/vector-with edit-c))]
      (dotimes [i 100]
        (.setValue ^Variable (aget vars 0) i)
        (execute-plan plan)
        (when-not (== (.getValue ^Variable (aget vars n)) i)
          (throw (RuntimeException. "Chain test failed!"))))
      (destroy-constraint planner edit-c))))

(defn- projection-test [^long n]
  (let [planner (Planner. 1)
        dests (som/vector)
        scale (variable-value 10)
        offset (variable-value 1000)
        [^Variable src ^Variable dst]
        (loop [i 1 src nil dst nil]
          (if (<= i n)
            (let [src (variable-value i)
                  dst (variable-value i)]
              (.append dests dst)
              (stay-constraint src default-sym planner)
              (scale-constraint src scale offset dst required-sym planner)
              (recur (inc i) src dst))
            [src dst]))]
    (change planner src 17)
    (when-not (== (.getValue dst) 1170)
      (throw (RuntimeException. "Projection test 1 failed!")))
    (change planner dst 1050)
    (when-not (== (.getValue src) 5)
      (throw (RuntimeException. "Projection test 2 failed!")))
    (change planner scale 5)
    (dotimes [i (dec n)]
      (when-not (== (.getValue ^Variable (.at dests i)) (+ (* (inc i) 5) 1000))
        (throw (RuntimeException. "Projection test 3 failed!"))))
    (change planner offset 2000)
    (dotimes [i (dec n)]
      (when-not (== (.getValue ^Variable (.at dests i)) (+ (* (inc i) 5) 2000))
        (throw (RuntimeException. "Projection test 4 failed!"))))))

(defn make []
  (fn [^long inner-iterations]
    (chain-test inner-iterations)
    (projection-test inner-iterations)
    true))
