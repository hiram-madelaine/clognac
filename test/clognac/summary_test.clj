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
      (is (= ["f, line 2: too deep, bumpy (new)"] (summary/details compared)))))
  (is (= "Clognac: healthy (-2)" (summary/status {:unhealthy [] :fixed 2})))
  (is (= "Clognac: healthy" (summary/status (source/analyze "(ns a)"))))
  (is (= "Clognac: unreadable" (summary/status {:error "EOF"})))
  (is (= ["EOF"] (summary/details {:error "EOF"})))
  (is (= "" (summary/status nil)))
  (is (empty? (summary/details nil))))
