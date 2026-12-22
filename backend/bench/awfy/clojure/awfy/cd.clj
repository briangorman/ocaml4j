;; Port of Are We Fast Yet's CD (benchmarks/Java/src/CD.java and cd/; Copyright (c) 2001-2016
;; Stefan Marr, MIT License, see ../../LICENSE), a collision detector for aircraft, after the
;; CDx benchmark.
(ns awfy.cd
  (:require [awfy.som :as som])
  (:import [awfy.som Vector]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def ^:const min-x 0.0)
(def ^:const min-y 0.0)
(def ^:const max-x 1000.0)
(def ^:const max-y 1000.0)
(def ^:const min-z 0.0)
(def ^:const max-z 10.0)
(def ^:const proximity-radius 1.0)
(def ^:const good-voxel-size (* proximity-radius 2.0))

(defn- compare-numbers ^long [^double a ^double b]
  (cond
    (== a b) 0
    (< a b) -1
    (> a b) 1
    (== a a) 1
    :else -1))

(deftype Vector2D [^double x ^double y]
  Comparable
  (compareTo [_ other]
    (let [other ^Vector2D other
          result (compare-numbers x (.x other))]
      (if-not (zero? result)
        (int result)
        (int (compare-numbers y (.y other)))))))

(defn- plus2 ^Vector2D [^Vector2D a ^Vector2D b] (Vector2D. (+ (.x a) (.x b)) (+ (.y a) (.y b))))
(defn- minus2 ^Vector2D [^Vector2D a ^Vector2D b] (Vector2D. (- (.x a) (.x b)) (- (.y a) (.y b))))

(deftype Vector3D [^double x ^double y ^double z])

(defn- plus3 ^Vector3D [^Vector3D a ^Vector3D b] (Vector3D. (+ (.x a) (.x b)) (+ (.y a) (.y b)) (+ (.z a) (.z b))))
(defn- minus3 ^Vector3D [^Vector3D a ^Vector3D b] (Vector3D. (- (.x a) (.x b)) (- (.y a) (.y b)) (- (.z a) (.z b))))
(defn- dot ^double [^Vector3D a ^Vector3D b] (+ (* (.x a) (.x b)) (* (.y a) (.y b)) (* (.z a) (.z b))))
(defn- squared-magnitude ^double [a] (dot a a))
(defn- magnitude ^double [a] (Math/sqrt (squared-magnitude a)))
(defn- times ^Vector3D [^Vector3D a ^double amount] (Vector3D. (* (.x a) amount) (* (.y a) amount) (* (.z a) amount)))

(deftype CallSign [^long value]
  Comparable
  (compareTo [_ other]
    (let [o (.value ^CallSign other)]
      (cond (== value o) 0 (< value o) -1 :else 1))))

(deftype Aircraft [^CallSign callsign ^Vector3D position])
(deftype Collision [^CallSign aircraft-a ^CallSign aircraft-b ^Vector3D position])
(deftype Motion [^CallSign callsign ^Vector3D pos-one ^Vector3D pos-two])

(defn- delta ^Vector3D [^Motion m] (minus3 (.pos-two m) (.pos-one m)))

(defn- find-intersection [^Motion m ^Motion other]
  (let [init1 (.pos-one m)
        init2 (.pos-one other)
        vec1 (delta m)
        vec2 (delta other)
        radius proximity-radius
        a (squared-magnitude (minus3 vec2 vec1))]
    (if-not (== a 0.0)
      (let [b (* 2.0 (dot (minus3 init1 init2) (minus3 vec1 vec2)))
            c (+ (* (- radius) radius) (squared-magnitude (minus3 init2 init1)))
            discr (- (* b b) (* 4.0 a c))]
        (when-not (< discr 0.0)
          (let [v1 (/ (- (- b) (Math/sqrt discr)) (* 2.0 a))
                v2 (/ (+ (- b) (Math/sqrt discr)) (* 2.0 a))]
            (when (and (<= v1 v2) (or (and (<= v1 1.0) (<= 1.0 v2))
                                      (and (<= v1 0.0) (<= 0.0 v2))
                                      (and (<= 0.0 v1) (<= v2 1.0))))
              (let [v (if (<= v1 0.0) 0.0 v1)
                    result1 (plus3 init1 (times vec1 v))
                    result2 (plus3 init2 (times vec2 v))
                    ^Vector3D result (times (plus3 result1 result2) 0.5)]
                (when (and (>= (.x result) min-x) (<= (.x result) max-x)
                           (>= (.y result) min-y) (<= (.y result) max-y)
                           (>= (.z result) min-z) (<= (.z result) max-z))
                  result))))))
      (let [dist (magnitude (minus3 init2 init1))]
        (when (<= dist radius)
          (times (plus3 init1 init2) 0.5))))))

;; the red-black tree
(definterface INode
  (key []) (value []) (setValue [v])
  (left []) (setLeft [n]) (right []) (setRight [n]) (parent []) (setParent [n])
  (color []) (setColor [c]))

(deftype Node [key ^:unsynchronized-mutable value ^:unsynchronized-mutable left ^:unsynchronized-mutable right
               ^:unsynchronized-mutable parent ^:unsynchronized-mutable color]
  INode
  (key [_] key) (value [_] value) (setValue [_ v] (set! value v) nil)
  (left [_] left) (setLeft [_ n] (set! left n) nil)
  (right [_] right) (setRight [_ n] (set! right n) nil)
  (parent [_] parent) (setParent [_ n] (set! parent n) nil)
  (color [_] color) (setColor [_ c] (set! color c) nil))

(defn- tree-minimum ^Node [^Node x]
  (loop [current x]
    (if-let [l (.left current)] (recur l) current)))

(defn- successor [^Node x]
  (if-let [r (.right x)]
    (tree-minimum r)
    (loop [x x y (.parent x)]
      (if (and y (identical? x (.right ^Node y)))
        (recur y (.parent ^Node y))
        y))))

(defn- red? [n] (identical? (.color ^Node n) :red))
(defn- black? [n] (identical? (.color ^Node n) :black))

(definterface ITree
  (treeInsert [key value])
  (put [key value])
  (remove [key])
  (get [key])
  (forEach [f])
  (findNode [key])
  (leftRotate [x])
  (rightRotate [y])
  (removeFixup [x x-parent]))

(deftype Entry [key value])

(deftype RedBlackTree [^:unsynchronized-mutable root]
  ITree
  ;; an existing key gets the value: Entry(false, old value); a new one Entry(true, its node)
  (treeInsert [_ key value]
    (loop [y nil x root]
      (if x
        (let [c (.compareTo ^Comparable key (.key ^Node x))]
          (cond
            (neg? c) (recur x (.left ^Node x))
            (pos? c) (recur x (.right ^Node x))
            :else (let [old (.value ^Node x)]
                    (.setValue ^Node x value)
                    (Entry. false old))))
        (let [z (Node. key value nil nil y :red)]
          (cond
            (nil? y) (set! root z)
            (neg? (.compareTo ^Comparable key (.key ^Node y))) (.setLeft ^Node y z)
            :else (.setRight ^Node y z))
          (Entry. true z)))))
  (put [this key value]
    (let [^Entry insertion (.treeInsert this key value)]
      (if-not (.key ^Entry insertion)
        (.value ^Entry insertion)
        (do (loop [^Node x (.value ^Entry insertion)]
              (when (and (not (identical? x root)) (red? (.parent x)))
                (let [^Node xp (.parent x)
                      ^Node xpp (.parent xp)]
                  (if (identical? xp (.left xpp))
                    (let [y (.right xpp)]
                      (if (and y (red? y))
                        (do (.setColor xp :black)
                            (.setColor ^Node y :black)
                            (.setColor xpp :red)
                            (recur xpp))
                        (let [^Node x (if (identical? x (.right xp))
                                        (do (.leftRotate this xp) xp)
                                        x)]
                          (.setColor ^Node (.parent x) :black)
                          (.setColor ^Node (.parent ^Node (.parent x)) :red)
                          (.rightRotate this (.parent ^Node (.parent x)))
                          (recur x))))
                    (let [y (.left xpp)]
                      (if (and y (red? y))
                        (do (.setColor xp :black)
                            (.setColor ^Node y :black)
                            (.setColor xpp :red)
                            (recur xpp))
                        (let [^Node x (if (identical? x (.left xp))
                                        (do (.rightRotate this xp) xp)
                                        x)]
                          (.setColor ^Node (.parent x) :black)
                          (.setColor ^Node (.parent ^Node (.parent x)) :red)
                          (.leftRotate this (.parent ^Node (.parent x)))
                          (recur x))))))))
            (.setColor ^Node root :black)
            nil))))
  (remove [this key]
    (when-let [^Node z (.findNode this key)]
      (let [^Node y (if (or (nil? (.left z)) (nil? (.right z))) z (successor z))
            x (if (.left y) (.left y) (.right y))
            x-parent (if x
                       (do (.setParent ^Node x (.parent y))
                           (.parent ^Node x))
                       (.parent y))]
        (cond
          (nil? (.parent y)) (set! root x)
          (identical? y (.left ^Node (.parent y))) (.setLeft ^Node (.parent y) x)
          :else (.setRight ^Node (.parent y) x))
        (if-not (identical? y z)
          (do (when (black? y)
                (.removeFixup this x x-parent))
              (.setParent y (.parent z))
              (.setColor y (.color z))
              (.setLeft y (.left z))
              (.setRight y (.right z))
              (when (.left z) (.setParent ^Node (.left z) y))
              (when (.right z) (.setParent ^Node (.right z) y))
              (if (.parent z)
                (if (identical? (.left ^Node (.parent z)) z)
                  (.setLeft ^Node (.parent z) y)
                  (.setRight ^Node (.parent z) y))
                (set! root y)))
          (when (black? y)
            (.removeFixup this x x-parent)))
        (.value z))))
  (get [this key]
    (when-let [node (.findNode this key)]
      (.value ^Node node)))
  (forEach [_ f]
    (when root
      (loop [current (tree-minimum root)]
        (when current
          (f (Entry. (.key ^Node current) (.value ^Node current)))
          (recur (successor current))))))
  (findNode [_ key]
    (loop [current root]
      (when current
        (let [c (.compareTo ^Comparable key (.key ^Node current))]
          (cond
            (zero? c) current
            (neg? c) (recur (.left ^Node current))
            :else (recur (.right ^Node current)))))))
  (leftRotate [_ x]
    (let [^Node x x
          ^Node y (.right x)]
      (.setRight x (.left y))
      (when (.left y)
        (.setParent ^Node (.left y) x))
      (.setParent y (.parent x))
      (cond
        (nil? (.parent x)) (set! root y)
        (identical? x (.left ^Node (.parent x))) (.setLeft ^Node (.parent x) y)
        :else (.setRight ^Node (.parent x) y))
      (.setLeft y x)
      (.setParent x y)
      y))
  (rightRotate [_ y]
    (let [^Node y y
          ^Node x (.left y)]
      (.setLeft y (.right x))
      (when (.right x)
        (.setParent ^Node (.right x) y))
      (.setParent x (.parent y))
      (cond
        (nil? (.parent y)) (set! root x)
        (identical? y (.left ^Node (.parent y))) (.setLeft ^Node (.parent y) x)
        :else (.setRight ^Node (.parent y) x))
      (.setRight x y)
      (.setParent y x)
      x))
  (removeFixup [this x x-parent]
    (loop [x x ^Node x-parent x-parent]
      (if (and (not (identical? x root)) (or (nil? x) (black? x)))
        (if (identical? x (.left x-parent))
          (let [^Node w (let [w (.right x-parent)]
                          (if (red? w)
                            (do (.setColor ^Node w :black)
                                (.setColor x-parent :red)
                                (.leftRotate this x-parent)
                                (.right x-parent))
                            w))]
            (if (and (or (nil? (.left w)) (black? (.left w)))
                     (or (nil? (.right w)) (black? (.right w))))
              (do (.setColor w :red)
                  (recur x-parent (.parent x-parent)))
              (let [^Node w (if (or (nil? (.right w)) (black? (.right w)))
                              (do (.setColor ^Node (.left w) :black)
                                  (.setColor w :red)
                                  (.rightRotate this w)
                                  (.right x-parent))
                              w)]
                (.setColor w (.color x-parent))
                (.setColor x-parent :black)
                (when (.right w)
                  (.setColor ^Node (.right w) :black))
                (.leftRotate this x-parent)
                (recur root (.parent ^Node root)))))
          (let [^Node w (let [w (.left x-parent)]
                          (if (red? w)
                            (do (.setColor ^Node w :black)
                                (.setColor x-parent :red)
                                (.rightRotate this x-parent)
                                (.left x-parent))
                            w))]
            (if (and (or (nil? (.right w)) (black? (.right w)))
                     (or (nil? (.left w)) (black? (.left w))))
              (do (.setColor w :red)
                  (recur x-parent (.parent x-parent)))
              (let [^Node w (if (or (nil? (.left w)) (black? (.left w)))
                              (do (.setColor ^Node (.right w) :black)
                                  (.setColor w :red)
                                  (.leftRotate this w)
                                  (.left x-parent))
                              w)]
                (.setColor w (.color x-parent))
                (.setColor x-parent :black)
                (when (.left w)
                  (.setColor ^Node (.left w) :black))
                (.rightRotate this x-parent)
                (recur root (.parent ^Node root))))))
        (when x
          (.setColor ^Node x :black))))
    nil))

(defn- tree ^RedBlackTree [] (RedBlackTree. nil))

;; the collision detector
(defn- in-voxel? [^Vector2D voxel ^Motion motion]
  (if (or (> (.x voxel) max-x) (< (.x voxel) min-x) (> (.y voxel) max-y) (< (.y voxel) min-y))
    false
    (let [^Vector3D init (.pos-one motion)
          ^Vector3D fin (.pos-two motion)
          v-s good-voxel-size
          r (/ proximity-radius 2.0)
          v-x (.x voxel)
          x0 (.x init)
          xv (- (.x fin) (.x init))
          v-y (.y voxel)
          y0 (.y init)
          yv (- (.y fin) (.y init))
          low-x0 (/ (- v-x r x0) xv)
          high-x0 (/ (- (+ v-x v-s r) x0) xv)
          low-x (if (< xv 0.0) high-x0 low-x0)
          high-x (if (< xv 0.0) low-x0 high-x0)
          low-y0 (/ (- v-y r y0) yv)
          high-y0 (/ (- (+ v-y v-s r) y0) yv)
          low-y (if (< yv 0.0) high-y0 low-y0)
          high-y (if (< yv 0.0) low-y0 high-y0)]
      (and (or (and (== xv 0.0) (<= v-x (+ x0 r)) (<= (- x0 r) (+ v-x v-s)))
               (and (<= low-x 1.0) (<= 1.0 high-x))
               (and (<= low-x 0.0) (<= 0.0 high-x))
               (and (<= 0.0 low-x) (<= high-x 1.0)))
           (or (and (== yv 0.0) (<= v-y (+ y0 r)) (<= (- y0 r) (+ v-y v-s)))
               (and (<= low-y 1.0) (<= 1.0 high-y))
               (and (<= low-y 0.0) (<= 0.0 high-y))
               (and (<= 0.0 low-y) (<= high-y 1.0)))
           (or (== xv 0.0) (== yv 0.0)
               (and (<= low-y high-x) (<= high-x high-y))
               (and (<= low-y low-x) (<= low-x high-y))
               (and (<= low-x low-y) (<= high-y high-x)))))))

(def ^:private horizontal (Vector2D. good-voxel-size 0.0))
(def ^:private vertical (Vector2D. 0.0 good-voxel-size))

(defn- put-into-map [^RedBlackTree voxel-map voxel motion]
  (let [array (or (.get voxel-map voxel)
                  (let [array (som/vector)]
                    (.put voxel-map voxel array)
                    array))]
    (.append ^Vector array motion)))

(defn- recurse [^RedBlackTree voxel-map ^RedBlackTree seen next-voxel motion]
  (when (and (in-voxel? next-voxel motion)
             (not (identical? (.put seen next-voxel Boolean/TRUE) Boolean/TRUE)))
    (put-into-map voxel-map next-voxel motion)
    (recurse voxel-map seen (minus2 next-voxel horizontal) motion)
    (recurse voxel-map seen (plus2 next-voxel horizontal) motion)
    (recurse voxel-map seen (minus2 next-voxel vertical) motion)
    (recurse voxel-map seen (plus2 next-voxel vertical) motion)
    (recurse voxel-map seen (minus2 (minus2 next-voxel horizontal) vertical) motion)
    (recurse voxel-map seen (plus2 (minus2 next-voxel horizontal) vertical) motion)
    (recurse voxel-map seen (minus2 (plus2 next-voxel horizontal) vertical) motion)
    (recurse voxel-map seen (plus2 (plus2 next-voxel horizontal) vertical) motion)))

(defn- voxel-hash ^Vector2D [^Vector3D position]
  (let [x-div (long (/ (.x position) good-voxel-size))
        y-div (long (/ (.y position) good-voxel-size))
        x (* good-voxel-size x-div)
        y (* good-voxel-size y-div)]
    (Vector2D. (if (< (.x position) 0.0) (- x good-voxel-size) x)
               (if (< (.y position) 0.0) (- y good-voxel-size) y))))

(defn- draw-motion-on-voxel-map [voxel-map ^Motion motion]
  (recurse voxel-map (tree) (voxel-hash (.pos-one motion)) motion))

(defn- reduce-collision-set ^Vector [^Vector motions]
  (let [voxel-map (tree)
        result (som/vector)]
    (.forEach motions (fn [motion] (draw-motion-on-voxel-map voxel-map motion)))
    (.forEach voxel-map (fn [^Entry e]
                          (when (> (.size ^Vector (.value e)) 1)
                            (.append result (.value e)))))
    result))

(defn- handle-new-frame ^Vector [^RedBlackTree state ^Vector frame]
  (let [motions (som/vector)
        seen (tree)]
    (.forEach frame (fn [^Aircraft aircraft]
                      (let [old-position (.put state (.callsign aircraft) (.position aircraft))
                            new-position (.position aircraft)]
                        (.put seen (.callsign aircraft) Boolean/TRUE)
                        (.append motions (Motion. (.callsign aircraft) (or old-position new-position) new-position)))))
    (let [to-remove (som/vector)]
      (.forEach state (fn [^Entry e]
                        (when-not (.get seen (.key e))
                          (.append to-remove (.key e)))))
      (.forEach to-remove (fn [e] (.remove state e))))
    (let [all-reduced (reduce-collision-set motions)
          collisions (som/vector)]
      (.forEach all-reduced
                (fn [^Vector reduced]
                  (dotimes [i (.size reduced)]
                    (let [motion1 ^Motion (.at reduced i)]
                      (loop [j (inc i)]
                        (when (< j (.size reduced))
                          (let [motion2 ^Motion (.at reduced j)]
                            (when-let [collision (find-intersection motion1 motion2)]
                              (.append collisions (Collision. (.callsign motion1) (.callsign motion2) collision))))
                          (recur (inc j))))))))
      collisions)))

(defn- simulate ^Vector [^Vector aircraft ^double time]
  (let [frame (som/vector)]
    (loop [i 0]
      (when (< i (.size aircraft))
        (.append frame (Aircraft. (.at aircraft i) (Vector3D. time (+ (* (Math/cos time) 2) (* i 3)) 10)))
        (.append frame (Aircraft. (.at aircraft (inc i)) (Vector3D. time (+ (* (Math/sin time) 2) (* i 3)) 10)))
        (recur (+ i 2))))
    frame))

(defn- benchmark ^long [^long num-aircrafts]
  (let [num-frames 200
        aircraft (som/vector)
        state (tree)]
    (dotimes [i num-aircrafts]
      (.append aircraft (CallSign. i)))
    (loop [i 0 actual-collisions 0]
      (if (< i num-frames)
        (let [time (/ i 10.0)
              collisions (handle-new-frame state (simulate aircraft time))]
          (recur (inc i) (+ actual-collisions (.size collisions))))
        actual-collisions))))

(def ^:private expected {1000 14484, 500 14484, 250 10830, 200 8655, 100 4305, 10 390, 2 42})

(defn- verify-result [^long actual-collisions ^long num-aircrafts]
  (if-let [e (expected num-aircrafts)]
    (== actual-collisions (long e))
    (do (println (str "No verification result for " num-aircrafts " found"))
        (println (str "Result is: " actual-collisions))
        false)))

(defn make []
  (fn [^long inner-iterations]
    (verify-result (benchmark inner-iterations) inner-iterations)))
