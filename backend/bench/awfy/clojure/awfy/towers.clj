;; Port of Are We Fast Yet's Towers (benchmarks/Java/src/Towers.java; based on the SOM class
;; library, MIT License, see ../../LICENSE).
(ns awfy.towers
  (:require [awfy.benchmark :as b]))

(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)

(definterface IDisk
  (^long getSize [])
  (getNext [])
  (setNext [d]))

(deftype TowersDisk [^long size ^:unsynchronized-mutable next]
  IDisk
  (getSize [_] size)
  (getNext [_] next)
  (setNext [_ d] (set! next d) nil))

(definterface ITowers
  (^long benchmark [])
  (pushDisk [disk ^long pile])
  (popDiskFrom [^long pile])
  (moveTopDisk [^long from-pile ^long to-pile])
  (buildTowerAt [^long pile ^long disks])
  (moveDisks [^long disks ^long from-pile ^long to-pile]))

(deftype Towers [^:unsynchronized-mutable ^objects piles ^:unsynchronized-mutable ^long moves-done]
  ITowers
  (pushDisk [_ disk pile]
    (let [top (aget piles pile)]
      (when (and top (>= (.getSize ^IDisk disk) (.getSize ^IDisk top)))
        (throw (RuntimeException. "Cannot put a big disk on a smaller one")))
      (.setNext ^IDisk disk top)
      (aset piles pile disk))
    nil)
  (popDiskFrom [_ pile]
    (let [top (aget piles pile)]
      (when (nil? top)
        (throw (RuntimeException. "Attempting to remove a disk from an empty pile")))
      (aset piles pile (.getNext ^IDisk top))
      (.setNext ^IDisk top nil)
      top))
  (moveTopDisk [this from-pile to-pile]
    (.pushDisk this (.popDiskFrom this from-pile) to-pile)
    (set! moves-done (inc moves-done))
    nil)
  (buildTowerAt [this pile disks]
    (loop [i disks]
      (when (>= i 0)
        (.pushDisk this (TowersDisk. i nil) pile)
        (recur (dec i)))))
  (moveDisks [this disks from-pile to-pile]
    (if (== disks 1)
      (.moveTopDisk this from-pile to-pile)
      (let [other-pile (- (- 3 from-pile) to-pile)]
        (.moveDisks this (dec disks) from-pile other-pile)
        (.moveTopDisk this from-pile to-pile)
        (.moveDisks this (dec disks) other-pile to-pile)))
    nil)
  (benchmark [this]
    (set! piles (object-array 3))
    (.buildTowerAt this 0 13)
    (set! moves-done 0)
    (.moveDisks this 13 0 1)
    moves-done))

(defn make []
  (let [t (Towers. nil 0)]
    (b/inner-loop (fn [] (.benchmark t)) (fn [result] (== 8191 (long result))))))
