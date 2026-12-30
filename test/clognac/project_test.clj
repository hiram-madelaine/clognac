(ns clognac.project-test
  (:require [clognac.project :as project]
            [clognac.source :as source]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest parse-log
  (let [log "@\t200\tAna\n\n10\t0\ta.clj\n@\t150\tBob\n\n30\t2\ta.clj\n-\t-\tb.clj\n@\t50\tEve\n\n5\t0\tb.clj\n"]
    (is (= {:files  {"a.clj" {:commits 2 :authors {"Ana" 10 "Bob" 30}}
                     "b.clj" {:commits 1 :authors {"Eve" 5}}}
            :active #{"Ana" "Bob"}
            :changes [["a.clj"] ["a.clj" "b.clj"]]}
           (project/parse-log log 100)))
    (is (= {:files {} :active #{} :changes []} (project/parse-log "" 100)))))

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

(deftest coupling
  (let [root   (repository "main" {"src/broken.clj" "(ns broken"})
        change (fn [n paths]
                 (commit root (into {} (for [path paths
                                             :let [name (second (re-find #"(\w+)\.clj" path))]]
                                         [path (str "(ns " name (when (= "user" name) " (:require [order])") ")\n;; " n)]))))
        pairs  #(map (fn [{:keys [commits files]}] (into [commits] (mapcat (juxt :file :share)) files))
                     (project/coupling (project/analyze root)))]
    (testing "two scripts without a ns form are not the same namespace"
      (let [root (repository "main" {"a.clj" "" "b.clj" ""})]
        (dotimes [n 4]
          (commit root {"a.clj" (str n) "b.clj" (str n)}))
        (is (= [{"b.clj" 5} {"a.clj" 5}] (map :coupled (project/analyze root))))))
    (dotimes [n 4]
      (change n ["src/order.clj" "src/mail.clj" "src/user.clj" "src/words.clj" "test/order_test.clj"]))
    (testing "4 commits in common are not enough"
      (is (= [] (pairs))))
    (change 4 ["src/order.clj" "src/mail.clj" "src/user.clj" "src/words.clj" "test/order_test.clj"])
    (dotimes [n 15]
      (change (+ 5 n) ["src/words.clj"]))
    (testing "neither those that a require explains nor the tests; the strongest first"
      (is (= [[5 "src/mail.clj" 1 "src/order.clj" 1]
              [5 "src/mail.clj" 1 "src/user.clj" 1]
              [5 "src/mail.clj" 1 "src/words.clj" 1/4]
              [5 "src/order.clj" 1 "src/words.clj" 1/4]
              [5 "src/user.clj" 1 "src/words.clj" 1/4]]
             (pairs))))
    (testing "a share of the commits of one of them, large commits aside"
      (dotimes [n 12]
        (change (+ 20 n) (into ["src/order.clj" "src/mail.clj"] (map #(str "src/f" % ".clj")) (range 19))))
      (is (= [[5 "src/mail.clj" 5/17 "src/user.clj" 1]
              [5 "src/user.clj" 1 "src/words.clj" 1/4]]
             (pairs))))
    (testing "in words"
      (is (= ["5 commits in common: src/mail.clj (29% of its own), src/user.clj (100%)"
              "5 commits in common: src/user.clj (100% of its own), src/words.clj (25%)"
              "pairs of files that change together without a require: 2"]
             (butlast (str/split-lines (with-out-str (#'project/print-coupling root)))))))))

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
      (is (= 2 (get (trends (trend (io/file root "src"))) "worse.clj"))))
    (testing "other thresholds, in every thread, then and now"
      (is (= [0 0] (map :unhealthy ((juxt :before :now)
                                    (binding [source/*thresholds* (assoc source/THRESHOLDS :depth 4)]
                                      (trend root)))))))))

(deftest check
  (let [nested #(str "(defn " %1 " [] " (str/join (repeat %2 "(when a ")) "1" (str/join (repeat %2 ")")) ")\n")
        ;; what it prints, the last line apart and without its commit, then the exit code
        check  #(let [code  (atom nil)
                      lines (str/split-lines (with-out-str (reset! code (#'project/print-check %))))]
                  [(butlast lines) (str/replace (last lines) #" since \w{7}:" ":") @code])
        root   (repository "main" {"src/a.clj"      (str "(ns a)\n" (nested "f" 4) (nested "g" 4) (nested "h" 4))
                                   "src/gone.clj"   (nested "gone" 4)
                                   "src/broken.clj" "(ns broken"})]
    (git root "checkout" "-qb" "feature")
    (testing "no change"
      (is (= [nil "0 changed files: 0 got worse, 0 unhealthy functions fixed" 0] (check root))))
    (testing "what was unhealthy may stay so, or improve; tests do not count"
      (git root "rm" "-q" "src/gone.clj")
      (commit root {"src/a.clj"       (str "(ns a)\n\n" (nested "f" 4) (nested "g" 3) (nested "h" 4))
                    "src/broken.clj"  (str "(ns broken)\n" (nested "f" 4))
                    "test/a_test.clj" (nested "f" 4)})
      (is (= [nil "2 changed files: 0 got worse, 1 unhealthy function fixed" 0] (check root))))
    (testing "worse, new and ignored, committed or not"
      (commit root {"src/a.clj" (str "(ns a)\n" (nested "f" 5) (nested "g" 4) "#_:clognac/ignore\n" (nested "h" 4))})
      (spit (io/file root "src/b.clj") (nested "i" 4))
      (is (= [["src/a.clj:2: f: too deep (5) (worse)"
               "src/a.clj:5: h: too deep (4) (ignored)"
               "src/b.clj:1: i: too deep (4) (new)"]
              "3 changed files: 2 got worse, 0 unhealthy functions fixed"
              1]
             (check root))))
    (testing "from a directory of the repository"
      (is (= ["a.clj" "b.clj" "broken.clj"] (map :file (:analyses (project/check (io/file root "src")))))))
    (testing "a file that does not parse"
      (spit (io/file root "src/a.clj") "(ns a")
      (io/delete-file (io/file root "src/b.clj"))
      (let [[[line] _ code] (check root)]
        (is (str/starts-with? line "not analyzed: src/a.clj - "))
        (is (= 1 code)))))
  (testing "nothing to compare to is not a success"
    (is (thrown-with-msg? Exception #"no commit in common with origin/HEAD" (project/check (repository "trunk" {"a.clj" "(ns a)"}))))
    (is (thrown-with-msg? Exception #"not a git repository" (project/check (directory))))))

(deftest file
  (let [root  (repository "main" {"src/a.clj"       "(ns a)\n(defn f [] (when a (when b (when c (when d 1)))))"
                                  "src/b.clj"       "(ns b)"
                                  "src/broken.clj"  "(ns broken"
                                  "test/b_test.clj" "(ns b-test)"})
        ;; the exit code, then the lines it prints
        file  #(let [code  (atom nil)
                     lines (with-out-str (reset! code (#'project/print-file root %)))]
                 (into [@code] (remove str/blank?) (str/split-lines lines)))]
    (dotimes [n 4]
      (commit root {"src/a.clj" (str "(ns a)\n(defn f [] (when a (when b (when c (when d " n ")))))")
                    "src/b.clj" (str "(ns b) ;; " n)}))
    (let [expected [0
                    "src/a.clj: 1 unhealthy function, 5 commits in 12 months, 1 author knows half of it, not tested"
                    "src/a.clj:2: f: too deep (4)"
                    "changes with src/b.clj (5 commits)"]]
      (is (= expected (file "src/a.clj")))
      (testing "written otherwise"
        (is (= expected (file "./src/../src/a.clj")))
        (is (= expected (file (str (io/file root "src/a.clj")))))))
    (testing "a healthy file says so"
      (is (= [0
              "src/b.clj: 0 unhealthy functions, 5 commits in 12 months, 1 author knows half of it, tested"
              "changes with src/a.clj (5 commits)"]
             (file "src/b.clj"))))
    (testing "a file that does not parse"
      (let [[code known error] (file "src/broken.clj")]
        (is (= [0 "src/broken.clj: 1 commit in 12 months, 1 author knows half of it"] [code known]))
        (is (str/starts-with? error "not analyzed: src/broken.clj - "))))
    (testing "neither an unknown file nor a test is a success"
      (binding [*err* (java.io.StringWriter.)]
        (is (= [[2] [2] [2]] (map file ["src/c.clj" "test/b_test.clj" ""])))))))

(deftest clognac-is-healthy
  (is (empty? (for [{:keys [file unhealthy error]} (project/analyze ".")
                    :when (or error (seq unhealthy))]
                [file (or error unhealthy)]))))
