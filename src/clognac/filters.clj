(ns clognac.filters
  "What narrows down the hotspots of a project.

  Each filter keeps those that have one value. What is chosen is a map,
  `{id value}`, without the filters that are not used: false and nil are values."
  (:require [clognac.project :as project]
            [clognac.summary :as summary]
            [clojure.string :as str]))

(defn- plain
  "The same text for a path and the namespace it holds, whatever the case."
  [text]
  (str/lower-case (str/escape text {\_ \-, \/ \.})))

(defn named?
  "Whether the name of a function, or the path of a file, contains `text`."
  [text name]
  (str/includes? (plain name) (plain text)))

(defn- with-name
  "The files whose path contains `text`, and the others as if their only unhealthy
  functions were those whose name does."
  [text hotspots]
  (project/hotspots (map (fn [{:keys [file] :as hotspot}]
                           (cond-> hotspot
                             (not (named? text file))
                             (update :unhealthy (partial filterv #(named? text (:name %))))))
                         hotspots)))

(defn- with-reason
  "The hotspots, as if the only unhealthy functions were those with this reason."
  [reason hotspots]
  (project/hotspots (map (fn [hotspot]
                           (update hotspot :unhealthy (partial filterv #(contains? (:reasons %) reason))))
                         hotspots)))

(defn- about-files
  "How a filter reads and compares `metric`, which a file has only one of."
  [metric]
  {:values (comp vector metric)
   :narrow (fn [value hotspots] (filter #(= value (metric %)) hotspots))})

(defn- module-name
  "A module in words, nil being that of the root."
  [module]
  (or module "root module"))

(defn- authors [bus-factor]
  (get {nil "never committed", 0 "mostly gone", 1 "1 author"}
       bus-factor
       (str bus-factor " authors")))

(defn- direction
  "Where a file goes since a year ago, nil when it is not known. One that did not
  exist is not getting worse, it is `:added`."
  [{:keys [trend added?]}]
  (cond
    added?        :added
    (nil? trend)  nil
    (pos? trend)  :worse
    (neg? trend)  :better
    :else         :same))

(def NAME
  "The filter whose value is typed, and not chosen as in the `FILTERS`."
  {:id     :name
   :narrow with-name
   :words  #(str "\"" % "\"")})

(def FILTERS
  "In the order to show them.

  - `:label`, `:help`: its name, and what it is about when that is not enough;
  - `:values`: those of a hotspot, one per function or one for the file;
  - `:narrow`: keeps the hotspots with a value;
  - `:words`: a value in words."
  [(assoc (about-files :module)
          :id    :module
          :label "Module"
          :help  "The closest directory with a deps.edn, a shadow-cljs.edn or a project.clj"
          :words module-name)
   {:id     :violation
    :label  "Violation"
    :values (comp (partial mapcat (comp keys :reasons)) :unhealthy)
    :narrow with-reason
    :words  summary/IN-WORDS}
   (assoc (about-files :tested?)
          :id    :tests
          :label "Tests"
          :words {true "tested", false "not tested"})
   (assoc (about-files :bus-factor)
          :id    :authors
          :label "Authors"
          :help  "How many active authors know half of the file"
          :words authors)
   (assoc (about-files direction)
          :id    :trend
          :label "Trend"
          :help  "Whether the file has more unhealthy functions than a year ago"
          :words {nil "trend unknown", :worse "getting worse", :same "unchanged", :better "getting better"
                  :added "less than a year old"})])

(defn narrow
  "The hotspots that have all that is chosen."
  [chosen hotspots]
  (reduce (fn [kept {:keys [id narrow]}]
            (if (contains? chosen id) (narrow (chosen id) kept) kept))
          hotspots
          (cons NAME FILTERS)))

(defn options
  "The values to choose from, `{:text :value}`, with how many functions or files
  have each among those that the other filters keep."
  [{:keys [id values words]} chosen hotspots]
  (for [[value n] (sort-by key (frequencies (mapcat values (narrow (dissoc chosen id) hotspots))))]
    {:text (str (words value) " (" n ")"), :value value}))

(defn several-modules?
  "Whether these hotspots are not all of the same module."
  [hotspots]
  (< 1 (count (distinct (map :module hotspots)))))

(defn by-module
  "The `:hotspots` of each module, in the same order, its `:name` and how many
  `:unhealthy` functions it has. The modules that have the most come first."
  [hotspots]
  (->> (group-by :module hotspots)
       (map (fn [[module hotspots]]
              {:name      (module-name module)
               :unhealthy (transduce (map (comp count :unhealthy)) + 0 hotspots)
               :hotspots  hotspots}))
       (sort-by (juxt (comp - :unhealthy) :name))))

(defn useful?
  "Whether a filter is worth showing: not that of the modules when there is only one."
  [{:keys [id]} hotspots]
  (or (not= :module id) (several-modules? hotspots)))

(defn in-words
  "What is chosen in a filter, nil when it is not used."
  [{:keys [id words]} chosen]
  (when (contains? chosen id)
    (words (chosen id))))

(defn all-in-words
  "All that is chosen, blank without any."
  [chosen]
  (str/join ", " (keep #(in-words % chosen) (cons NAME FILTERS))))
