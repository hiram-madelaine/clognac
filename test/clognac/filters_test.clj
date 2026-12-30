(ns clognac.filters-test
  (:require [clognac.filters :as filters]
            [clojure.test :refer [deftest is testing]]))

(def ^:private DEEP {:name "f" :reasons {:deep 4}})
(def ^:private BOTH {:name "g" :reasons {:deep 5 :bumpy 2}})
(def ^:private TANGLED {:name "h" :reasons {:tangled 3}})

(def ^:private HOTSPOTS
  [{:file "a" :module nil     :commits 9 :tested? true  :bus-factor 1   :trend 2   :unhealthy [TANGLED BOTH TANGLED]}
   {:file "b" :module "api"   :commits 1 :tested? false :bus-factor 2   :trend -1  :unhealthy [DEEP BOTH]}
   {:file "c" :module "front" :commits 0 :tested? false :bus-factor nil :trend nil :unhealthy [TANGLED]}])

(deftest narrow
  (let [files #(map :file (filters/narrow % HOTSPOTS))]
    (is (= ["a" "b" "c"] (files {})))
    (is (= ["b" "c"] (files {:tests false})))
    (is (= ["c"] (files {:authors nil})))
    (is (= ["a"] (files {:trend :worse})))
    (is (= ["b"] (files {:trend :better :tests false})))
    (is (= ["a"] (files {:module nil})))
    (is (= ["b"] (files {:module "api"})))
    (testing "a new file is not getting worse"
      (is (empty? (filters/narrow {:trend :worse} [{:added? true :trend 2 :unhealthy [DEEP]}]))))
    (is (= ["b"] (files {:tests false :violation :deep})))
    (is (empty? (files {:violation :long})))
    (testing "only the functions with the violation, the files sorted by what is left"
      (is (= [["b" [DEEP BOTH]] ["a" [BOTH]]]
             (map (juxt :file :unhealthy) (filters/narrow {:violation :deep} HOTSPOTS)))))))

(deftest narrow-by-name
  (let [hotspots [{:file "src/my_app/order.clj" :commits 2 :unhealthy [{:name "parse" :reasons {:deep 4}}
                                                                       {:name "total" :reasons {:long 80}}]}
                  {:file "src/my_app/mail.clj" :commits 1 :unhealthy [{:name "parse-Order" :reasons {:long 90}}
                                                                      {:name "send!" :reasons {:deep 5}}]}]
        names    #(map (juxt :file (comp (partial map :name) :unhealthy)) (filters/narrow % hotspots))]
    (testing "all the functions of a file that has this name, and in the others those that have it"
      (is (= [["src/my_app/order.clj" ["parse" "total"]] ["src/my_app/mail.clj" ["parse-Order"]]]
             (names {:name "order"}))))
    (testing "the path or the namespace, whatever the case"
      (is (= ["src/my_app/mail.clj"] (map first (names {:name "my_app/mail"}))))
      (is (= ["src/my_app/mail.clj"] (map first (names {:name "My-App.mail"})))))
    (testing "along with the other filters"
      (is (= [["src/my_app/order.clj" ["total"]] ["src/my_app/mail.clj" ["parse-Order"]]]
             (names {:name "order" :violation :long})))
      (is (= ["too deep (1)" "too long (2)"]
             (map :text (filters/options (second filters/FILTERS) {:name "order"} hotspots)))))
    (is (empty? (names {:name "("})))))

(deftest options
  (let [texts (fn [chosen] (map #(map :text (filters/options % chosen HOTSPOTS)) filters/FILTERS))]
    (is (= [["root module (1)" "api (1)" "front (1)"]
            ["bumpy (2)" "too deep (3)" "tangled condition (3)"]
            ["not tested (2)" "tested (1)"]
            ["never committed (1)" "1 author (1)" "2 authors (1)"]
            ["trend unknown (1)" "getting better (1)" "getting worse (1)"]]
           (texts {})))
    (testing "a filter counts what the others keep, whatever is chosen in it"
      (is (= [["api (1)" "front (1)"]
              ["bumpy (1)" "too deep (2)" "tangled condition (1)"]
              ["not tested (2)" "tested (1)"]
              ["never committed (1)" "2 authors (1)"]
              ["trend unknown (1)" "getting better (1)"]]
             (texts {:tests false}))))))

(deftest by-module
  (let [names (fn [hotspots] (map (juxt :name :unhealthy #(map :file (:hotspots %))) (filters/by-module hotspots)))]
    (is (= [["root module" 3 ["a"]] ["api" 2 ["b"]] ["front" 1 ["c"]]] (names HOTSPOTS)))
    (testing "the module with the most functions first, not that of the first file"
      (is (= [["api" 4 ["b" "d"]] ["root module" 3 ["a"]]]
             (names [(first HOTSPOTS) (second HOTSPOTS) (assoc (second HOTSPOTS) :file "d")]))))
    (testing "only what the filters keep"
      (is (= [["api" 2 ["b"]] ["root module" 1 ["a"]]] (names (filters/narrow {:violation :deep} HOTSPOTS)))))
    (is (empty? (names [])))))

(deftest useful?
  (let [labels #(map :label (filter (fn [by] (filters/useful? by %)) filters/FILTERS))]
    (is (= ["Module" "Violation" "Tests" "Authors" "Trend"] (labels HOTSPOTS)))
    (testing "a single module"
      (is (= ["Violation" "Tests" "Authors" "Trend"] (labels (take 1 HOTSPOTS)))))))

(deftest all-in-words
  (is (= "\"order\", not tested" (filters/all-in-words {:tests false :name "order"})))
  (is (= "" (filters/all-in-words {}))))

(deftest in-words
  (is (= [nil nil "not tested" "never committed" nil]
         (map #(filters/in-words % {:tests false :authors nil}) filters/FILTERS))))
