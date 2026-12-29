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

(deftest hotspots
  (is (= ["worst" "often" "seldom"]
         (map :file (project/hotspots [{:file "seldom" :commits 1 :unhealthy [{:name "f"}]}
                                       {:file "healthy" :commits 9 :unhealthy []}
                                       {:file "broken" :commits 9 :error "EOF"}
                                       {:file "worst" :commits 0 :unhealthy [{:name "h"} {:name "i"}]}
                                       {:file "often" :commits 5 :unhealthy [{:name "g"}]}])))))

(defn- directory []
  (.toFile (Files/createTempDirectory "clognac" (make-array FileAttribute 0))))

(defn- git [root & args]
  (assert (zero? (:exit (apply shell/sh "git" (concat args [:dir root]))))))

(defn- commit
  "Commits `files`, `{path text}`."
  [root files]
  (doseq [[path text] files]
    (io/make-parents (io/file root path))
    (spit (io/file root path) text))
  (git root "add" ".")
  (git root "-c" "user.name=Ana" "-c" "user.email=ana@example.com" "-c" "commit.gpgsign=false" "commit" "-qm" "files"))

(defn- repository
  "A Git repository with one commit of `files`, on `branch`."
  [branch files]
  (doto (directory)
    (git "init" "-q")
    (git "symbolic-ref" "HEAD" (str "refs/heads/" branch))
    (commit files)))

(deftest analyze
  (let [root    (repository "main" {"src/a/b.clj"       "(ns a.b)\n(defn f [] 1)"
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
    (testing "from a directory of the repository"
      (is (= {:file "a/b.clj" :commits 1 :bus-factor 1}
             (-> (into {} (map (juxt :ns identity)) (project/analyze (io/file root "src")))
                 (get "a.b")
                 (select-keys [:file :commits :bus-factor])))))
    (testing "a file that was never committed"
      (spit (io/file root "src/a/e.clj") "(ns a.e)")
      (git root "add" ".")
      (is (= [0 nil] (some #(when (= "a.e" (:ns %)) ((juxt :commits :bus-factor) %)) (project/analyze root)))))
    (testing "a file that does not parse does not stop the others"
      (is (string? (:error (by-file "src/a/broken.clj")))))))

(deftest modules
  (let [root    (repository "main" {"deps.edn"                    "{}"
                                    "scripts/a.clj"               "(ns a)"
                                    "back/deps.edn"               "{}"
                                    "back/src/b.clj"              "(ns b)"
                                    "back/src/project.clj"        "(ns project)\n(def lein \"(defproject\")"
                                    "back/import/shadow-cljs.edn" "{}"
                                    "back/import/src/c.cljs"      "(ns c)"
                                    "back-office/src/d.clj"       "(ns d)"
                                    "old/project.clj"             "(defproject old \"1\")"
                                    "old/src/e.clj"               "(ns e)"})
        modules #(into {} (map (juxt :ns :module)) (project/analyze %))]
    (testing "the closest one; a namespace called project does not make one"
      (is (= {"a" nil, "b" "back", "project" "back", "c" "back/import", "d" nil, "e" "old"}
             (dissoc (modules root) nil))))
    (testing "from a directory of the repository"
      (is (= {"b" nil, "project" nil, "c" "import"} (modules (io/file root "back")))))))

(deftest base-analysis
  (let [root (repository "main" {"src/a.clj" "(ns before)" "src/broken.clj" "(ns broken"})
        base #(project/base-analysis (io/file root %))]
    (git root "checkout" "-qb" "feature")
    (commit root {"src/a.clj" "(ns after)" "src/added.clj" "(ns added)"})
    (is (= "before" (:ns (base "src/a.clj"))))
    (testing "a file the base does not have is empty there"
      (is (= [nil []] ((juxt :ns :unhealthy) (base "src/added.clj")))))
    (testing "nothing to compare to"
      (is (nil? (base "src/broken.clj")))
      (is (nil? (project/base-analysis (io/file (directory) "a.clj"))))))
  (testing "without a main branch, the last commit"
    (let [root (repository "trunk" {"a.clj" "(ns before)"})]
      (commit root {"a.clj" "(ns after)"})
      (is (= "after" (:ns (project/base-analysis (io/file root "a.clj"))))))))

(defn- commit-in-2020 [root files]
  (shell/with-sh-env (assoc (into {} (System/getenv)) "GIT_COMMITTER_DATE" "2020-01-01T00:00:00Z")
    (commit root files)))

(deftest trend
  (let [;; one name per file: Git takes a file for another, renamed, when they look alike
        deep   #(str "(defn " % " [] (when a (when b (when c (when d 1)))))")
        moved  (str "(ns moved)\n(def é \"à\")\n" (deep "moved"))
        root   (directory)
        trend  #(project/trend % (project/analyze %))
        trends #(into {} (map (juxt :file :trend)) (:analyses %))]
    (git root "init" "-q")
    (commit-in-2020 root {"src/worse.clj"     "(ns worse)"
                          "src/better.clj"    (str "(ns better)\n" (deep "better"))
                          "src/same.clj"      (str "(ns same)\n" (deep "same"))
                          "src/moved.clj"     moved
                          "src/deleted.clj"   (str "(ns deleted)\n" (deep "deleted") "\n" (deep "deleted-too"))
                          "src/repaired.clj"  "(ns repaired"
                          "src/broken.clj"    (str "(ns broken)\n" (deep "broken"))
                          "test/gone_test.clj" (str "(ns gone-test)\n" (deep "gone-test"))})
    (testing "a project younger than a year"
      (is (= [:analyses] (keys (trend root))))
      (is (every? nil? (vals (trends (trend root))))))
    (git root "rm" "-q" "src/deleted.clj" "test/gone_test.clj")
    (git root "mv" "src/moved.clj" "src/elsewhere.clj")
    (commit root {"src/worse.clj"    (str "(ns worse)\n" (deep "worse") "\n" (deep "worst"))
                  "src/better.clj"   "(ns better)"
                  "src/repaired.clj" (str "(ns repaired)\n" (deep "repaired"))
                  "src/broken.clj"   "(ns broken"
                  "src/added.clj"    (str "(ns added)\n" (deep "added"))})
    (is (= {"src/worse.clj" 2, "src/better.clj" -1, "src/same.clj" 0, "src/elsewhere.clj" 0, "src/added.clj" 1
            "src/repaired.clj" nil, "src/broken.clj" nil}
           (trends (trend root))))
    (is (= ["src/added.clj"] (map :file (filter :added? (:analyses (trend root))))))
    (testing "the deleted file counts, not the test nor those that do not parse"
      (is (= {:before {:unhealthy 5 :lines 11} :now {:unhealthy 5 :lines 11}}
             (select-keys (trend root) [:before :now]))))
    (testing "from a directory of the repository"
      (is (= 2 (get (trends (trend (io/file root "src"))) "worse.clj"))))))

(deftest clognac-is-healthy
  (is (empty? (for [{:keys [file unhealthy error]} (project/analyze ".")
                    :when (or error (seq unhealthy))]
                [file (or error unhealthy)]))))
