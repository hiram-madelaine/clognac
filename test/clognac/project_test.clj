(ns clognac.project-test
  (:require [clognac.project :as project]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is testing]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest parse-log
  (let [log "@\t200\tAna\n\n10\t0\ta.clj\n@\t150\tBob\n\n30\t2\ta.clj\n-\t-\tb.clj\n@\t50\tEve\n\n5\t0\tb.clj\n"]
    (is (= {:files  {"a.clj" {:commits 2 :authors {"Ana" 10 "Bob" 30}}
                     "b.clj" {:commits 1 :authors {"Eve" 5}}}
            :active #{"Ana" "Bob"}}
           (project/parse-log log 100)))
    (is (= {:files {} :active #{}} (project/parse-log "" 100)))))

(deftest bus-factor
  (is (= 1 (project/bus-factor {"Ana" 60 "Bob" 40} #{"Ana" "Bob"})))
  (is (= 2 (project/bus-factor {"Ana" 40 "Bob" 30 "Eve" 30} #{"Ana" "Bob" "Eve"})))
  (testing "the knowledge is gone"
    (is (= 0 (project/bus-factor {"Ana" 10 "Eve" 90} #{"Ana"})))
    (is (= 0 (project/bus-factor nil #{"Ana"})))))

(defn- repository
  "A Git repository with one commit of `files`, `{path text}`."
  [files]
  (let [root (.toFile (Files/createTempDirectory "clognac" (make-array FileAttribute 0)))
        git  (fn [& args] (assert (zero? (:exit (apply shell/sh "git" (concat args [:dir root]))))))]
    (doseq [[path text] files]
      (io/make-parents (io/file root path))
      (spit (io/file root path) text))
    (git "init" "-q")
    (git "add" ".")
    (git "-c" "user.name=Ana" "-c" "user.email=ana@example.com" "-c" "commit.gpgsign=false" "commit" "-qm" "init")
    root))

(deftest analyze
  (let [root    (repository {"src/a/b.clj"       "(ns a.b)\n(defn f [] 1)"
                             "src/a/c.cljc"      "(ns a.c)"
                             "src/a/d.cljs"      "(ns a.d)"
                             "src/a/broken.clj"  "(ns a.broken"
                             "test/a/b_test.clj" "(ns a.b-test (:require [a.c :as c]))"})
        by-file (into {} (map (juxt :file identity)) (project/analyze root))]
    (testing "tested by name, tested by require, not tested; tests are not sources"
      (is (= {"src/a/b.clj" true "src/a/c.cljc" true "src/a/d.cljs" false "src/a/broken.clj" false}
             (update-vals by-file :tested?))))
    (is (= {:ns "a.b" :lines 2 :commits 1 :bus-factor 1}
           (select-keys (by-file "src/a/b.clj") [:ns :lines :commits :bus-factor])))
    (testing "a file that does not parse does not stop the others"
      (is (string? (:error (by-file "src/a/broken.clj")))))))
