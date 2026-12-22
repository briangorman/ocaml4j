;; fannkuch.ml in Clojure: the imperative algorithm over long arrays, primitive math.
(ns fannkuch)
(set! *warn-on-reflection* true)
(set! *unchecked-math* :warn-on-boxed)
(defn fannkuch [^long n]
  (let [perm (long-array n) perm1 (long-array (range n)) count (long-array n)]
    (loop [r n maxflips 0 checksum 0 permcount 0]
      (let [r (long (loop [r r] (if (== r 1) r (do (aset count (dec r) r) (recur (dec r))))))]
        (System/arraycopy perm1 0 perm 0 n)
        (let [flips (long (loop [flips 0]
                      (let [k (aget perm 0)]
                        (if (zero? k)
                          flips
                          (do (loop [i 0 j k]
                                (when (< i j)
                                  (let [t (aget perm i)]
                                    (aset perm i (aget perm j)) (aset perm j t) (recur (inc i) (dec j)))))
                              (recur (inc flips)))))))
              maxflips (max maxflips flips)
              checksum (+ checksum (if (zero? (bit-and permcount 1)) flips (- flips)))
              r (long (loop [r r]
                  (if (== r n)
                    -1
                    (let [perm0 (aget perm1 0)]
                      (dotimes [i r] (aset perm1 i (aget perm1 (inc i))))
                      (aset perm1 r perm0)
                      (aset count r (dec (aget count r)))
                      (if (pos? (aget count r)) r (recur (inc r)))))))]
          (if (neg? r)
            [checksum maxflips]
            (recur r maxflips checksum (inc permcount))))))))
(bench/run
 (fn []
   (let [[c m] (fannkuch 10)]
     (str c "\nPfannkuchen(10) = " m "\n"))))
