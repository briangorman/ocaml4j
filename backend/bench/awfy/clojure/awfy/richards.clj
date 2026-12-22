;; Port of Are We Fast Yet's Richards (benchmarks/Java/src/Richards.java and richards/),
;; derived from Mario Wolczko's Smalltalk version; see ../../LICENSE.
(ns awfy.richards
  (:require [awfy.benchmark :as b]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(def ^:const idler 0)
(def ^:const worker 1)
(def ^:const handler-a 2)
(def ^:const handler-b 3)
(def ^:const device-a 4)
(def ^:const device-b 5)
(def ^:const num-types 6)
(def ^:const device-packet-kind 0)
(def ^:const work-packet-kind 1)
(def ^:const data-size 4)

(definterface IPacket
  (getLink []) (setLink [l])
  (^long getIdentity []) (setIdentity [^long i])
  (^long getKind [])
  (^long getDatum []) (setDatum [^long d])
  (^ints getData []))

(deftype Packet [^:unsynchronized-mutable link ^:unsynchronized-mutable ^long identity ^long kind
                 ^:unsynchronized-mutable ^long datum ^ints data]
  IPacket
  (getLink [_] link) (setLink [_ l] (set! link l) nil)
  (getIdentity [_] identity) (setIdentity [_ i] (set! identity i) nil)
  (getKind [_] kind)
  (getDatum [_] datum) (setDatum [_ d] (set! datum d) nil)
  (getData [_] data))

;; RBObject.append: [packet] at the end of the queue [queue-head]
(defn- append [^Packet packet ^Packet queue-head]
  (.setLink packet nil)
  (if (nil? queue-head)
    packet
    (loop [^Packet mouse queue-head]
      (if-let [link (.getLink mouse)]
        (recur link)
        (do (.setLink mouse packet)
            queue-head)))))

(definterface ITask
  (getLink []) (^long getIdentity []) (^long getPriority [])
  (^boolean isTaskHoldingOrWaiting [])
  (setTaskHolding [^boolean b]) (setTaskWaiting [^boolean b])
  (addInputAndCheckPriority [packet old-task])
  (runTask []))

(deftype TaskControlBlock [link ^long identity ^long priority ^:unsynchronized-mutable input
                           ^:unsynchronized-mutable packet-pending
                           ^:unsynchronized-mutable task-waiting
                           ^:unsynchronized-mutable task-holding f handle]
  ITask
  (getLink [_] link)
  (getIdentity [_] identity)
  (getPriority [_] priority)
  (isTaskHoldingOrWaiting [_] (boolean (or task-holding (and (not packet-pending) task-waiting))))
  (setTaskHolding [_ b] (set! task-holding b) nil)
  (setTaskWaiting [_ b] (set! task-waiting b) nil)
  (addInputAndCheckPriority [this packet old-task]
    (if (nil? input)
      (do (set! input packet)
          (set! packet-pending true)
          (if (> priority (.getPriority ^ITask old-task)) this old-task))
      (do (set! input (append packet input))
          old-task)))
  (runTask [_]
    (let [message (if (and packet-pending task-waiting (not task-holding))
                    (let [message input]
                      (set! input (.getLink ^Packet message))
                      (if (nil? input)
                        (do (set! packet-pending false) (set! task-waiting false) (set! task-holding false))
                        (do (set! packet-pending true) (set! task-waiting false) (set! task-holding false)))
                      message)
                    nil)]
      (f message handle))))

;; the task data records
(definterface IDeviceData (getPending []) (setPending [p]))
(deftype DeviceTaskDataRecord [^:unsynchronized-mutable pending]
  IDeviceData
  (getPending [_] pending) (setPending [_ p] (set! pending p) nil))

(definterface IHandlerData (workIn []) (setWorkIn [p]) (deviceIn []) (setDeviceIn [p])
  (workInAdd [p]) (deviceInAdd [p]))
(deftype HandlerTaskDataRecord [^:unsynchronized-mutable work-in ^:unsynchronized-mutable device-in]
  IHandlerData
  (workIn [_] work-in) (setWorkIn [_ p] (set! work-in p) nil)
  (deviceIn [_] device-in) (setDeviceIn [_ p] (set! device-in p) nil)
  (workInAdd [_ p] (set! work-in (append p work-in)) nil)
  (deviceInAdd [_ p] (set! device-in (append p device-in)) nil))

(definterface IIdleData (^long getControl []) (setControl [^long c]) (^long getCount []) (setCount [^long c]))
(deftype IdleTaskDataRecord [^:unsynchronized-mutable ^long control ^:unsynchronized-mutable ^long count]
  IIdleData
  (getControl [_] control) (setControl [_ c] (set! control c) nil)
  (getCount [_] count) (setCount [_ c] (set! count c) nil))

(definterface IWorkerData (^long getDestination []) (setDestination [^long d])
  (^long getCount []) (setCount [^long c]))
(deftype WorkerTaskDataRecord [^:unsynchronized-mutable ^long destination ^:unsynchronized-mutable ^long count]
  IWorkerData
  (getDestination [_] destination) (setDestination [_ d] (set! destination d) nil)
  (getCount [_] count) (setCount [_ c] (set! count c) nil))

(definterface IScheduler
  (createDevice [^long identity ^long priority work state])
  (createHandler [^long identity ^long priority work state])
  (createIdler [^long identity ^long priority work state])
  (createWorker [^long identity ^long priority work state])
  (createTask [^long identity ^long priority work state f data])
  (^boolean start [])
  (findTask [^long identity])
  (holdSelf [])
  (queuePacket [packet])
  (release [^long identity])
  (markWaiting [])
  (schedule []))

;; a task state: [packet-pending task-waiting task-holding]
(def ^:private running [false false false])
(def ^:private waiting [false true false])
(def ^:private waiting-with-packet [true true false])

(deftype Scheduler [^:unsynchronized-mutable task-list ^:unsynchronized-mutable current-task
                    ^:unsynchronized-mutable ^long current-task-identity ^objects task-table
                    ^:unsynchronized-mutable ^long queue-packet-count ^:unsynchronized-mutable ^long hold-count]
  IScheduler
  (createDevice [this identity priority work state]
    (.createTask this identity priority work state
                 (fn [work-arg word-arg]
                   (let [data-record ^DeviceTaskDataRecord word-arg]
                     (if (nil? work-arg)
                       (if-let [function-work (.getPending data-record)]
                         (do (.setPending data-record nil)
                             (.queuePacket this function-work))
                         (.markWaiting this))
                       (do (.setPending data-record work-arg)
                           (.holdSelf this)))))
                 (DeviceTaskDataRecord. nil)))
  (createHandler [this identity priority work state]
    (.createTask this identity priority work state
                 (fn [work word]
                   (let [data-record ^HandlerTaskDataRecord word]
                     (when work
                       (if (== work-packet-kind (.getKind ^Packet work))
                         (.workInAdd data-record work)
                         (.deviceInAdd data-record work)))
                     (if-let [work-packet ^Packet (.workIn data-record)]
                       (let [count (.getDatum work-packet)]
                         (if (>= count data-size)
                           (do (.setWorkIn data-record (.getLink work-packet))
                               (.queuePacket this work-packet))
                           (if-let [device-packet ^Packet (.deviceIn data-record)]
                             (do (.setDeviceIn data-record (.getLink device-packet))
                                 (.setDatum device-packet (aget (.getData work-packet) count))
                                 (.setDatum work-packet (inc count))
                                 (.queuePacket this device-packet))
                             (.markWaiting this))))
                       (.markWaiting this))))
                 (HandlerTaskDataRecord. nil nil)))
  (createIdler [this identity priority work state]
    (.createTask this identity priority work state
                 (fn [_ word-arg]
                   (let [data-record ^IdleTaskDataRecord word-arg]
                     (.setCount data-record (dec (.getCount data-record)))
                     (cond
                       (zero? (.getCount data-record)) (.holdSelf this)
                       (zero? (bit-and (.getControl data-record) 1))
                       (do (.setControl data-record (quot (.getControl data-record) 2))
                           (.release this device-a))
                       :else
                       (do (.setControl data-record (bit-xor (quot (.getControl data-record) 2) 53256))
                           (.release this device-b)))))
                 (IdleTaskDataRecord. 1 10000)))
  (createWorker [this identity priority work state]
    (.createTask this identity priority work state
                 (fn [work word]
                   (let [data ^WorkerTaskDataRecord word]
                     (if (nil? work)
                       (.markWaiting this)
                       (let [work ^Packet work]
                         (.setDestination data (if (== handler-a (.getDestination data)) handler-b handler-a))
                         (.setIdentity work (.getDestination data))
                         (.setDatum work 0)
                         (dotimes [i data-size]
                           (.setCount data (inc (.getCount data)))
                           (when (> (.getCount data) 26)
                             (.setCount data 1))
                           (aset (.getData work) i (int (dec (+ 65 (.getCount data))))))
                         (.queuePacket this work)))))
                 (WorkerTaskDataRecord. handler-a 0)))
  (createTask [_ identity priority work state f data]
    (let [[packet-pending task-waiting task-holding] state
          t (TaskControlBlock. task-list identity priority work packet-pending task-waiting task-holding f data)]
      (set! task-list t)
      (aset task-table identity t))
    nil)
  (start [this]
    (.createIdler this idler 0 nil running)
    (let [work-q (Packet. nil worker work-packet-kind 0 (int-array data-size))
          work-q (Packet. work-q worker work-packet-kind 0 (int-array data-size))]
      (.createWorker this worker 1000 work-q waiting-with-packet))
    (let [work-q (Packet. nil device-a device-packet-kind 0 (int-array data-size))
          work-q (Packet. work-q device-a device-packet-kind 0 (int-array data-size))
          work-q (Packet. work-q device-a device-packet-kind 0 (int-array data-size))]
      (.createHandler this handler-a 2000 work-q waiting-with-packet))
    (let [work-q (Packet. nil device-b device-packet-kind 0 (int-array data-size))
          work-q (Packet. work-q device-b device-packet-kind 0 (int-array data-size))
          work-q (Packet. work-q device-b device-packet-kind 0 (int-array data-size))]
      (.createHandler this handler-b 3000 work-q waiting-with-packet))
    (.createDevice this device-a 4000 nil waiting)
    (.createDevice this device-b 5000 nil waiting)
    (.schedule this)
    (and (== queue-packet-count 23246) (== hold-count 9297)))
  (findTask [_ identity]
    (let [t (aget task-table identity)]
      (when (nil? t)
        (throw (RuntimeException. "findTask failed")))
      t))
  (holdSelf [_]
    (set! hold-count (inc hold-count))
    (.setTaskHolding ^ITask current-task true)
    (.getLink ^ITask current-task))
  (queuePacket [this packet]
    (let [t (.findTask this (.getIdentity ^Packet packet))]
      (set! queue-packet-count (inc queue-packet-count))
      (.setLink ^Packet packet nil)
      (.setIdentity ^Packet packet current-task-identity)
      (.addInputAndCheckPriority ^ITask t packet current-task)))
  (release [this identity]
    (let [t ^ITask (.findTask this identity)]
      (.setTaskHolding t false)
      (if (> (.getPriority t) (.getPriority ^ITask current-task)) t current-task)))
  (markWaiting [_]
    (.setTaskWaiting ^ITask current-task true)
    current-task)
  (schedule [_]
    (set! current-task task-list)
    (loop []
      (when current-task
        (let [t ^ITask current-task]
          (if (.isTaskHoldingOrWaiting t)
            (set! current-task (.getLink t))
            (do (set! current-task-identity (.getIdentity t))
                (set! current-task (.runTask t)))))
        (recur)))))

(defn- benchmark []
  (.start (Scheduler. nil nil 0 (object-array num-types) 0 0)))

(defn make [] (b/inner-loop benchmark (fn [result] (boolean result))))
