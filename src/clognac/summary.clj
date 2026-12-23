(ns clognac.summary
  "An analysis in words, short enough for a status bar and its tooltip."
  (:require [clojure.string :as str]))

(def ^:private in-words
  {:deep "too deep", :bumpy "bumpy", :long "too long"})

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

(defn details
  "The lines that explain `status`: one per unhealthy function."
  [{:keys [error unhealthy]}]
  (if error
    [error]
    (for [{:keys [name line reasons change]} unhealthy]
      (str name ", line " line ": " (str/join ", " (map in-words reasons))
           (when change (str " (" (clojure.core/name change) ")"))))))
