(ns clognac.kondo-test
  "The clj-kondo hook reports the same violations as Clognac, on the same lines."
  (:require [clj-kondo.core :as clj-kondo]
            [clognac.source :as source]
            [clognac.summary :as summary]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is]])
  (:import [java.io File]))

(def ^:private CONFIG-DIR "resources/clj-kondo.exports/io.github.hiram-madelaine/clognac")

(defn- findings
  "The lines and the messages of the hook on the text of a file, sorted."
  [extension text]
  (let [file (File/createTempFile "clognac" extension)]
    (try
      (spit file text)
      (->> (clj-kondo/run! {:lint       [(str file)]
                            :cache      false
                            :config-dir CONFIG-DIR})
           (:findings)
           (filter (comp #{:clognac/unhealthy} :type))
           (map (juxt :row :message))
           (sort))
      (finally (.delete file)))))

(def ^:private DEEP "(when a (if b (if c (if d 1 2) 3) 4))")
(def ^:private TANGLED "(if (and a (or b c) (or d e)) 1 2)")

(def ^:private CODE
  (str/join "\n\n"
            ["(ns a (:require [clojure.test :refer [deftest]]))"
             "(defn healthy [a] (when a 1))"
             (str "(defn ^:private f \"doc\" [a b c d]\n  " DEEP ")")
             (str "(defn- g [a b c d e]\n  " TANGLED "\n  #" TANGLED ")")
             (str "(defn h [a b c d]\n  " DEEP "\n  " DEEP ")")
             (str "(defn i [a b c d]" (str/join (repeat 71 "\n")) DEEP ")")
             (str "(defmulti m identity)\n(defmethod m 1 [a b c d] " DEEP ")")
             (str "(defrecord R [a b c d]\n  Object\n  (toString [_] " DEEP ")\n  (hashCode [_] 1))")
             (str "(deftest t (let [a 1 b 2 c 3 d 4] " DEEP "))")
             (str "(do (def k (fn [a b c d] " DEEP ")))")]))

(deftest up-to-date
  (are [file] (= (slurp (str "src/clognac/" file)) (slurp (str CONFIG-DIR "/clognac/" file)))
    ;; when it fails: cp src/clognac/{source,summary}.clj <config-dir>/clognac/
    "source.clj"
    "summary.clj"))

(deftest same-as-clognac
  (let [expected (sort (for [{:keys [name places]}  (:unhealthy (source/analyze CODE))
                             {:keys [line reasons]} places
                             reason                 reasons]
                         [line (str name ": " (summary/why {:reasons [reason]}))]))]
    (is (= 13 (count expected)))
    (is (= expected (findings ".clj" CODE)))
    (is (= expected (findings ".cljs" CODE)))))

(deftest ignored
  (are [ignore] (empty? (findings ".clj" (str "(ns a)\n" ignore "\n(defn f [a b c d] " DEEP ")\n"
                                              ignore "\n(defrecord R [a b c d] Object (toString [_] " DEEP "))")))
    "#_:clj-kondo/ignore"
    "#_{:clj-kondo/ignore [:clognac/unhealthy]}"))
