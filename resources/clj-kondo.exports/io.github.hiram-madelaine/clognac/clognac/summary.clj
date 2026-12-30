(ns clognac.summary
  "An analysis in words, short enough for a status bar and its tooltip."
  (:require [clojure.string :as str]))

(def IN-WORDS
  "The reasons of `clognac.source/violations`."
  {:deep "too deep", :bumpy "bumpy", :long "too long", :tangled "tangled condition"})

(defn- changes
  "` (+1 -2)`: one more unhealthy function, two fixed. Blank without a change."
  [{:keys [unhealthy fixed]}]
  (let [added (count (filter (comp #{:new} :change) unhealthy))
        parts (cond-> []
                (pos? added)        (conj (str "+" added))
                (pos? (or fixed 0)) (conj (str "-" fixed)))]
    (when (seq parts)
      (str " (" (str/join " " parts) ")"))))

(defn status
  "One line for a file, blank without an analysis."
  [{:keys [error unhealthy] :as analysis}]
  (cond
    (nil? analysis)    ""
    error              "Clognac: unreadable"
    (empty? unhealthy) (str "Clognac: healthy" (changes analysis))
    :else              (str "Clognac: " (count unhealthy) " unhealthy" (changes analysis))))

(defn why
  "Why a function is unhealthy, or one of its `:places`: `too deep (6)`, and
  whether that is `(new)`, `(worse)` or newly `(ignored)`."
  [{:keys [reasons change]}]
  (str (str/join ", " (for [[reason measure] reasons] (str (IN-WORDS reason) " (" measure ")")))
       (when change (str " (" (name change) ")"))))

(defn details
  "The lines that explain `status`: one per unhealthy function."
  [{:keys [error unhealthy]}]
  (if error
    [error]
    (for [{:keys [name line] :as function} unhealthy]
      (str name ", line " line ": " (why function)))))

(defn counted
  "`1 file`, `2 files`."
  [n thing]
  (str n " " thing (when (not= 1 n) "s")))

(defn- file-trend [{:keys [trend added?]}]
  (cond
    added?        "less than a year old"
    (nil? trend)  nil
    (pos? trend)  (str trend " more unhealthy than a year ago")
    (neg? trend)  (str (- trend) " fewer unhealthy than a year ago")))

(defn- growth
  "` (+88%)`, blank from nothing."
  [before now]
  (if (pos? before)
    (format " (%+.0f%%)" (* 100.0 (/ (- now before) before)))
    ""))

(defn trend
  "One line on the last 12 months, from `clognac.project/trend`. nil when the
  project is younger. The lines tell a decline from a project that grows."
  [{:keys [before now]}]
  (when before
    (str (counted (:unhealthy now) "unhealthy function") ", " (:unhealthy before) " a year ago"
         (growth (:unhealthy before) (:unhealthy now))
         "; " (counted (:lines now) "line") ", " (:lines before) " a year ago"
         (growth (:lines before) (:lines now)))))

(defn context
  "One line on what the project knows of a file, from `clognac.project/analyze`,
  and `clognac.project/trend` when it is known."
  [{:keys [error commits bus-factor tested?] :as analysis}]
  (->> [(str (counted commits "commit") " in 12 months")
        (condp = bus-factor
          nil nil
          0   "most of those who know it are gone"
          1   "1 author knows half of it"
          (str bus-factor " authors know half of it"))
        ;; without its name, a file that does not parse is never found tested
        (when-not error (if tested? "tested" "not tested"))
        (file-trend analysis)]
       (remove nil?)
       (str/join ", ")))

(defn partners
  "The files that change with this one, from the `:coupled` of
  `clognac.project/analyze`: `[file commits-in-common]`, the most commits first."
  [{:keys [coupled]}]
  (sort-by (juxt (comp - val) key) coupled))

(defn- file-name [path]
  (last (str/split path #"/")))

(defn changes-with
  "One line on the `partners` of a file, nil without any."
  [analysis]
  (when-let [[[file n] & others] (seq (partners analysis))]
    (str "changes with "
         (str/join ", " (cons (str (file-name file) " (" (counted n "commit") ")")
                              (for [[file n] others]
                                (str (file-name file) " (" n ")")))))))

(defn partner
  "One of the `partners`, with its directory: many files have the same name."
  [[file n]]
  (let [name (file-name file)]
    (str/trimr (str "changes with " name " (" (counted n "commit") ")  "
                    (subs file 0 (- (count file) (count name)))))))

(defn places
  "One line per place to blame in a file, `file:line: function: why`, as linters
  do: terminals and editors make a link of it."
  [{:keys [file unhealthy]}]
  (for [{:keys [name places]} unhealthy
        {:keys [line] :as place} places]
    (str file ":" line ": " name ": " (why place))))

(defn declines
  "The `places` that are new, worse or newly ignored in a file, once compared to
  what it was."
  [{:keys [unhealthy ignored] :as analysis}]
  (places (assoc analysis :unhealthy (for [function (sort-by :line (concat unhealthy ignored))]
                                       (update function :places (partial filter :change))))))
