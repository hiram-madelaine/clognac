(ns clognac.summary
  "An analysis in words, short enough for a status bar and its tooltip."
  (:require [clojure.string :as str]))

(def ^:private in-words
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
  "Why a function is unhealthy, and whether that is `(new)` or `(worse)`."
  [{:keys [reasons change]}]
  (str (str/join ", " (map in-words reasons))
       (when change (str " (" (name change) ")"))))

(defn details
  "The lines that explain `status`: one per unhealthy function."
  [{:keys [error unhealthy]}]
  (if error
    [error]
    (for [{:keys [name line] :as function} unhealthy]
      (str name ", line " line ": " (why function)))))

(defn- counted [n thing]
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

(defn places
  "One line per unhealthy function of a file, `file:line: name: why`, as linters
  do: terminals and editors make a link of it."
  [{:keys [file unhealthy]}]
  (for [{:keys [name line] :as function} unhealthy]
    (str file ":" line ": " name ": " (why function))))

(defn hotspot
  "One line for a file among those of `clognac.project/hotspots`."
  [{:keys [file unhealthy commits]}]
  (str file " - " (count unhealthy) " unhealthy, " (counted commits "commit") " in 12 months"))