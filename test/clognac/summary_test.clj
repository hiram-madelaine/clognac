(ns clognac.summary-test
  (:require [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.test :refer [deftest is]]))

(deftest summary
  (let [analysis (source/analyze "(ns a)\n(defn f [] (when a (if b (if c 1))) (when a (if b (if c (if d 1)))))")]
    (is (= "Clognac: 1 unhealthy" (summary/status analysis)))
    (is (= ["f, line 2: too deep (4), bumpy (2)"] (summary/details analysis)))
    (let [compared (source/compare-with analysis {:unhealthy [{:name "g" :reasons {:deep 4}}]})]
      (is (= "Clognac: 1 unhealthy (+1 -1)" (summary/status compared)))
      (is (= ["f, line 2: too deep (4), bumpy (2) (new)"] (summary/details compared)))
      (is (= "too deep (4), bumpy (2) (new)" (summary/why (first (:unhealthy compared)))))))
  (is (= "Clognac: healthy (-2)" (summary/status {:unhealthy [] :fixed 2})))
  (is (= "Clognac: healthy" (summary/status (source/analyze "(ns a)"))))
  (is (= "Clognac: unreadable" (summary/status {:error "EOF"})))
  (is (= ["EOF"] (summary/details {:error "EOF"})))
  (is (= "" (summary/status nil)))
  (is (empty? (summary/details nil))))

(deftest context
  (is (= "42 commits in 12 months, 1 author knows half of it, not tested"
         (summary/context {:commits 42 :bus-factor 1 :tested? false})))
  (is (= "1 commit in 12 months, 2 authors know half of it, tested"
         (summary/context {:commits 1 :bus-factor 2 :tested? true})))
  (is (= "0 commits in 12 months, most of those who know it are gone"
         (summary/context {:commits 0 :bus-factor 0 :error "EOF"})))
  (is (= "0 commits in 12 months, not tested" (summary/context {:commits 0 :bus-factor nil :tested? false}))))

(deftest trend
  (is (= "237 unhealthy functions, 126 a year ago (+88%); 150 lines, 200 a year ago (-25%)"
         (summary/trend {:before {:unhealthy 126 :lines 200} :now {:unhealthy 237 :lines 150}})))
  (is (= "1 unhealthy function, 0 a year ago; 10 lines, 0 a year ago"
         (summary/trend {:before {:unhealthy 0 :lines 0} :now {:unhealthy 1 :lines 10}})))
  (is (nil? (summary/trend {:analyses []})))
  (is (= "1 commit in 12 months, tested, 2 more unhealthy than a year ago"
         (summary/context {:commits 1 :tested? true :trend 2})))
  (is (= "1 commit in 12 months, tested, 1 fewer unhealthy than a year ago"
         (summary/context {:commits 1 :tested? true :trend -1})))
  (is (= "1 commit in 12 months, tested, less than a year old"
         (summary/context {:commits 1 :tested? true :trend 2 :added? true})))
  (is (= "1 commit in 12 months, tested" (summary/context {:commits 1 :tested? true :trend 0}))))

(deftest partners
  (let [analysis {:coupled {"src/a/z.clj" 5, "src/b/z.clj" 5, "c.clj" 7}}]
    (is (= "changes with c.clj (7 commits), z.clj (5), z.clj (5)" (summary/changes-with analysis)))
    (is (= ["changes with c.clj (7 commits)"
            "changes with z.clj (5 commits)  src/a/"
            "changes with z.clj (5 commits)  src/b/"]
           (map summary/partner (summary/partners analysis)))))
  (is (nil? (summary/changes-with {:coupled nil})))
  (is (empty? (summary/partners nil))))

(deftest places
  (is (= ["src/a.clj:2: f: too long (389)" "src/a.clj:7: f: too deep (6), bumpy (2)" "src/a.clj:9: g: tangled condition (3)"]
         (summary/places {:file "src/a.clj" :unhealthy [{:name "f" :places [{:line 2 :reasons {:long 389}}
                                                                            {:line 7 :reasons {:deep 6 :bumpy 2}}]}
                                                        {:name "g" :places [{:line 9 :reasons {:tangled 3}}]}]})))
  (is (empty? (summary/places {:file "src/a.clj" :unhealthy []}))))

(deftest declines
  (is (= ["src/a.clj:3: g: too deep (4) (ignored)" "src/a.clj:9: f: too deep (5) (worse)"]
         (summary/declines {:file      "src/a.clj"
                            :unhealthy [{:name "f" :line 5 :places [{:line 7 :reasons {:deep 4}}
                                                                    {:line 9 :reasons {:deep 5} :change :worse}]}]
                            :ignored   [{:name "g" :line 3 :places [{:line 3 :reasons {:deep 4} :change :ignored}]}]}))))
