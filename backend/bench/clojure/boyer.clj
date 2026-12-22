;; Port of tests/bench/suite/programs/boyer.ml from the OCaml 5.2.1 testsuite
;; (LGPL-2.1 with the OCaml linking exception).
(ns boyer)

;; Variables are numbers. Compound terms are vectors whose first element is the head.
;; The original lemma set is listed in insertion order.
(def rules
  (group-by (comp first first)
    (reverse
      [
       [[:compile 5]
        [:reverse [:codegen [:optimize 5] [:nil]]]]
       [[:eqp 23 24]
        [:equal [:fix 23] [:fix 24]]]
       [[:gt 23 24]
        [:lt 24 23]]
       [[:le 23 24]
        [:ge 24 23]]
       [[:ge 23 24]
        [:le 24 23]]
       [[:boolean 23]
        [:or [:equal 23 [:true]] [:equal 23 [:false]]]]
       [[:iff 23 24]
        [:and [:implies 23 24] [:implies 24 23]]]
       [[:even1 23]
        [:if [:zerop 23] [:true] [:odd [:sub1 23]]]]
       [[:countps_ 11 15]
        [:countps_loop 11 15 [:zero]]]
       [[:fact_ 8]
        [:fact_loop 8 [:one]]]
       [[:reverse_ 23]
        [:reverse_loop 23 [:nil]]]
       [[:divides 23 24]
        [:zerop [:remainder 24 23]]]
       [[:assume_true 21 0]
        [:cons [:cons 21 [:true]] 0]]
       [[:assume_false 21 0]
        [:cons [:cons 21 [:false]] 0]]
       [[:tautology_checker 23]
        [:tautologyp [:normalize 23] [:nil]]]
       [[:falsify 23]
        [:falsify1 [:normalize 23] [:nil]]]
       [[:prime 23]
        [:and [:not [:zerop 23]] [:not [:equal 23 [:add1 [:zero]]]] [:prime1 23 [:sub1 23]]]]
       [[:and 15 16]
        [:if 15 [:if 16 [:true] [:false]] [:false]]]
       [[:or 15 16]
        [:if 15 [:true] [:if 16 [:true] [:false]] [:false]]]
       [[:not 15]
        [:if 15 [:false] [:true]]]
       [[:implies 15 16]
        [:if 15 [:if 16 [:true] [:false]] [:true]]]
       [[:fix 23]
        [:if [:numberp 23] 23 [:zero]]]
       [[:if [:if 0 1 2] 3 4]
        [:if 0 [:if 1 3 4] [:if 2 3 4]]]
       [[:zerop 23]
        [:or [:equal 23 [:zero]] [:not [:numberp 23]]]]
       [[:plus [:plus 23 24] 25]
        [:plus 23 [:plus 24 25]]]
       [[:equal [:plus 0 1] [:zero]]
        [:and [:zerop 0] [:zerop 1]]]
       [[:difference 23 23]
        [:zero]]
       [[:equal [:plus 0 1] [:plus 0 2]]
        [:equal [:fix 1] [:fix 2]]]
       [[:equal [:zero] [:difference 23 24]]
        [:not [:gt 24 23]]]
       [[:equal 23 [:difference 23 24]]
        [:and [:numberp 23] [:or [:equal 23 [:zero]] [:zerop 24]]]]
       [[:meaning [:plus_tree [:append 23 24]] 0]
        [:plus [:meaning [:plus_tree 23] 0] [:meaning [:plus_tree 24] 0]]]
       [[:meaning [:plus_tree [:plus_fringe 23]] 0]
        [:fix [:meaning 23 0]]]
       [[:append [:append 23 24] 25]
        [:append 23 [:append 24 25]]]
       [[:reverse [:append 0 1]]
        [:append [:reverse 1] [:reverse 0]]]
       [[:times 23 [:plus 24 25]]
        [:plus [:times 23 24] [:times 23 25]]]
       [[:times [:times 23 24] 25]
        [:times 23 [:times 24 25]]]
       [[:equal [:times 23 24] [:zero]]
        [:or [:zerop 23] [:zerop 24]]]
       [[:exec [:append 23 24] 15 4]
        [:exec 24 [:exec 23 15 4] 4]]
       [[:mc_flatten 23 24]
        [:append [:flatten 23] 24]]
       [[:member 23 [:append 0 1]]
        [:or [:member 23 0] [:member 23 1]]]
       [[:member 23 [:reverse 24]]
        [:member 23 24]]
       [[:length [:reverse 23]]
        [:length 23]]
       [[:member 0 [:intersect 1 2]]
        [:and [:member 0 1] [:member 0 2]]]
       [[:nth [:zero] 8]
        [:zero]]
       [[:exp 8 [:plus 9 10]]
        [:times [:exp 8 9] [:exp 8 10]]]
       [[:exp 8 [:times 9 10]]
        [:exp [:exp 8 9] 10]]
       [[:reverse_loop 23 24]
        [:append [:reverse 23] 24]]
       [[:reverse_loop 23 [:nil]]
        [:reverse 23]]
       [[:count_list 25 [:sort_lp 23 24]]
        [:plus [:count_list 25 23] [:count_list 25 24]]]
       [[:equal [:append 0 1] [:append 0 2]]
        [:equal 1 2]]
       [[:plus [:remainder 23 24] [:times 24 [:quotient 23 24]]]
        [:fix 23]]
       [[:power_eval [:big_plus 11 8 1] 1]
        [:plus [:power_eval 11 1] 8]]
       [[:power_eval [:big_plus 23 24 8 1] 1]
        [:plus 8 [:plus [:power_eval 23 1] [:power_eval 24 1]]]]
       [[:remainder 24 [:one]]
        [:zero]]
       [[:lt [:remainder 23 24] 24]
        [:not [:zerop 24]]]
       [[:remainder 23 23]
        [:zero]]
       [[:lt [:quotient 8 9] 8]
        [:and [:not [:zerop 8]] [:or [:zerop 9] [:not [:equal 9 [:one]]]]]]
       [[:lt [:remainder 23 24] 23]
        [:and [:not [:zerop 24]] [:not [:zerop 23]] [:not [:lt 23 24]]]]
       [[:power_eval [:power_rep 8 1] 1]
        [:fix 8]]
       [[:power_eval [:big_plus [:power_rep 8 1] [:power_rep 9 1] [:zero] 1] 1]
        [:plus 8 9]]
       [[:gcd 23 24]
        [:gcd 24 23]]
       [[:nth [:append 0 1] 8]
        [:append [:nth 0 8] [:nth 1 [:difference 8 [:length 0]]]]]
       [[:difference [:plus 23 24] 23]
        [:fix 24]]
       [[:difference [:plus 24 23] 23]
        [:fix 24]]
       [[:difference [:plus 23 24] [:plus 23 25]]
        [:difference 24 25]]
       [[:times 23 [:difference 2 22]]
        [:difference [:times 2 23] [:times 22 23]]]
       [[:remainder [:times 23 25] 25]
        [:zero]]
       [[:difference [:plus 1 [:plus 0 2]] 0]
        [:plus 1 2]]
       [[:difference [:add1 [:plus 24 25]] 25]
        [:add1 24]]
       [[:lt [:plus 23 24] [:plus 23 25]]
        [:lt 24 25]]
       [[:lt [:times 23 25] [:times 24 25]]
        [:and [:not [:zerop 25]] [:lt 23 24]]]
       [[:lt 24 [:plus 23 24]]
        [:not [:zerop 23]]]
       [[:gcd [:times 23 25] [:times 24 25]]
        [:times 25 [:gcd 23 24]]]
       [[:value [:normalize 23] 0]
        [:value 23 0]]
       [[:equal [:flatten 23] [:cons 24 [:nil]]]
        [:and [:nlistp 23] [:equal 23 24]]]
       [[:listp [:gother 23]]
        [:listp 23]]
       [[:samefringe 23 24]
        [:equal [:flatten 23] [:flatten 24]]]
       [[:equal [:greatest_factor 23 24] [:zero]]
        [:and [:or [:zerop 24] [:equal 24 [:one]]] [:equal 23 [:zero]]]]
       [[:equal [:greatest_factor 23 24] [:one]]
        [:equal 23 [:one]]]
       [[:numberp [:greatest_factor 23 24]]
        [:not [:and [:or [:zerop 24] [:equal 24 [:one]]] [:not [:numberp 23]]]]]
       [[:times_list [:append 23 24]]
        [:times [:times_list 23] [:times_list 24]]]
       [[:prime_list [:append 23 24]]
        [:and [:prime_list 23] [:prime_list 24]]]
       [[:equal 25 [:times 22 25]]
        [:and [:numberp 25] [:or [:equal 25 [:zero]] [:equal 22 [:one]]]]]
       [[:ge 23 24]
        [:not [:lt 23 24]]]
       [[:equal 23 [:times 23 24]]
        [:or [:equal 23 [:zero]] [:and [:numberp 23] [:equal 24 [:one]]]]]
       [[:remainder [:times 24 23] 24]
        [:zero]]
       [[:equal [:times 0 1] [:one]]
        [:and [:not [:equal 0 [:zero]]] [:not [:equal 1 [:zero]]] [:numberp 0] [:numberp 1] [:equal [:sub1 0] [:zero]] [:equal [:sub1 1] [:zero]]]]
       [[:lt [:length [:delete 23 11]] [:length 11]]
        [:member 23 11]]
       [[:sort2 [:delete 23 11]]
        [:delete 23 [:sort2 11]]]
       [[:dsort 23]
        [:sort2 23]]
       [[:length [:cons 0 [:cons 1 [:cons 2 [:cons 3 [:cons 4 [:cons 5 6]]]]]]]
        [:plus [:six] [:length 6]]]
       [[:difference [:add1 [:add1 23]] [:two]]
        [:fix 23]]
       [[:quotient [:plus 23 [:plus 23 24]] [:two]]
        [:plus 23 [:quotient 24 [:two]]]]
       [[:sigma [:zero] 8]
        [:quotient [:times 8 [:add1 8]] [:two]]]
       [[:plus 23 [:add1 24]]
        [:if [:numberp 24] [:add1 [:plus 23 24]] [:add1 23]]]
       [[:equal [:difference 23 24] [:difference 25 24]]
        [:if [:lt 23 24] [:not [:lt 24 25]] [:if [:lt 25 24] [:not [:lt 24 23]] [:equal [:fix 23] [:fix 25]]]]]
       [[:meaning [:plus_tree [:delete 23 24]] 0]
        [:if [:member 23 24] [:difference [:meaning [:plus_tree 24] 0] [:meaning 23 0]] [:meaning [:plus_tree 24] 0]]]
       [[:times 23 [:add1 24]]
        [:if [:numberp 24] [:plus 23 [:times 23 24] [:fix 23]]]]
       [[:nth [:nil] 8]
        [:if [:zerop 8] [:nil] [:zero]]]
       [[:last [:append 0 1]]
        [:if [:listp 1] [:last 1] [:if [:listp 0] [:cons [:car [:last 0]] 1] 1]]]
       [[:equal [:lt 23 24] 25]
        [:if [:lt 23 24] [:equal [:true] 25] [:equal [:false] 25]]]
       [[:assignment 23 [:append 0 1]]
        [:if [:assignedp 23 0] [:assignment 23 0] [:assignment 23 1]]]
       [[:car [:gother 23]]
        [:if [:listp 23] [:car [:flatten 23]] [:zero]]]
       [[:flatten [:cdr [:gother 23]]]
        [:if [:listp 23] [:cdr [:flatten 23]] [:cons [:zero] [:nil]]]]
       [[:quotient [:times 24 23] 24]
        [:if [:zerop 24] [:zero] [:fix 23]]]
       [[:get 9 [:set 8 21 12]]
        [:if [:eqp 9 8] 21 [:get 9 12]]]
       ])))
(def subst
  '(
    [23 [:f [:plus [:plus 0 1] [:plus 2 [:zero]]]]]
    [24 [:f [:times [:times 0 1] [:plus 2 3]]]]
    [25 [:f [:reverse [:append [:append 0 1] [:nil]]]]]
    [20 [:equal [:plus 0 1] [:difference 23 24]]]
    [22 [:lt [:remainder 0 1] [:member 0 [:length 1]]]]
    ))
(def theorem
  [:implies [:and [:implies 23 24] [:and [:implies 24 25] [:and [:implies 25 20] [:implies 20 22]]]] [:implies 23 22]])

(defn binding-for [index subst]
  (loop [entries (seq subst)]
    (when entries
      (let [[i term] (first entries)]
        (if (= i index) term (recur (next entries)))))))

(defn substitute [subst term]
  (letfn [(visit [current]
            (if (number? current)
              (or (binding-for current subst) term)
              (into [(current 0)] (map visit) (subvec current 1))))]
    (visit term)))

(declare unify)

(defn unify-args [terms patterns subst]
  (when (= (count terms) (count patterns))
    (loop [i 1 subst subst]
      (if (= i (count patterns))
        subst
        (when-let [next-subst (unify (terms i) (patterns i) subst)]
          (recur (inc i) next-subst))))))

(defn unify [term pattern subst]
  (if (number? pattern)
    (if-let [value (binding-for pattern subst)]
      (when (= value term) subst)
      (conj subst [pattern term]))
    (when (and (vector? term) (identical? (term 0) (pattern 0)))
      (unify-args term pattern subst))))

(defn rewrite [term]
  (if (number? term)
    term
    (let [head (term 0)
          rewritten (into [head] (map rewrite) (subvec term 1))]
      (loop [candidates (seq (get rules head))]
        (if candidates
          (let [[left right] (first candidates)]
            (if-let [subst (unify rewritten left ())]
              (rewrite (substitute subst right))
              (recur (next candidates))))
          rewritten)))))

(defn known? [term constant assumptions]
  (or (and (vector? term) (identical? (term 0) constant))
      (some #(= % term) assumptions)))

(defn tautology? [term truths falsehoods]
  (cond
    (known? term :true truths) true
    (known? term :false falsehoods) false
    (and (vector? term) (identical? (term 0) :if) (= (count term) 4))
    (let [[_ test yes no] term]
      (cond
        (known? test :true truths) (tautology? yes truths falsehoods)
        (known? test :false falsehoods) (tautology? no truths falsehoods)
        :else (and (tautology? yes (conj truths test) falsehoods)
                   (tautology? no truths (conj falsehoods test)))))
    :else false))

(bench/run
 (fn []
   (let [proved (loop [i 0 proved true]
                  (if (= i 40)
                    proved
                    (let [success (tautology? (rewrite (substitute subst theorem)) () ())]
                      (recur (inc i) (and success proved)))))]
     (if proved "Proved!\n" "Cannot prove!\n"))))
