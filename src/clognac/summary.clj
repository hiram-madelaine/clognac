(ns clognac.summary
  "An analysis in words, short enough for a status bar and its tooltip."
  (:require [clojure.string :as str]))

(def ^:private in-words
  {:deep "too deep", :bumpy "bumpy", :long "too long"})

(defn status
  "One line for a file, blank without an analysis."
  [{:keys [error unhealthy] :as analysis}]
  (cond
    (nil? analysis)    ""
    error              "Clognac: unreadable"
    (empty? unhealthy) "Clognac: healthy"
    :else              (str "Clognac: " (count unhealthy) " unhealthy")))

(defn details
  "The lines that explain `status`: one per unhealthy function."
  [{:keys [error unhealthy]}]
  (if error
    [error]
    (for [{:keys [name line reasons]} unhealthy]
      (str name ", line " line ": " (str/join ", " (map in-words reasons))))))
