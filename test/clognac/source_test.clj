(ns clognac.source-test
  (:require [clognac.source :as source]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(def BUMP "(when a (if b (if c 1 2)))")
(def TWO-LEVELS "(when a (if b 1 2))")
(defn- long-body [conditionals]
  (str/join "\n" (concat (repeat conditionals "(if a 1 2)") (repeat 70 "x"))))

(defn- unhealthy [& code]
  (mapv (juxt :name :line :reasons) (:unhealthy (source/analyze (apply str code)))))

(deftest unhealthy-functions
  (testing "several bumps, a single one is fine"
    (is (= [["f" 2 {:bumpy 2}]] (unhealthy "(ns a)\n(defn f [] " BUMP BUMP ")")))
    (is (= [] (unhealthy "(defn f [] " BUMP TWO-LEVELS ")"))))
  (testing "two levels are not a bump: a guard in a loop, an optional element of a view"
    (is (= [] (unhealthy "(defn f [] " TWO-LEVELS TWO-LEVELS TWO-LEVELS ")"))))
  (testing "strings, comments and discarded forms are not code"
    (is (= [] (unhealthy "(defn f [] " BUMP " \"" BUMP "\" #_" BUMP ") ; " BUMP)))
    (is (= [] (unhealthy "(comment " BUMP BUMP ")"))))
  (testing "too deep, whatever the metadata before the name"
    (is (= [["g" 1 {:deep 4}]] (unhealthy "(defn- ^:export ^{:doc \"a b\"} g [] (if a (if b (if c (if d 1)))))"))))
  (testing "long, with many conditionals"
    (is (= [["f" 1 {:long 80}]] (unhealthy "(defn f [] " (long-body 10) ")")))
    (is (= [] (unhealthy "(defn f [] " TWO-LEVELS (long-body 7) ")"))))
  (testing "long, with few conditionals but a bump"
    (is (= [["f" 1 {:long 71}]] (unhealthy "(defn f [] " BUMP (long-body 1) ")"))))
  (testing "a def is data: its bumps and its lines do not count, its depth does"
    (is (= [] (unhealthy "(def table [" BUMP BUMP (long-body 10) "])")))
    (is (= [["t" 1 {:deep 4}]] (unhealthy "(def t (if a (if b (if c (if d 1)))))"))))
  (testing "an anonymous function counts in the one that holds it"
    (is (= [["f" 1 {:bumpy 2}]] (unhealthy "(defn f [] #" BUMP " " BUMP ")")))))

(deftest other-thresholds
  (let [nested  #(str "(defn f [] " (str/join (repeat % "(when a ")) "1" (str/join (repeat % ")")) ")")
        tangled "(defn f [] (if (and a (or b c) (or d e)) 1 2))"
        with    (fn [rule threshold code]
                  (binding [source/*thresholds* (assoc source/THRESHOLDS rule threshold)]
                    (map last (unhealthy code))))]
    (testing "the measure stays that of the function"
      (is (= [{:deep 5}] (with :depth 3 (nested 5))))
      (is (= [{:deep 5}] (with :depth 4 (nested 5))))
      (is (= [] (with :depth 5 (nested 5)))))
    (is (= [{:long 80}] (with :lines 79 (str "(defn f [] " (long-body 10) ")"))))
    (is (= [] (with :lines 80 (str "(defn f [] " (long-body 10) ")"))))
    (is (= [{:tangled 4}] (with :operators 3 tangled)))
    (is (= [] (with :operators 4 tangled)))))

(deftest long-tables
  (let [entry     "(when a\n1\n2\n3\n4)"
        row       (fn [n] (str/join "\n" (repeat n (str ":k " entry))))
        rows      (row 15)
        values    (str/join "\n" (repeat 15 entry))
        too-long? (fn [& code] (= [[:long]] (map (comp keys last) (unhealthy "(defn f [] " (apply str code) ")"))))]
    (testing "a map, wherever it is, or a call"
      (doseq [table [["{" rows "}"] ["(let [t {" rows "}] t)"] ["#:a{" rows "}"] ["(merge " values ")"]]]
        (is (not (apply too-long? table)) (first table))))
    (testing "too few entries"
      (is (too-long? "{" (str/join "\n" (repeat 14 ":k (when a\n1\n2\n3\n4\n5)")) "}")))
    (testing "the props of a component"
      (is (too-long? "[view {" rows "}]"))
      (is (too-long? "(let [x 1] [:f> view {" rows "}])")))
    (testing "statements, one after the other"
      (doseq [open ["(do " "(let [x 1] " "(fn [x] " "(try "]]
        (is (too-long? open values ")") open))
      (is (too-long? values)))
    (testing "an entry, or what is around the table, is long on its own"
      (is (too-long? "{" rows " :k (f " (long-body 10) ")}"))
      (is (too-long? "{" (row 30) "}" (long-body 10))))
    (testing "code being typed"
      (is (too-long? "(let) [] () " (long-body 10))))))

(deftest tangled-conditions
  (let [reasons (fn [& code] (into {} (map last) (unhealthy "(defn f [] " (apply str code) ")")))
        tangled "(or a (and b c d))"]
    (testing "the test of any branch"
      (doseq [branch [["(if " " 1 2)"] ["(when-let [x " "] x)"] ["(cond a 1 " " 2)"] ["(cond-> x " " inc)"]]]
        (is (= {:tangled 3} (reasons (first branch) tangled (second branch))) (first branch))))
    (testing "measured by the worst one, not by a longer one that is flat"
      (is (= {:tangled 4} (reasons "(if " tangled " 1 2) (if (or a (and b c d e)) 1 2) (if (and a b c d e f g) 1 2)"))))
    (testing "flat, or short"
      (is (= {} (reasons "(if (and a b c d e) 1 2)")))
      (is (= {} (reasons "(if (or a (and b c)) 1 2)"))))
    (testing "a conditional in the test counts as an operator"
      (is (= {:tangled 3} (reasons "(if (or false (or (< n 10) (pos? (when (even? n) (dec n))))) n (inc n))"))))
    (testing "an anonymous function in the test is read on its own"
      (doseq [f ["#(and (p %) (q %))" "(fn [x] (and (p x) (q x)))"]]
        (is (= {} (reasons "(if (or a b (some " f " xs)) 1 2)")) f)
        (is (= {:tangled 3} (reasons "(if (or a (and b c (some " f " xs))) 1 2)")) f)))
    (testing "outside of a test"
      (is (= {} (reasons tangled "(if a " tangled " 2) (cond a " tangled ") (cond-> " tangled " a inc)"))))
    (testing "in a def too"
      (is (= [["t" 1 {:tangled 3}]] (unhealthy "(def t {:a (if " tangled " 1 2)})"))))))

(deftest places-to-blame
  (let [places  (fn [& lines] (mapcat (comp (partial map (juxt :line :reasons)) :places)
                                      (:unhealthy (source/analyze (str/join "\n" lines)))))
        tangled "(or a (and b c d))"]
    (testing "every tangled test, with its own measure, not the branch"
      (is (= [[3 {:tangled 3}] [6 {:tangled 4}]]
             (places "(defn f []" "  (if" tangled "    1 2)" "  (cond a 1" "    (or a (and b c d e)) 2))"))))
    (testing "each conditional one level too far, down to the last level it holds"
      (is (= [[4 {:deep 5}] [6 {:deep 4}]]
             (places "(defn f []" "  (if a" "    (if b (if c" "      (if d" "        (if e 1))" "      (when f 1)))))"))))
    (testing "each bump"
      (is (= [[2 {:bumpy 2}] [4 {:bumpy 2}]] (places "(defn f []" BUMP TWO-LEVELS BUMP ")"))))
    (testing "the function when it is long, once per line"
      (is (= [[2 {:long 80 :tangled 3}]] (places "" (str "(defn f [] (if " tangled " 1 2)" (long-body 10) ")")))))))

(deftest functions-in-containers
  (testing "each method stands for itself"
    (is (= [] (unhealthy "(defrecord R [db]\n P\n (fetch [_] " BUMP ")\n (store [_] " BUMP "))")))
    (is (= [["fetch" 3 {:bumpy 2}]] (unhealthy "(defrecord R [db]\n P\n (fetch [_] " BUMP BUMP "))"))))
  (testing "a reader conditional is not a function"
    (is (= [["g" 3 {:bumpy 2}]]
           (unhealthy "#?(:clj (defn f [] " BUMP ")\n :cljs (do (defn f [] " BUMP ")\n (defn g [] " BUMP BUMP ")))")))))

(deftest file-metrics
  (let [text "(ns ^:meta a.b\n  (:require [a.c :as c]\n            #?(:clj [a.d])))\n\n(def data\n [1\n  2\n  3])\n(defn f [x]\n  {:x [x]})\n"]
    (is (= {:ns "a.b", :lines 9, :nesting 4, :longest {:name "f" :line 9 :lines 2}, :unhealthy [], :ignored []}
           (dissoc (source/analyze text) :requires)))
    (is (every? (:requires (source/analyze text)) ["a.c" "a.d"]))
    (is (= {:ns nil :requires nil :lines 0 :nesting 0 :longest nil :unhealthy [] :ignored []} (source/analyze "")))
    (is (thrown? Exception (source/analyze "(defn f [")))))

(deftest compare-with
  (let [changes (fn [before after]
                  (let [functions (fn [pairs] {:unhealthy (for [[n reasons] pairs] {:name n :reasons reasons})})
                        compared  (source/compare-with (functions after) (functions before))]
                    [(map :change (:unhealthy compared)) (:fixed compared)]))]
    (is (= [[nil] 0] (changes [["f" {:deep 4}]] [["f" {:deep 4}]])))
    (is (= [[:new] 0] (changes [] [["f" {:deep 4}]])))
    (testing "one more reason"
      (is (= [[:worse] 0] (changes [["f" {:deep 4}]] [["f" {:deep 4 :long 80}]]))))
    (testing "a measure that grows, even when another one shrinks"
      (is (= [[:worse] 0] (changes [["f" {:deep 4}]] [["f" {:deep 5}]])))
      (is (= [[:worse] 0] (changes [["f" {:deep 6 :bumpy 2}]] [["f" {:deep 4 :bumpy 3}]]))))
    (testing "more lines are not worse, but do not hide what is"
      (is (= [[nil] 0] (changes [["f" {:long 80}]] [["f" {:long 300}]])))
      (is (= [[:worse] 0] (changes [["f" {:long 80 :tangled 3}]] [["f" {:long 81 :tangled 4}]]))))
    (testing "better, but still unhealthy"
      (is (= [[nil] 0] (changes [["f" {:deep 5}]] [["f" {:deep 4}]])))
      (is (= [[nil] 0] (changes [["f" {:deep 4 :long 80}]] [["f" {:long 80}]]))))
    (is (= [[] 1] (changes [["f" {:deep 4}]] [])))
    (testing "only the places that are worse than the function was"
      (is (= [nil :worse]
             (->> (source/compare-with
                   {:unhealthy [{:name "f" :reasons {:deep 5} :places [{:reasons {:deep 4}} {:reasons {:deep 5}}]}]}
                   {:unhealthy [{:name "f" :reasons {:deep 4}}]})
                  (:unhealthy)
                  (mapcat :places)
                  (map :change)))))
    (testing "renamed"
      (is (= [[:new] 1] (changes [["f" {:deep 4}]] [["g" {:deep 4}]]))))
    (testing "methods that share a name"
      (is (= [[nil :new] 0] (changes [["m" {:deep 4}]] [["m" {:deep 4}] ["m" {:deep 4}]])))
      (is (= [[nil] 1] (changes [["m" {:deep 4}] ["m" {:deep 4}]] [["m" {:deep 4}]]))))))

(deftest ignored-functions
  (let [deep      "(defn f [] (when a (if b (if c (if d 1)))))"
        unhealthy #(count (:unhealthy (source/analyze %)))]
    (is (= 1 (unhealthy deep)))
    (is (= 0 (unhealthy (str "#_:clognac/ignore\n" deep))))
    (testing "only the next function"
      (is (= 1 (unhealthy (str "#_:clognac/ignore " deep "\n" deep)))))
    (testing "next to other markers and comments"
      (is (= 0 (unhealthy (str "#_:clognac/ignore\n;; a table\n#_:clj-kondo/ignore\n" deep))))
      (is (= 0 (unhealthy (str "#_:clj-kondo/ignore #_:clognac/ignore " deep))))
      (is (= 1 (unhealthy (str "#_:clj-kondo/ignore " deep)))))
    (testing "in a container"
      (is (= 1 (unhealthy (str "(do #_:clognac/ignore " deep " " deep ")"))))
      (is (= 0 (unhealthy (str "#_:clognac/ignore (do " deep " " deep ")")))))))

(deftest newly-ignored-functions
  (let [deep    #(str "(defn " % " [] (when a (if b (if c (if d 1)))))\n")
        ignore  "#_:clognac/ignore "
        ignored (fn [before after]
                  (map (juxt :name :line :change (comp (partial map :change) :places))
                       (:ignored (source/compare-with (source/analyze after) (source/analyze before)))))]
    (is (= [["f" 1 :ignored [:ignored]]] (ignored (deep "f") (str ignore (deep "f")))))
    (is (= [] (ignored (str ignore (deep "f")) (str ignore (deep "f")))))
    (testing "is not fixed"
      (is (= 1 (:fixed (source/compare-with (source/analyze (str ignore (deep "f")))
                                            (source/analyze (str (deep "f") (deep "g"))))))))
    (testing "a healthy one hides nothing"
      (is (= [] (ignored "" (str ignore "(defn f [] 1)")))))
    (testing "one more of the same name"
      (is (= [["f" 2 :ignored [:ignored]]]
             (ignored (str ignore (deep "f")) (str ignore (deep "f") ignore (deep "f"))))))
    (testing "in a container, or with it"
      (is (= ["f"] (map first (ignored "" (str "(do " ignore (deep "f") (deep "g") ")")))))
      (is (= ["f" "g"] (map first (ignored "" (str ignore "(do " (deep "f") (deep "g") ")"))))))))
