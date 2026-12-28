(ns clognac.project
  "Quality of the namespaces of a Git repository: `clognac.source`, plus what
  only the project knows - who changes a file, how often, and who tests it."
  (:require [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.pprint :as pprint]
            [clojure.string :as str]))

(def ^:private year-in-seconds (* 365 24 60 60))
(def ^:private clojure-files ["*.clj" "*.cljs" "*.cljc"])

(defn- git [root & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.quotepath=off" (concat args [:dir root]))]
    (if (zero? exit)
      out
      (throw (ex-info (str "git " (first args) ": " (str/trim err)) {:root root :args args})))))

;; ---------------------------------------------------------------- history

(def ^:private log-format "--format=@%x09%ct%x09%aN")

(defn- read-line-of-log
  "Adds a line to the history; `:author` and `:recent?` are those of its commit."
  [since {:keys [author recent?] :as history} line]
  (let [[added time path] (str/split line #"\t" 3)]
    (cond
      (= "@" added)
      (let [recent? (>= (parse-long time) since)]
        (cond-> (assoc history :author path :recent? recent?)
          recent? (update :active conj path)))

      path
      (cond-> history
        recent?            (update-in [:files path :commits] (fnil inc 0))
        (parse-long added) (update-in [:files path :authors author] (fnil + 0) (parse-long added)))

      :else history)))

(defn parse-log
  "Reads `git log --numstat`, whose commits start with `@<tab>time<tab>author`.

  - `:files`: `{path {:commits n, :authors {name added-lines}}}`, where only the
    commits made after `since`, in epoch seconds, are counted;
  - `:active`: the authors of those commits."
  [log since]
  (-> (reduce (partial read-line-of-log since) {:files {} :active #{}} (str/split-lines log))
      (select-keys [:files :active])))

(defn bus-factor
  "How many active authors it takes to gather half of the lines of a file.

  0 when they do not: the knowledge left with former contributors."
  [authors active]
  (let [total (reduce + (vals authors))
        sums  (reductions + (sort > (vals (select-keys authors active))))]
    (if (zero? total)
      0
      (or (first (keep-indexed (fn [i sum] (when (>= (* 2 sum) total) (inc i))) sums))
          0))))

(defn- history
  "Counted back from the last commit, not from today: same commit, same figures."
  [root]
  (let [head (parse-long (str/trim (git root "log" "-1" "--format=%ct")))]
    (parse-log (apply git root "log" log-format "--numstat" "--no-renames" "--relative" "--" clojure-files)
               (- head year-in-seconds))))

;; ---------------------------------------------------------------- base of the branch

(defn- try-git [root & args]
  (try
    (apply git root args)
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn- base-commit
  "Where the current branch left the main one, or `HEAD` without a main one."
  [root]
  (some-> (or (some #(try-git root "merge-base" "HEAD" %)
                    ["origin/HEAD" "origin/main" "origin/master" "main" "master"])
              (try-git root "rev-parse" "--verify" "HEAD"))
          str/trim))

(defn base-analysis
  "The analysis of a file as it was at the base of the branch.

  That of an empty file when it did not exist yet. nil when there is nothing to
  compare to: no Git, no commit, or a version that does not parse."
  [file]
  (let [file (.getAbsoluteFile (io/file file))
        root (.getParentFile file)]
    (try
      (when-let [commit (base-commit root)]
        (source/analyze (or (try-git root "show" (str commit ":./" (.getName file))) "")))
      (catch Exception _ nil))))

;; ---------------------------------------------------------------- tests

(defn- test-file? [path]
  (boolean (re-find #"(^|/)test/" path)))

(defn tested-namespaces
  "The names the test namespaces require, or mirror: `a.b-test` tests `a.b`."
  [test-analyses]
  (into #{} (mapcat (fn [{:keys [ns requires]}]
                      (cond-> requires ns (conj (str/replace ns #"-test$" "")))))
        test-analyses))

;; ---------------------------------------------------------------- entry points

(defn- analyze-file [root path]
  (try
    (assoc (source/analyze (slurp (io/file root path))) :file path)
    (catch Exception e
      {:file path :error (ex-message e)})))

(defn analyze
  "The metrics of every source file of a repository, those of the tests aside.

  Adds to `clognac.source/analyze`:
  - `:commits`: over the last 12 months;
  - `:bus-factor`: see `bus-factor`, nil for a file that was never committed;
  - `:tested?`: a test namespace requires it, or bears its name.

  A file that does not parse has an `:error` instead of metrics."
  [root]
  (let [paths                      (remove str/blank? (str/split-lines (apply git root "ls-files" clojure-files)))
        existing                   (filter #(.exists (io/file root %)) paths)
        analyses                   (doall (pmap #(analyze-file root %) existing))
        {tests true sources false} (group-by (comp test-file? :file) analyses)
        tested                     (tested-namespaces tests)
        {:keys [files active]}     (history root)]
    (for [{:keys [file ns] :as analysis} sources
          :let [{:keys [commits authors]} (files file)]]
      (-> (dissoc analysis :requires)
          (assoc :commits    (or commits 0)
                 :bus-factor (when authors (bus-factor authors active))
                 :tested?    (contains? tested ns))))))

(defn hotspots
  "Among the analyses of a project, the files with unhealthy functions, those
  that have the most first; as many, those that change the most."
  [analyses]
  (->> analyses
       (filter (comp seq :unhealthy))
       (sort-by (juxt (comp - count :unhealthy) (comp - :commits)))))

(defn -main
  "Prints the 30 files with the most unhealthy functions, then these functions."
  [& [root]]
  (let [analyses  (analyze (or root "."))
        unhealthy (hotspots analyses)
        shown     (take 30 unhealthy)]
    (pprint/print-table [:file :lines :unhealthy :commits :bus-factor :tested?]
                        (map #(update % :unhealthy count) shown))
    (println)
    (run! println (mapcat summary/places shown))
    (println (format "\n%d of %d files have unhealthy functions" (count unhealthy) (count analyses)))
    (doseq [{:keys [file error]} (filter :error analyses)]
      (println "not analyzed:" file "-" error))
    (shutdown-agents)))
