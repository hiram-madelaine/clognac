(ns clognac.project
  "Quality of the namespaces of a Git repository: `clognac.source`, plus what
  only the project knows - who changes a file, how often, along with which others,
  and who tests it."
  (:require [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.pprint :as pprint]
            [clojure.string :as str])
  (:import [java.io ByteArrayInputStream DataInputStream]))

(set! *warn-on-reflection* true)

(def ^:private YEAR-IN-SECONDS (* 365 24 60 60))
(def ^:private CLOJURE-FILES ["*.clj" "*.cljs" "*.cljc"])

(defn- git
  "What a Git command prints when run from `root`; throws when it fails.

  Paths with accents are not escaped. `args` may end with options of `shell/sh`."
  [root & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-c" "core.quotepath=off" (concat args [:dir root]))]
    (if (zero? exit)
      out
      (throw (ex-info (str "git " (first args) ": " (str/trim err)) {:root root :args args})))))

;; ---------------------------------------------------------------- history

(def ^:private LOG-FORMAT "--format=@%x09%ct%x09%aN")

(defn- read-line-of-log
  "Adds a line to the history; `:author` and `:recent?` are those of its commit."
  [since {:keys [author recent?] :as history} line]
  (let [[added time path] (str/split line #"\t" 3)]
    (cond
      (= "@" added)
      (let [recent? (>= (parse-long time) since)]
        (cond-> (assoc history :author path :recent? recent?)
          recent? (-> (update :active conj path)
                      (update :changes conj []))))

      path
      (cond-> history
        recent?            (-> (update-in [:files path :commits] (fnil inc 0))
                               (update :changes #(conj (pop %) (conj (peek %) path))))
        (parse-long added) (update-in [:files path :authors author] (fnil + 0) (parse-long added)))

      :else history)))

(defn parse-log
  "Reads `git log --numstat`, whose commits start with `@<tab>time<tab>author`.

  - `:files`: `{path {:commits n, :authors {name added-lines}}}`, where only the
    commits made after `since`, in epoch seconds, are counted;
  - `:active`: the authors of those commits;
  - `:changes`: the files of each of those commits."
  [log since]
  (-> (reduce (partial read-line-of-log since) {:files {} :active #{} :changes []} (str/split-lines log))
      (select-keys [:files :active :changes])))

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

(defn- a-year-ago
  "In epoch seconds. Counted back from the last commit, not from today: same
  commit, same figures."
  [root]
  (- (parse-long (str/trim (git root "log" "-1" "--format=%ct"))) YEAR-IN-SECONDS))

(defn- history
  "What `parse-log` reads of the Clojure files under `root`, with the commits of
  the last 12 months counted. A renamed file starts over."
  [root]
  (parse-log (apply git root "log" LOG-FORMAT "--numstat" "--no-renames" "--relative" "--" CLOJURE-FILES)
             (a-year-ago root)))

;; ---------------------------------------------------------------- base of the branch

(defn- try-git
  "Like `git`, but nil when the command fails."
  [root & args]
  (try
    (apply git root args)
    (catch clojure.lang.ExceptionInfo _ nil)))

(def ^:private MAIN-BRANCHES ["origin/HEAD" "origin/main" "origin/master" "main" "master"])

(defn- fork-commit
  "Where the current branch left the main one, nil without a main one."
  [root]
  (some-> (some #(try-git root "merge-base" "HEAD" %) MAIN-BRANCHES)
          (str/trim)))

(defn- base-commit
  "Where the current branch left the main one, or `HEAD` without a main one."
  [root]
  (or (fork-commit root)
      (some-> (try-git root "rev-parse" "--verify" "HEAD") (str/trim))))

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

(defn- test-file?
  "Whether a file is somewhere under a `test` directory."
  [path]
  (boolean (re-find #"(^|/)test/" path)))

(defn tested-namespaces
  "The names the test namespaces require, or mirror: `a.b-test` tests `a.b`."
  [test-analyses]
  (into #{} (mapcat (fn [{:keys [ns requires]}]
                      (cond-> requires ns (conj (str/replace ns #"-test$" "")))))
        test-analyses))

;; ---------------------------------------------------------------- modules

(defn- parent
  "The directory of a relative path, nil when it is the root."
  [path]
  (.getParent (io/file path)))

(defn- modules
  "The directories with a `deps.edn`, a `shadow-cljs.edn` or the `project.clj` of
  Leiningen, nil for the root. What these files say is not read: nothing obliges
  that of the root to name the others."
  [root]
  (->> [(git root "ls-files" ":(glob)**/deps.edn" ":(glob)**/shadow-cljs.edn")
        ;; fails when there is none; a namespace may also be called `project`
        (try-git root "grep" "-l" "^(defproject" "--" ":(glob)**/project.clj")]
       (mapcat #(some-> % str/split-lines))
       (into #{} (map parent))))

(defn- module-of
  "The closest directory above a file that is a module, nil when it is the root."
  [modules file]
  (some modules (take-while some? (iterate parent (parent file)))))

;; ---------------------------------------------------------------- coupling

;; two files are coupled from so many commits in common, and such a share of the
;; commits of one of them. A commit of more files, such as a renaming, does not count
(def ^:private COMMITS-IN-COMMON 5)
(def ^:private SHARE-IN-COMMON 3/10)
(def ^:private FILES-IN-A-COMMIT 20)

(defn- linked?
  "Whether one of two files requires the other, or both are the same namespace, in
  Clojure and in ClojureScript."
  [a b]
  (or (and (:ns a) (= (:ns a) (:ns b)))
      (contains? (:requires a) (:ns b))
      (contains? (:requires b) (:ns a))))

(defn- coupled?
  "Whether two files with `n` commits in common change together, and the code does
  not say why."
  [a b n]
  (and (>= n COMMITS-IN-COMMON)
       (>= (/ n (min (:commits a) (:commits b))) SHARE-IN-COMMON)
       (not (linked? a b))))

(defn- coupled-files
  "For each file, those that change with it although neither requires the other:
  `{file {other commits-in-common}}`. `changes` are those of `parse-log`."
  [analyses changes]
  (let [;; what a file that does not parse requires is not known
        by-file (into {} (comp (remove :error) (map (juxt :file identity))) analyses)]
    (->> changes
         (remove #(> (count %) FILES-IN-A-COMMIT))
         (map #(filter by-file %))
         (mapcat #(for [a % b % :when (neg? (compare a b))] [a b]))
         (frequencies)
         (filter (fn [[[a b] n]] (coupled? (by-file a) (by-file b) n)))
         (reduce (fn [coupled [[a b] n]]
                   (-> (assoc-in coupled [a b] n)
                       (assoc-in [b a] n)))
                 {}))))

;; ---------------------------------------------------------------- entry points

(defn- analyze-file
  "The analysis of a file, with its path as `:file`. One that fails has an
  `:error` instead of metrics, so as not to stop the others."
  [root path]
  (try
    (assoc (source/analyze (slurp (io/file root path))) :file path)
    (catch Exception e
      {:file path :error (ex-message e)})))

(defn analyze
  "The metrics of every source file of a repository, those of the tests aside.

  Adds to `clognac.source/analyze`:
  - `:commits`: over the last 12 months;
  - `:bus-factor`: see `bus-factor`, nil for a file that was never committed;
  - `:tested?`: a test namespace requires it, or bears its name;
  - `:coupled`: the files that change with it although neither requires the other,
    `{file commits-in-common}`, nil without any;
  - `:module`: the directory of its module in a monorepo, nil for the root.

  A file that does not parse has an `:error` instead of metrics."
  [root]
  (let [paths                      (remove str/blank? (str/split-lines (apply git root "ls-files" CLOJURE-FILES)))
        existing                   (filter #(.exists (io/file root %)) paths)
        analyses                   (doall (pmap #(analyze-file root %) existing))
        {tests true sources false} (group-by (comp test-file? :file) analyses)
        tested                     (tested-namespaces tests)
        history                    (history root)
        {:keys [files active]}     history
        modules                    (modules root)
        sources                    (for [{:keys [file ns] :as analysis} sources
                                         :let [{:keys [commits authors]} (files file)]]
                                     (assoc analysis
                                            :commits    (or commits 0)
                                            :bus-factor (when authors (bus-factor authors active))
                                            :tested?    (contains? tested ns)
                                            :module     (module-of modules file)))
        coupled                    (coupled-files sources (:changes history))]
    (for [{:keys [file] :as analysis} sources]
      (-> (dissoc analysis :requires)
          (assoc :coupled (coupled file))))))

;; ---------------------------------------------------------------- trend

(defn- blobs
  "The texts of Git objects, in the same order. All at once: one call to Git per
  file takes half a minute on a large project."
  [root ids]
  (let [in (-> ^bytes (git root "cat-file" "--batch" :in (str/join "\n" ids) :out-enc :bytes)
               (ByteArrayInputStream.)
               (DataInputStream.))]
    ;; for each, a line that ends with the size, the text, and an end of line.
    ;; `readLine` is deprecated because it ignores the encoding: that line is ASCII.
    ;; A `BufferedReader` would read ahead, into the text
    (mapv (fn [_]
            (let [size (parse-long (last (str/split (.readLine in) #" ")))
                  text (String. (.readNBytes in (int size)) "UTF-8")]
              (.readByte in)
              text))
          ids)))

(defn- read-change
  "Reads a line of `git diff --raw`: the path before, the path now, and the Git
  object before. An added file has no `:from`, a deleted one no `:to`."
  [line]
  (let [[info from to]      (str/split line #"\t")
        [_ _ blob _ status] (str/split info #" ")]
    {:from (when (not= "A" status) from)
     :to   (when (not= "D" status) (or to from))
     :blob blob}))

(defn- changes-since
  "The files that have changed since a commit, renames followed. `:was` is their
  analysis then: that of an empty file when added, nil when it does not parse."
  [root commit]
  (let [changes (->> (apply git root "diff" "--raw" "--no-abbrev" "--find-renames" "--relative" commit "--" CLOJURE-FILES)
                     (str/split-lines)
                     (remove str/blank?)
                     (map read-change))
        {added false existing true} (group-by (comp some? :from) changes)]
    (into (mapv #(assoc % :was (source/analyze "")) added)
          (pmap (fn [change text]
                  (assoc change :was (try (source/analyze text) (catch Exception _ nil))))
                existing
                (blobs root (map :blob existing))))))

(defn- totals
  "How many `:unhealthy` functions and `:lines` these analyses have in all."
  [analyses]
  {:unhealthy (transduce (map (comp count :unhealthy)) + 0 analyses)
   :lines     (transduce (map :lines) + 0 analyses)})

(defn trend
  "Compares `analyses`, those of `analyze`, to the project 12 months before its
  last commit.

  - `:analyses`: each with its `:trend`, how many more unhealthy functions the
    file has, nil when one of its versions does not parse, and whether it was
    `:added?` since;
  - `:before`, `:now`: the `:unhealthy` functions and the `:lines` of the project,
    without these files. Those deleted since count in `:before`.

  Without a commit that old, only the `:analyses`, as they were."
  [root analyses]
  (let [commit (str/trim (git root "rev-list" "-1" (str "--before=" (a-year-ago root)) "HEAD"))]
    (if (str/blank? commit)
      {:analyses analyses}
      (let [changes  (changes-since root commit)
            changed  (into {} (map (juxt :to identity)) changes)
            compared (for [{:keys [file error] :as now} analyses
                           :let [{:keys [from was]} (get changed file {:from file :was now})
                                 was                (when-not error was)]]
                       {:was was
                        :now (assoc now
                                    :added? (nil? from)
                                    :trend  (when was (- (count (:unhealthy now)) (count (:unhealthy was)))))})
            known    (filter :was compared)
            sources  (into #{} (map :file) analyses)
            gone     (for [{:keys [from to was]} changes
                           :when (and from was (not (test-file? from)) (not (sources to)))]
                       was)]
        {:analyses (map :now compared)
         :before   (totals (concat (map :was known) gone))
         :now      (totals (map :now known))}))))

;; ---------------------------------------------------------------- check

(defn- untracked
  "The files that were never added to Git, as `changes-since` gives the new ones."
  [root]
  (for [path (str/split-lines (apply git root "ls-files" "--others" "--exclude-standard" "--" CLOJURE-FILES))
        :when (not (str/blank? path))]
    {:to path :was (source/analyze "")}))

(defn- compare-file
  "The analysis of a changed file, compared to what it was when both parse."
  [root {:keys [to was]}]
  (let [{:keys [error] :as analysis} (analyze-file root to)]
    (cond-> analysis
      (and was (not error)) (source/compare-with was))))

(defn check
  "Compares the source files that changed on the branch, committed or not, to what
  they were when it left the main one.

  - `:base`: the commit where it did;
  - `:analyses`: see `clognac.source/compare-with`. A file that does not parse has
    an `:error`; one that did not then is not compared.

  Throws without a main branch: to compare to `HEAD` would find nothing, and pass
  for a success. This is what happens in a clone that is not complete."
  [root]
  (git root "rev-parse" "--verify" "HEAD")
  (let [base (or (fork-commit root)
                 (throw (ex-info (str "no commit in common with " (str/join ", " MAIN-BRANCHES)
                                      ". Is the whole history there?")
                                 {:root root})))]
    {:base     base
     :analyses (->> (concat (changes-since root base) (untracked root))
                    (remove #(or (nil? (:to %)) (test-file? (:to %))))
                    (sort-by :to)
                    (mapv #(compare-file root %)))}))

;; ---------------------------------------------------------------- hotspots

(defn hotspots
  "Among the analyses of a project, the files with unhealthy functions, those
  that have the most first; as many, those that change the most."
  [analyses]
  (->> analyses
       (filter (comp seq :unhealthy))
       (sort-by (juxt (comp - count :unhealthy) (comp - :commits)))))

(defn coupling
  "Among the analyses of a project, the pairs of files that change together although
  neither requires the other: `{:commits n, :files [{:file :share} {:file :share}]}`,
  where the share is that of the commits in common among those of the file.

  Those whose smaller share is the largest first: a file that changes with all the
  others, such as the translations, comes last."
  [analyses]
  (let [commits (into {} (map (juxt :file :commits)) analyses)]
    (->> (for [{:keys [file coupled]} analyses
               [other n]              coupled
               :when (neg? (compare file other))]
           {:commits n
            :files   (for [path [file other]] {:file path :share (/ n (commits path))})})
         (sort-by (fn [{:keys [files]}] [(- (transduce (map :share) min 1 files)) (mapv :file files)])))))

;; ---------------------------------------------------------------- command line

(defn- not-analyzed
  "What to print about a file that does not parse, nil for the others."
  [{:keys [file error]}]
  (when error
    (str "not analyzed: " file " - " error)))

(defn- print-hotspots
  "Prints the 30 files with the most unhealthy functions, then the lines to blame."
  [root]
  (let [{:keys [analyses] :as trend} (trend root (analyze root))
        unhealthy (hotspots analyses)
        shown     (take 30 unhealthy)]
    (pprint/print-table [:file :lines :unhealthy :trend :commits :bus-factor :tested?]
                        (map #(update % :unhealthy count) shown))
    (println)
    (run! println (mapcat summary/places shown))
    (println (format "\n%d of %d files have unhealthy functions" (count unhealthy) (count analyses)))
    (some-> (summary/trend trend) (println))
    (run! println (keep not-analyzed analyses))))

(defn- print-coupling
  "Prints the pairs of `coupling`, then how many there are."
  [root]
  (let [analyses (analyze root)
        pairs    (coupling analyses)]
    (doseq [{:keys [commits files]} pairs
            :let [[a b] files]]
      (println (format "%d commits in common: %s (%.0f%% of its own), %s (%.0f%%)"
                       commits (:file a) (* 100.0 (:share a)) (:file b) (* 100.0 (:share b)))))
    (println (str "pairs of files that change together without a require: " (count pairs)))
    (run! println (keep not-analyzed analyses))))

(defn- print-check
  "Prints the lines that got worse on the branch, see `check`, then how many
  files did, and how many functions were fixed. The exit code: 0 when nothing got
  worse, 1 when something did or a file does not parse, 2 when there is nothing to
  compare to."
  [root]
  (try
    (let [{:keys [base analyses]} (check root)
          found (keep #(seq (concat (summary/declines %) (some-> (not-analyzed %) (list)))) analyses)]
      (run! println (flatten found))
      (println (format "%s since %s: %d got worse, %s fixed"
                       (summary/counted (count analyses) "changed file")
                       (subs base 0 7)
                       (count found)
                       (summary/counted (transduce (keep :fixed) + 0 analyses) "unhealthy function")))
      (if (seq found) 1 0))
    (catch Exception e
      (binding [*out* *err*] (println "not checked:" (ex-message e)))
      2)))

(defn- find-file
  "Among `analyses`, that of the file at `path`, absolute or from `root`."
  [root path analyses]
  (let [canonical #(.getCanonicalFile (.toFile (.resolve (.toPath (io/file root)) ^String %)))
        wanted    (canonical path)]
    (first (filter #(= wanted (canonical (:file %))) analyses))))

(defn- print-file
  "Prints what the project knows of a file, the lines to blame, then the files that
  change with it, with their whole path. The exit code: 0, or 2 when it is not one
  of the source files."
  [root path]
  (if-let [{:keys [file unhealthy error] :as analysis} (find-file root path (:analyses (trend root (analyze root))))]
    (do
      (println (str file ": "
                    (when-not error (str (summary/counted (count unhealthy) "unhealthy function") ", "))
                    (summary/context analysis)))
      (run! println (summary/places analysis))
      (doseq [[other n] (summary/partners analysis)]
        (println (str "changes with " other " (" (summary/counted n "commit") ")")))
      (some-> (not-analyzed analysis) (println))
      0)
    (binding [*out* *err*]
      (println (str "not a source file that Git knows, tests aside: " path))
      2)))

(def ^:private OPTIONS #{"--check" "--coupling" "--file"})

(defn -main
  "Prints the hotspots of a repository, that of the current directory by default.
  With `--check`, what got worse on the branch, and exits with an error if any.
  With `--coupling`, the files that change together without a require.
  With `--file` and a path, what the project knows of this file."
  [& args]
  (let [option (some OPTIONS args)
        path   (when (= "--file" option)
                 (or (second (drop-while (complement #{"--file"}) args)) ""))
        root   (or (first (remove (conj OPTIONS path) args)) ".")]
    (case option
      "--check"    (System/exit (print-check root))
      "--coupling" (print-coupling root)
      "--file"     (System/exit (print-file root path))
      (print-hotspots root))
    (shutdown-agents)))
