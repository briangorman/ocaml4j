;; Port of Are We Fast Yet's Havlak (benchmarks/Java/src/Havlak.java and havlak/), Havlak's loop
;; recognition algorithm, from Robert Hundt's "Loop Recognition in C++/Java/Go/Scala"
;; (Copyright 2011 Google Inc., Apache License 2.0; see ../../LICENSE).
(ns awfy.havlak
  (:require [awfy.som :as som])
  (:import [awfy.som CustomHash Dictionary Set Vector]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(deftype BasicBlock [^Vector in-edges ^Vector out-edges ^long name]
  CustomHash
  (customHash [_] name))

(defn- basic-block ^BasicBlock [^long name] (BasicBlock. (som/vector 2) (som/vector 2) name))

(definterface ICfg
  (createNode [^long name])
  (addEdge [edge])
  (^long getNumNodes [])
  (getStartBasicBlock [])
  (getBasicBlocks []))

(deftype ControlFlowGraph [^Vector basic-block-map ^:unsynchronized-mutable start-node ^Vector edge-list]
  ICfg
  (createNode [this name]
    (let [node (or (.at basic-block-map name)
                   (let [node (basic-block name)]
                     (.atPut basic-block-map name node)
                     node))]
      (when (== (.getNumNodes this) 1)
        (set! start-node node))
      node))
  (addEdge [_ edge] (.append edge-list edge))
  (getNumNodes [_] (.size basic-block-map))
  (getStartBasicBlock [_] start-node)
  (getBasicBlocks [_] basic-block-map))

;; BasicBlockEdge
(deftype BasicBlockEdge [from to])

(defn- basic-block-edge [^ControlFlowGraph cfg ^long from-name ^long to-name]
  (let [^BasicBlock from (.createNode cfg from-name)
        ^BasicBlock to (.createNode cfg to-name)
        edge (BasicBlockEdge. from to)]
    (.append ^Vector (.out-edges from) to)
    (.append ^Vector (.in-edges to) from)
    (.addEdge cfg edge)
    edge))

(definterface ILoop
  (addNode [bb])
  (getChildren [])
  (getParent [])
  (^long getNestingLevel [])
  (^boolean isRoot [])
  (setParent [parent])
  (setCounter [^long value])
  (setNestingLevel [^long level])
  (setDepthLevel [^long level])
  (addChildLoop [l]))

(deftype SimpleLoop [^Set basic-blocks ^Set children ^:unsynchronized-mutable parent header is-reducible
                     ^:unsynchronized-mutable is-root ^:unsynchronized-mutable ^long nesting-level
                     ^:unsynchronized-mutable ^long counter ^:unsynchronized-mutable ^long depth-level]
  ILoop
  (addNode [_ bb] (.add basic-blocks bb))
  (getChildren [_] children)
  (getParent [_] parent)
  (getNestingLevel [_] nesting-level)
  (isRoot [_] (boolean is-root))
  (setParent [this p]
    (set! parent p)
    (.addChildLoop ^SimpleLoop parent this))
  (setCounter [_ value] (set! counter value) nil)
  (setNestingLevel [_ level]
    (set! nesting-level level)
    (when (zero? level)
      (set! is-root true))
    nil)
  (setDepthLevel [_ level] (set! depth-level level) nil)
  (addChildLoop [_ l] (.add children l)))

(defn- simple-loop ^SimpleLoop [bb is-reducible]
  (let [l (SimpleLoop. (som/identity-set) (som/identity-set) nil bb is-reducible false 0 0 0)]
    (when bb
      (.addNode l bb))
    l))

(definterface ILsg
  (createNewLoop [bb ^boolean is-reducible])
  (calculateNestingLevel [])
  (^long getNumLoops []))

(defn- calculate-nesting-level-rec [^SimpleLoop lp ^long depth]
  (.setDepthLevel lp depth)
  (.forEach ^Set (.getChildren lp)
            (fn [^SimpleLoop liter]
              (calculate-nesting-level-rec liter (inc depth))
              (.setNestingLevel lp (max (.getNestingLevel lp) (inc (.getNestingLevel liter)))))))

(deftype LoopStructureGraph [^SimpleLoop root ^Vector loops ^:unsynchronized-mutable ^long loop-counter]
  ILsg
  (createNewLoop [_ bb is-reducible]
    (let [l (simple-loop bb is-reducible)]
      (.setCounter l loop-counter)
      (set! loop-counter (inc loop-counter))
      (.append loops l)
      l))
  (calculateNestingLevel [_]
    (.forEach loops (fn [^SimpleLoop liter]
                      (when (and (not (.isRoot liter)) (nil? (.getParent liter)))
                        (.setParent liter root))))
    (calculate-nesting-level-rec root 0))
  (getNumLoops [_] (.size loops)))

(defn- loop-structure-graph ^LoopStructureGraph []
  (let [root (simple-loop nil true)
        loops (som/vector)]
    (.setNestingLevel root 0)
    (.setCounter root 0)
    (.append loops root)
    (LoopStructureGraph. root loops 1)))

(definterface IUnionFindNode
  (initNode [bb ^long dfs-number])
  (findSet [])
  (union [basic-block])
  (getBb [])
  (getParent [])
  (getLoop [])
  (^long getDfsNumber [])
  (setLoop [l]))

(deftype UnionFindNode [^:unsynchronized-mutable parent ^:unsynchronized-mutable bb
                        ^:unsynchronized-mutable loop-of ^:unsynchronized-mutable ^long dfs-number]
  IUnionFindNode
  (initNode [this b n]
    (set! parent this)
    (set! bb b)
    (set! dfs-number n)
    (set! loop-of nil)
    nil)
  (findSet [this]
    (let [node-list (som/vector)
          node (loop [^UnionFindNode node this]
                 (let [^UnionFindNode p (.getParent node)]
                   (if (identical? node p)
                     node
                     (do (when-not (identical? p (.getParent p))
                           (.append node-list node))
                         (recur p)))))]
      ;; as Java's, which sets the path's nodes' parent to this node's parent
      (let [p parent]
        (.forEach node-list (fn [^UnionFindNode iter] (.union iter p))))
      node))
  (union [_ basic-block] (set! parent basic-block) nil)
  (getParent [_] parent)
  (getBb [_] bb)
  (getLoop [_] loop-of)
  (getDfsNumber [_] dfs-number)
  (setLoop [_ l] (set! loop-of l) nil))

(def ^:const unvisited Integer/MAX_VALUE)
(def ^:const max-non-back-preds (* 32 1024))

(definterface IFinder
  (^boolean isAncestor [^long w ^long v])
  (^long doDFS [current-node ^long current])
  (initAllNodes [])
  (identifyEdges [^long size])
  (processEdges [node-w ^long w])
  (findLoops [])
  (stepEProcessNonBackPreds [^long w node-pool work-list x])
  (setLoopAttributes [^long w node-pool lp])
  (stepD [^long w node-pool]))

(deftype HavlakLoopFinder [^ControlFlowGraph cfg ^LoopStructureGraph lsg ^Vector non-back-preds ^Vector back-preds
                           ^Dictionary number ^:unsynchronized-mutable ^long max-size
                           ^:unsynchronized-mutable ^longs header ^:unsynchronized-mutable ^objects type
                           ^:unsynchronized-mutable ^longs last ^:unsynchronized-mutable ^objects nodes]
  IFinder
  (isAncestor [_ w v] (and (<= w v) (<= v (aget last w))))
  (doDFS [this current-node current]
    (.initNode ^UnionFindNode (aget nodes current) current-node current)
    (.atPut number current-node current)
    (let [^Vector outer-blocks (.out-edges ^BasicBlock current-node)
          last-id (long (loop [i 0 last-id current]
                    (if (< i (.size outer-blocks))
                      (let [target (.at outer-blocks i)]
                        (recur (inc i)
                               (if (== (long (.at number target)) unvisited)
                                 (.doDFS this target (inc last-id))
                                 last-id)))
                      last-id)))]
      (aset last current last-id)
      last-id))
  (initAllNodes [this]
    (.forEach ^Vector (.getBasicBlocks cfg) (fn [bb] (.atPut number bb unvisited)))
    (.doDFS this (.getStartBasicBlock cfg) 0)
    nil)
  (identifyEdges [this size]
    (dotimes [w size]
      (aset header w 0)
      (aset type w :bb-nonheader)
      (if-let [node-w (.getBb ^UnionFindNode (aget nodes w))]
        (.processEdges this node-w w)
        (aset type w :bb-dead))))
  (processEdges [this node-w w]
    (let [^BasicBlock node-w node-w]
      (when (pos? (.size ^Vector (.in-edges node-w)))
        (.forEach ^Vector (.in-edges node-w)
                  (fn [node-v]
                    (let [v (long (.at number node-v))]
                      (when-not (== v unvisited)
                        (if (.isAncestor this w v)
                          (.append ^Vector (.at back-preds w) v)
                          (.add ^Set (.at non-back-preds w) v)))))))))
  (findLoops [this]
    (when (.getStartBasicBlock cfg)
      (let [size (.getNumNodes cfg)]
        (.removeAll non-back-preds)
        (.removeAll back-preds)
        (.removeAll number)
        (when (> size max-size)
          (set! header (long-array size))
          (set! type (object-array size))
          (set! last (long-array size))
          (set! nodes (object-array size))
          (set! max-size size))
        (dotimes [i size]
          (.append non-back-preds (som/set))
          (.append back-preds (som/vector))
          (aset nodes i (UnionFindNode. nil nil nil 0)))
        (.initAllNodes this)
        (.identifyEdges this size)
        (aset header 0 0)
        (loop [w (dec size)]
          (when (>= w 0)
            (let [node-pool (som/vector)
                  done (if-let [node-w (.getBb ^UnionFindNode (aget nodes w))]
                         (do (.stepD this w node-pool)
                             (let [work-list (som/vector)]
                               (.forEach node-pool (fn [niter] (.append work-list niter)))
                               (when-not (zero? (.size node-pool))
                                 (aset type w :bb-reducible))
                               (if (loop []
                                     (if (.isEmpty work-list)
                                       false
                                       (let [^UnionFindNode x (.removeFirst work-list)
                                             non-back-size (.size ^Set (.at non-back-preds (.getDfsNumber x)))]
                                         (if (> non-back-size max-non-back-preds)
                                           true
                                           (do (.stepEProcessNonBackPreds this w node-pool work-list x)
                                               (recur))))))
                                 true
                                 (do (when (or (pos? (.size node-pool)) (identical? (aget type w) :bb-self))
                                       (let [lp (.createNewLoop lsg node-w (not (identical? (aget type w) :bb-irreducible)))]
                                         (.setLoopAttributes this w node-pool lp)))
                                     false))))
                         false)]
              (when-not done
                (recur (dec w)))))))))
  (stepEProcessNonBackPreds [this w node-pool work-list x]
    (.forEach ^Set (.at non-back-preds (.getDfsNumber ^UnionFindNode x))
              (fn [iter]
                (let [^UnionFindNode y (aget nodes (long iter))
                      ^UnionFindNode ydash (.findSet y)]
                  (if-not (.isAncestor this w (.getDfsNumber ydash))
                    (do (aset type w :bb-irreducible)
                        (.add ^Set (.at non-back-preds w) (.getDfsNumber ydash)))
                    (when-not (== (.getDfsNumber ydash) w)
                      (when-not (.hasSome ^Vector node-pool (fn [e] (identical? e ydash)))
                        (.append ^Vector work-list ydash)
                        (.append ^Vector node-pool ydash))))))))
  (setLoopAttributes [_ w node-pool lp]
    (.setLoop ^UnionFindNode (aget nodes w) lp)
    (.forEach ^Vector node-pool
              (fn [^UnionFindNode node]
                (aset header (.getDfsNumber node) w)
                (.union node (aget nodes w))
                (if-let [l (.getLoop node)]
                  (.setParent ^SimpleLoop l lp)
                  (.addNode ^SimpleLoop lp (.getBb node))))))
  (stepD [_ w node-pool]
    (.forEach ^Vector (.at back-preds w)
              (fn [v]
                (if-not (== (long v) w)
                  (.append ^Vector node-pool (.findSet ^UnionFindNode (aget nodes (long v))))
                  (aset type w :bb-self))))))

(defn- find-loops [cfg loop-structure]
  (.findLoops (HavlakLoopFinder. cfg loop-structure (som/vector) (som/vector) (som/identity-dictionary) 0
                                 nil nil nil nil)))

;; LoopTesterApp
(defn- build-diamond ^long [cfg ^long start]
  (let [bb0 start]
    (basic-block-edge cfg bb0 (+ bb0 1))
    (basic-block-edge cfg bb0 (+ bb0 2))
    (basic-block-edge cfg (+ bb0 1) (+ bb0 3))
    (basic-block-edge cfg (+ bb0 2) (+ bb0 3))
    (+ bb0 3)))

(defn- build-connect [cfg ^long start ^long end] (basic-block-edge cfg start end))

(defn- build-straight ^long [cfg ^long start ^long n]
  (dotimes [i n]
    (build-connect cfg (+ start i) (+ start i 1)))
  (+ start n))

(defn- build-base-loop ^long [cfg ^long from]
  (let [header (build-straight cfg from 1)
        diamond1 (build-diamond cfg header)
        d11 (build-straight cfg diamond1 1)
        diamond2 (build-diamond cfg d11)
        footer (build-straight cfg diamond2 1)]
    (build-connect cfg diamond2 d11)
    (build-connect cfg diamond1 header)
    (build-connect cfg footer from)
    (build-straight cfg footer 1)))

(defn- construct-simple-cfg [^ControlFlowGraph cfg]
  (.createNode cfg 0)
  (build-base-loop cfg 0)
  (.createNode cfg 1)
  (basic-block-edge cfg 0 2))

(defn- construct-cfg [^ControlFlowGraph cfg ^long par-loops ^long ppar-loops ^long pppar-loops]
  (loop [parlooptrees 0 n 2]
    (when (< parlooptrees par-loops)
      (.createNode cfg (inc n))
      (build-connect cfg 2 (inc n))
      (let [n (long (loop [i 0 n (inc n)]
                (if (< i ppar-loops)
                  (let [top n
                        n (long (loop [j 0 n (build-straight cfg n 1)]
                                  (if (< j pppar-loops)
                                    (recur (inc j) (build-base-loop cfg n))
                                    n)))
                        bottom (build-straight cfg n 1)]
                    (build-connect cfg n top)
                    (recur (inc i) bottom))
                  n)))]
        (build-connect cfg n 1)
        (recur (inc parlooptrees) n)))))

;; (a function with primitive parameters takes at most four)
(defn- main [num-dummy-loops find-loop-iterations par-loops ppar-loops pppar-loops]
  (let [cfg (ControlFlowGraph. (som/vector) nil (som/vector))
        lsg (loop-structure-graph)]
    (.createNode cfg 0)
    (construct-simple-cfg cfg)
    (dotimes [_ (long num-dummy-loops)]
      (find-loops cfg lsg))
    (construct-cfg cfg (long par-loops) (long ppar-loops) (long pppar-loops))
    (find-loops cfg lsg)
    (dotimes [_ (long find-loop-iterations)]
      (find-loops cfg (loop-structure-graph)))
    (.calculateNestingLevel lsg)
    [(.getNumLoops lsg) (.getNumNodes cfg)]))

(def ^:private expected
  {15000 [46602 5213], 1500 [6102 5213], 150 [2052 5213], 15 [1647 5213], 1 [1605 5213]})

(defn- verify-result [r ^long inner-iterations]
  (if-let [e (expected inner-iterations)]
    (= r e)
    (do (println (str "No verification result for " inner-iterations " found"))
        (println (str "Result is: " (r 0) ", " (r 1)))
        false)))

(defn make []
  (fn [^long inner-iterations]
    (verify-result (main inner-iterations 50 10 10 5) inner-iterations)))
