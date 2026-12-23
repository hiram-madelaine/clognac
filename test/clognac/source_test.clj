(ns clognac.source-test
  (:require [clognac.source :as source]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(def bump "(when a (if b 1 2))")
(def long-body (str/join "\n" (concat (repeat 5 "(if a 1 2)") (repeat 70 "x"))))

(defn- unhealthy [& code]
  (mapv (juxt :name :line :reasons) (:unhealthy (source/analyze (apply str code)))))

(deftest unhealthy-functions
  (testing "several bumps, a single one is fine"
    (is (= [["f" 2 [:bumpy]]] (unhealthy "(ns a)\n(defn f [] " bump bump ")")))
    (is (= [] (unhealthy "(defn f [] " bump " (if c 1 2))"))))
  (testing "strings, comments and discarded forms are not code"
    (is (= [] (unhealthy "(defn f [] " bump " \"" bump "\" #_" bump ") ; " bump)))
    (is (= [] (unhealthy "(comment " bump bump ")"))))
  (testing "too deep, whatever the metadata before the name"
    (is (= [["g" 1 [:deep]]] (unhealthy "(defn- ^:export ^{:doc \"a b\"} g [] (if a (if b (if c (if d 1)))))"))))
  (testing "long, with conditionals"
    (is (= [["f" 1 [:long]]] (unhealthy "(defn f [] " long-body ")"))))
  (testing "a def is data: its bumps and its lines do not count, its depth does"
    (is (= [] (unhealthy "(def table [" bump bump long-body "])")))
    (is (= [["t" 1 [:deep]]] (unhealthy "(def t (if a (if b (if c (if d 1)))))"))))
  (testing "an anonymous function counts in the one that holds it"
    (is (= [["f" 1 [:bumpy]]] (unhealthy "(defn f [] #(when a (if b 1 2)) " bump ")")))))

(deftest functions-in-containers
  (testing "each method stands for itself"
    (is (= [] (unhealthy "(defrecord R [db]\n P\n (fetch [_] " bump ")\n (store [_] " bump "))")))
    (is (= [["fetch" 3 [:bumpy]]] (unhealthy "(defrecord R [db]\n P\n (fetch [_] " bump bump "))"))))
  (testing "a reader conditional is not a function"
    (is (= [["g" 3 [:bumpy]]]
           (unhealthy "#?(:clj (defn f [] " bump ")\n :cljs (do (defn f [] " bump ")\n (defn g [] " bump bump ")))")))))

(deftest file-metrics
  (let [text "(ns ^:meta a.b\n  (:require [a.c :as c]\n            #?(:clj [a.d])))\n\n(def data\n [1\n  2\n  3])\n(defn f [x]\n  {:x [x]})\n"]
    (is (= {:ns "a.b", :lines 9, :nesting 4, :longest {:name "f" :line 9 :lines 2}, :unhealthy []}
           (dissoc (source/analyze text) :requires)))
    (is (every? (:requires (source/analyze text)) ["a.c" "a.d"]))
    (is (= {:ns nil :requires nil :lines 0 :nesting 0 :longest nil :unhealthy []} (source/analyze "")))
    (is (thrown? Exception (source/analyze "(defn f [")))))
