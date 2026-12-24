(ns clognac.source
  "Quality rules that read one source file, with absolute thresholds.

  Nothing here knows about Git, the rest of the project or an editor."
  (:require [clojure.string :as str]
            [rewrite-clj.node :as node]
            [rewrite-clj.parser :as parser]))

(def conditionals
  "Heads of the forms that branch or loop."
  #{"if" "if-not" "if-let" "if-some" "when" "when-not" "when-let" "when-some" "when-first"
    "cond" "condp" "case" "cond->" "cond->>" "for" "doseq" "loop" "while" "dotimes" "catch"})

(def containers
  "Heads of the forms whose elements are functions of their own.

  - the methods of a type or a protocol;
  - the branches of a reader conditional, `(:clj ... :cljs ...)`."
  #{"defrecord" "deftype" "extend-type" "extend-protocol" "do" ":clj" ":cljs" ":default"})

(def thresholds
  "Beyond any of these, a function is unhealthy: see `reasons`.

  `:bump` is the levels beyond which a block of conditionals counts as a bump.
  Two are common in healthy code: a guard in a `doseq`, a `when` around an
  optional element of a view, a `cond->` in a `when`."
  {:depth 3, :bump 2, :bumps 1, :lines 70, :conditions 9})

;; ---------------------------------------------------------------- reading nodes

(def ^:private ignored-tags #{:whitespace :newline :comma :comment :uneval})
(def ^:private collection-tags #{:list :fn :vector :map :set})
(def ^:private transparent-tags #{:forms :reader-macro :meta})

(defn- children [n]
  (when (node/inner? n)
    (remove (comp ignored-tags node/tag) (node/children n))))

(defn- head
  "The text of the first element of a list, nil for any other node."
  [n]
  (when (#{:list :fn} (node/tag n))
    (some-> (first (children n)) node/string)))

(defn- without-meta [n]
  (if (= :meta (node/tag n)) (recur (last (children n))) n))

(defn- label
  "What a form defines, `f` in `(defn f [])`, or its head: `(read [this])`."
  [n]
  (let [named (some-> (second (children n)) without-meta)]
    (if (and named (= :token (node/tag named)))
      (node/string named)
      (head n))))

(defn- nesting [n]
  (+ (if (collection-tags (node/tag n)) 1 0)
     (transduce (map nesting) max 0 (children n))))

;; ---------------------------------------------------------------- functions

(defn- ignore-marker?
  "Is it `#_:clognac/ignore`?"
  [n]
  (and (= :uneval (node/tag n))
       (some #(= ":clognac/ignore" (node/string %)) (node/children n))))

(defn- children-to-check
  "The children, without those that follow a `#_:clognac/ignore`.

  Another `#_` may stand in between, such as that of clj-kondo."
  [n]
  (:kept (reduce (fn [{:keys [ignore?] :as state} child]
                   (cond
                     (ignore-marker? child)          (assoc state :ignore? true)
                     (ignored-tags (node/tag child)) state
                     ignore?                         (assoc state :ignore? false)
                     :else                           (update state :kept conj child)))
                 {:kept [] :ignore? false}
                 (node/children n))))

(defn- functions
  "The top-level forms, and those of the `containers`, but the ignored ones."
  [n]
  (let [h (head n)]
    (cond
      (#{"ns" "comment"} h)                               nil
      (or (containers h) (transparent-tags (node/tag n))) (mapcat functions (children-to-check n))
      h                                                   [n])))

(defn- condition-trees
  "The conditionals of a form, each one as the vector of those nested in it."
  [n]
  (let [nested (mapcat condition-trees (children n))]
    (if (conditionals (head n)) [(vec nested)] nested)))

(defn- depth [tree] (inc (transduce (map depth) max 0 tree)))
(defn- size [tree] (inc (transduce (map size) + 0 tree)))

(defn- reasons
  "Why a function is unhealthy, after Adam Tornhill's \"bumpy road\".

  - `:deep`: too many levels of conditionals;
  - `:bumpy`: several blocks of nested conditionals, one after the other;
  - `:long`: many lines, with such a block or many conditionals.

  A `def` is a table of data: only its depth counts, the bumps and the lines
  are those of entries that have nothing to do with one another."
  [n lines]
  (let [trees (condition-trees n)
        data? (= "def" (head n))
        over? (fn [rule value] (> value (thresholds rule)))
        bump? (fn [tree] (over? :bump (depth tree)))]
    (cond-> []
      (over? :depth (transduce (map depth) max 0 trees))
      (conj :deep)

      (and (not data?) (over? :bumps (count (filter bump? trees))))
      (conj :bumpy)

      (and (not data?)
           (over? :lines lines)
           (or (some bump? trees) (over? :conditions (transduce (map size) + 0 trees))))
      (conj :long))))

(defn- function-metrics [n]
  (let [{:keys [row end-row]} (meta n)
        lines (inc (- end-row row))]
    {:name (label n), :line row, :lines lines, :data? (= "def" (head n)), :reasons (reasons n lines)}))

;; ---------------------------------------------------------------- the ns form

(defn- ns-form [root]
  (first (filter #(= "ns" (head %)) (children root))))

(defn- requires
  "Every symbol of the `:require` clauses, aliases and refers included.

  Enough to know whether a namespace is among them, reader conditionals or not."
  [form]
  (->> (children form)
       (filter #(#{":require" ":require-macros" ":use"} (head %)))
       (mapcat #(tree-seq node/inner? children %))
       (filter #(= :token (node/tag %)))
       (into #{} (map node/string))))

;; ---------------------------------------------------------------- entry points

(defn analyze
  "The metrics of the text of a Clojure file. Throws when it does not parse.

  - `:ns`, `:requires`: its name, and the symbols it requires;
  - `:lines`: lines that are not blank;
  - `:nesting`: deepest nesting of `(`, `[` and `{`;
  - `:longest`: its longest function, `{:name :line :lines}`;
  - `:unhealthy`: its unhealthy functions, `{:name :line :lines :reasons}`."
  [text]
  (let [root      (parser/parse-string-all text)
        form      (ns-form root)
        functions (map function-metrics (functions root))
        code      (remove :data? functions)]
    {:ns        (some-> form label)
     :requires  (some-> form requires)
     :lines     (count (remove str/blank? (str/split-lines text)))
     :nesting   (nesting root)
     :longest   (when (seq code) (dissoc (apply max-key :lines code) :data? :reasons))
     :unhealthy (into [] (comp (filter (comp seq :reasons)) (map #(dissoc % :data?))) functions)}))

(defn compare-with
  "Tells what changed in an analysis since `base`, that of an older version.

  - each unhealthy function has a `:change`: `:new` when it was healthy or did
    not exist, `:worse` when it has a reason it had not, nil otherwise;
  - `:fixed`: how many functions are no longer unhealthy, or no longer there.

  Functions are matched by name, so a renamed one is both new and fixed. Those
  that share a name, such as the methods of a multimethod, are matched in order."
  [{:keys [unhealthy] :as analysis} base]
  (loop [[{:keys [name reasons] :as function} & more] unhealthy
         before   (group-by :name (:unhealthy base))
         compared []]
    (if function
      (let [old    (first (before name))
            change (cond
                     (nil? old)                                :new
                     (not-every? (set (:reasons old)) reasons) :worse)]
        (recur more (update before name rest) (conj compared (assoc function :change change))))
      (assoc analysis
             :unhealthy compared
             :fixed     (transduce (map count) + 0 (vals before))))))
