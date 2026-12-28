(ns clognac.kondo-test
  "The clj-kondo hook reports the same functions as Clognac."
  (:require [clj-kondo.core :as clj-kondo]
            [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is]])
  (:import [java.io File]))

(def ^:private config-dir "resources/clj-kondo.exports/io.github.hiram-madelaine/clognac")

(defn- findings
  "The messages of the hook on the text of a file, sorted."
  [extension text]
  (let [file (File/createTempFile "clognac" extension)]
    (try
      (spit file text)
      (->> (clj-kondo/run! {:lint       [(str file)]
                            :cache      false
                            :config-dir config-dir})
           :findings
           (filter (comp #{:clognac/unhealthy} :type))
           (map :message)
           sort)
      (finally (.delete file)))))

(def ^:private deep "(when a (if b (if c (if d 1 2) 3) 4))")
(def ^:private tangled "(if (and a (or b c) (or d e)) 1 2)")

(def ^:private code
  (str/join "\n\n"
            ["(ns a (:require [clojure.test :refer [deftest]]))"
             "(defn healthy [a] (when a 1))"
             (str "(defn ^:private f \"doc\" [a b c d]\n  " deep ")")
             (str "(defn- g [a b c d e]\n  " tangled ")")
             (str "(defn h [a b c d]\n  " deep "\n  " deep ")")
             (str "(defn i [a b c d]" (str/join (repeat 71 "\n")) deep ")")
             (str "(defmulti m identity)\n(defmethod m 1 [a b c d] " deep ")")
             (str "(defrecord R [a b c d]\n  Object\n  (toString [_] " deep ")\n  (hashCode [_] 1))")
             (str "(deftest t (let [a 1 b 2 c 3 d 4] " deep "))")
             (str "(do (def k (fn [a b c d] " deep ")))")]))

(deftest up-to-date
  (are [file] (= (slurp (str "src/clognac/" file)) (slurp (str config-dir "/clognac/" file)))
    ;; when it fails: cp src/clognac/{source,summary}.clj <config-dir>/clognac/
    "source.clj"
    "summary.clj"))

(deftest same-as-clognac
  (let [expected (sort (map #(str (:name %) ": " (summary/why %)) (:unhealthy (source/analyze code))))]
    (is (= 8 (count expected)))
    (is (= expected (findings ".clj" code)))
    (is (= expected (findings ".cljs" code)))))

(deftest ignored
  (are [ignore] (empty? (findings ".clj" (str "(ns a)\n" ignore "\n(defn f [a b c d] " deep ")\n"
                                              ignore "\n(defrecord R [a b c d] Object (toString [_] " deep "))")))
    "#_:clj-kondo/ignore"
    "#_{:clj-kondo/ignore [:clognac/unhealthy]}"))
