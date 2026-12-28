(ns clognac.summary-test
  (:require [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.test :refer [deftest is]]))

(deftest summary
  (let [analysis (source/analyze "(ns a)\n(defn f [] (when a (if b (if c 1))) (when a (if b (if c (if d 1)))))")]
    (is (= "Clognac: 1 unhealthy" (summary/status analysis)))
    (is (= ["f, line 2: too deep, bumpy"] (summary/details analysis)))
    (let [compared (source/compare-with analysis {:unhealthy [{:name "g" :reasons [:deep]}]})]
      (is (= "Clognac: 1 unhealthy (+1 -1)" (summary/status compared)))
      (is (= ["f, line 2: too deep, bumpy (new)"] (summary/details compared)))
      (is (= "too deep, bumpy (new)" (summary/why (first (:unhealthy compared)))))))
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

(deftest places
  (is (= ["src/a.clj:2: f: too deep, bumpy" "src/a.clj:9: g: tangled condition"]
         (summary/places {:file "src/a.clj" :unhealthy [{:name "f" :line 2 :reasons [:deep :bumpy]}
                                                        {:name "g" :line 9 :reasons [:tangled]}]})))
  (is (empty? (summary/places {:file "src/a.clj" :unhealthy []}))))

(deftest hotspot
  (is (= "src/a.clj - 2 unhealthy, 1 commit in 12 months"
         (summary/hotspot {:file "src/a.clj" :unhealthy [{:name "f"} {:name "g"}] :commits 1}))))