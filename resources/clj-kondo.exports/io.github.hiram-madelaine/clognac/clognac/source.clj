(ns clognac.source
  "Quality rules that read one source file, with absolute thresholds.

  Nothing here knows about Git, the rest of the project or an editor."
  (:require [clojure.string :as str]
            [rewrite-clj.node :as node]
            [rewrite-clj.parser :as parser]))

(def CONDITIONALS
  "Heads of the forms that branch or loop."
  #{"if" "if-not" "if-let" "if-some" "when" "when-not" "when-let" "when-some" "when-first"
    "cond" "condp" "case" "cond->" "cond->>" "for" "doseq" "loop" "while" "dotimes" "catch"})

(def CONTAINERS
  "Heads of the forms whose elements are functions of their own.

  - the methods of a type or a protocol;
  - the branches of a reader conditional, `(:clj ... :cljs ...)`."
  #{"defrecord" "deftype" "extend-type" "extend-protocol" "do" ":clj" ":cljs" ":default"})

(def THRESHOLDS
  "Beyond any of these, a function is unhealthy: see `violations`.

  `:bump` is the levels beyond which a block of conditionals counts as a bump.
  Two are common in healthy code: a guard in a `doseq`, a `when` around an
  optional element of a view, a `cond->` in a `when`.

  `:operators` and `:operator-levels` are both to be passed by the same test:
  a flat `(and a b c d)` reads well, whatever its length.

  `:entries` is not about health: beyond it, a map or a call is a table."
  {:depth 3, :bump 2, :bumps 1, :lines 70, :conditions 9, :operators 2, :operator-levels 1, :entries 14})

(def ^:dynamic *thresholds*
  "Those in use: `THRESHOLDS`, unless the caller binds others, as the plugin does."
  THRESHOLDS)

(defn- over? [rule value] (> value (*thresholds* rule)))

;; ---------------------------------------------------------------- reading nodes

(def ^:private IGNORED-TAGS #{:whitespace :newline :comma :comment :uneval})
(def ^:private COLLECTION-TAGS #{:list :fn :vector :map :set})
(def ^:private TRANSPARENT-TAGS #{:forms :reader-macro :meta})

(defn- children [n]
  (when (node/inner? n)
    (remove (comp IGNORED-TAGS node/tag) (node/children n))))

(defn- head
  "The text of the first element of a list, nil for any other node."
  [n]
  (when (#{:list :fn} (node/tag n))
    (some-> (first (children n)) (node/string))))

(defn- without-meta [n]
  (if (= :meta (node/tag n)) (recur (last (children n))) n))

(defn label
  "What a form defines, `f` in `(defn f [])`, or its head: `(read [this])`."
  [n]
  (let [named (some-> (second (children n)) (without-meta))]
    (if (and named (= :token (node/tag named)))
      (node/string named)
      (head n))))

(defn- nesting [n]
  (+ (if (COLLECTION-TAGS (node/tag n)) 1 0)
     (transduce (map nesting) max 0 (children n))))

;; ---------------------------------------------------------------- functions

(defn- ignore-marker?
  "Is it `#_:clognac/ignore`?"
  [n]
  (and (= :uneval (node/tag n))
       (some #(= ":clognac/ignore" (node/string %)) (node/children n))))

(defn- triage
  "The children, `:ignored` when they follow a `#_:clognac/ignore`, `:kept`
  otherwise.

  Another `#_` may stand in between, such as that of clj-kondo."
  [n]
  (reduce (fn [{:keys [ignore?] :as state} child]
            (cond
              (ignore-marker? child)          (assoc state :ignore? true)
              (IGNORED-TAGS (node/tag child)) state
              ignore?                         (-> state (assoc :ignore? false) (update :ignored conj child))
              :else                           (update state :kept conj child)))
          {:kept [] :ignored [] :ignore? false}
          (node/children n)))

(defn- container?
  "Is it made of functions, instead of being one?"
  [n]
  (or (CONTAINERS (head n)) (TRANSPARENT-TAGS (node/tag n))))

(defn functions
  "The top-level forms, and those of the `CONTAINERS`, but the ignored ones."
  [n]
  (let [h (head n)]
    (cond
      (#{"ns" "comment"} h) nil
      (container? n)        (mapcat functions (:kept (triage n)))
      h                     [n])))

(defn- ignored-functions
  "Those that `functions` leaves out because of a `#_:clognac/ignore`."
  [n]
  (when (container? n)
    (let [{:keys [kept ignored]} (triage n)]
      (concat (mapcat functions ignored)
              (mapcat ignored-functions (concat kept ignored))))))

(defn- position
  "Where a form is, or the conditional of a tree."
  [form]
  (select-keys (meta form) [:row :col :end-row :end-col]))

(defn- condition-trees
  "The conditionals of a form, each one as the vector of those nested in it, with
  its position as metadata. Those of `left-out`, a form within this one, do not
  count."
  ([n] (condition-trees n nil))
  ([n left-out]
   (let [nested (mapcat #(when-not (identical? left-out %) (condition-trees % left-out)) (children n))]
     (if (CONDITIONALS (head n)) [(with-meta (vec nested) (position n))] nested))))

(defn- depth [tree] (inc (transduce (map depth) max 0 tree)))
(defn- size [tree] (inc (transduce (map size) + 0 tree)))
(defn- bump? [tree] (over? :bump (depth tree)))

(defn- too-deep
  "The conditionals one level beyond the threshold, without those they hold."
  [trees]
  (nth (iterate (partial mapcat identity) trees) (:depth *thresholds*)))

(defn- height
  "How many lines a form spans."
  [n]
  (let [{:keys [row end-row]} (meta n)]
    (inc (- end-row row))))

(defn- statements?
  "Does a list run its elements one after the other? `do`, and what starts with
  a vector: `let`, `fn`, `with-open`..."
  [n]
  (or (#{"do" "try" "fn"} (head n))
      (some->> (second (children n)) (node/tag) (= :vector))))

(defn- table?
  "Is it a map or a call with many entries? They are read one at a time."
  [n]
  (case (node/tag n)
    :map  (over? :entries (quot (count (children n)) 2))
    :list (and (over? :entries (dec (count (children n))))
               (not (CONDITIONALS (head n)))
               (not (statements? n)))
    false))

(defn- parts
  "The children, but those of the bindings instead of the bindings of a `let`."
  [n]
  (let [[_ bindings & body] (children n)]
    (if (and bindings (re-find #"(let|loop)$" (or (head n) "")))
      (concat (children bindings) body)
      (children n))))

(defn- tables
  "The tables within a form.

  The props of a component, `[view {...}]`, are not one: a view is read as a whole."
  [n]
  (let [component? (and (= :vector (node/tag n))
                        (some->> (first (children n)) (node/tag) (= :token)))
        props?     (fn [part] (and component? (= :map (node/tag part))))]
    (mapcat (fn [part]
              (cond->> (tables part)
                (and (table? part) (not (props? part))) (cons part)))
            (parts n))))

(defn- too-long?
  "Has a form many lines, with a bump or many conditionals?

  Not when a table takes half of the lines, unless one of its entries is long, or
  the form without it."
  [n]
  (let [exceeds? (fn [lines trees]
                   (and (over? :lines lines)
                        (or (some bump? trees) (over? :conditions (transduce (map size) + 0 trees)))))
        excuse?  (fn [table]
                   (and (>= (* 2 (height table)) (height n))
                        (not (exceeds? (- (height n) (height table)) (condition-trees n table)))
                        (not-any? too-long? (children table))))]
    (and (exceeds? (height n) (condition-trees n))
         (not-any? excuse? (tables n)))))

(def ^:private TESTS-AMONG
  "By head of a branch, what picks its tests among the forms that follow."
  (merge (zipmap ["if" "if-not" "if-let" "if-some" "when" "when-not" "when-let" "when-some" "while"]
                 (repeat #(take 1 %)))
         {"cond"    #(take-nth 2 %)
          "cond->"  #(take-nth 2 (rest %))
          "cond->>" #(take-nth 2 (rest %))}))

(defn- branch-tests
  "The tests of all the branches of a form."
  [n]
  (let [nested (mapcat branch-tests (children n))]
    (if-let [pick (TESTS-AMONG (head n))]
      (concat (pick (rest (children n))) nested)
      nested)))

(def ^:private LOGICAL #{"and" "or"})

(defn- operands
  "The children, but the anonymous functions: the predicate given to `some` or
  `every?` is about one element, and is read on its own."
  [n]
  (remove #(or (= :fn (node/tag %)) (= "fn" (head %))) (children n)))

(defn- operators
  "How many `and` and `or` an infix language would need: 2 for `(and a b c)`.

  A conditional within a test is one more thing to work out: it counts as one."
  [n]
  (let [h (head n)]
    (transduce (map operators) +
               (cond
                 (LOGICAL h)      (max 0 (- (count (children n)) 2))
                 (CONDITIONALS h) 1
                 :else            0)
               (operands n))))

(defn- operator-levels [n]
  (+ (if (LOGICAL (head n)) 1 0)
     (transduce (map operator-levels) max 0 (operands n))))

(defn- tangled? [test]
  (and (over? :operators (operators test))
       (over? :operator-levels (operator-levels test))))

(defn violations
  "Why a function is unhealthy, after Adam Tornhill's \"bumpy road\": each
  `:reason` with its `:measure`, and the `:row`, `:col`, `:end-row` and
  `:end-col` of the expression to blame.

  - `:deep`: a conditional one level too far. Measured by the levels down to the
    last one it holds;
  - `:bumpy`: several blocks of nested conditionals, one after the other. Each
    one is to blame, and measured by how many there are;
  - `:long`: many lines, with such a block or many conditionals, a table aside.
    The whole function is to blame: there is no position;
  - `:tangled`: the test of a branch that nests `and` and `or`. Measured by its
    operators.

  A `def` is a table of data: its bumps and its lines do not count, they are
  those of entries that have nothing to do with one another."
  [n]
  (let [trees (condition-trees n)
        data? (= "def" (head n))
        bumps (filter bump? trees)
        blame (fn [reason measure culprit]
                (assoc (position culprit) :reason reason :measure measure))]
    (concat
     (for [tree (too-deep trees)]
       (blame :deep (+ (:depth *thresholds*) (depth tree)) tree))
     (when (and (not data?) (over? :bumps (count bumps)))
       (map #(blame :bumpy (count bumps) %) bumps))
     (when (and (not data?) (too-long? n))
       [{:reason :long, :measure (height n)}])
     (for [test (branch-tests n) :when (tangled? test)]
       (blame :tangled (operators test) test)))))

(defn- reasons
  "Each reason of these violations with its worst measure, `{:deep 6}`."
  [violations]
  (reduce (fn [worst {:keys [reason measure]}] (update worst reason (fnil max 0) measure))
          {}
          violations))

(defn- function-metrics [n]
  (let [line  (:row (meta n))
        found (violations n)]
    {:name    (label n)
     :line    line
     :lines   (height n)
     :data?   (= "def" (head n))
     :reasons (reasons found)
     :places  (vec (for [[line violations] (sort-by key (group-by #(:row % line) found))]
                     {:line line, :reasons (reasons violations)}))}))

(defn- unhealthy
  "The metrics of these functions, but the healthy ones."
  [metrics]
  (into [] (comp (filter (comp seq :reasons)) (map #(dissoc % :data?))) metrics))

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
  - `:unhealthy`: its unhealthy functions, `{:name :line :lines :reasons :places}`.
    The `:places` are the lines to blame, `{:line :reasons}`, each with the
    reasons and the measures that are its own;
  - `:ignored`: those that would be, without a `#_:clognac/ignore`."
  [text]
  (let [root      (parser/parse-string-all text)
        form      (ns-form root)
        functions (map function-metrics (functions root))
        code      (remove :data? functions)]
    {:ns        (some-> form (label))
     :requires  (some-> form (requires))
     :lines     (count (remove str/blank? (str/split-lines text)))
     :nesting   (nesting root)
     :longest   (when (seq code) (select-keys (apply max-key :lines code) [:name :line :lines]))
     :unhealthy (unhealthy functions)
     :ignored   (unhealthy (map function-metrics (ignored-functions root)))}))

(defn- worse?
  "Is there a reason that was not there, or a measure that grew? In a function
  that was already too long, the lines do not count: one more is not a decline."
  [old reasons]
  (some (fn [[reason measure]] (> measure (get old reason 0)))
        (cond-> reasons (:long old) (dissoc :long))))

(defn- newly-ignored
  "The `:ignored` functions that `base` did not ignore, with `:ignored` as their
  `:change` and that of their `:places`."
  [{:keys [ignored]} base]
  (let [known (frequencies (map :name (:ignored base)))
        mark  #(assoc % :change :ignored)]
    (vec (for [[name functions] (group-by :name ignored)
               function         (drop (known name 0) functions)]
           (update (mark function) :places (partial mapv mark))))))

(defn compare-with
  "Tells what changed in an analysis since `base`, that of an older version.

  - each unhealthy function has a `:change`: `:new` when it was healthy or did
    not exist, `:worse` when it has a reason it had not or a measure that grew,
    lines aside, nil otherwise. So has each of its `:places`, compared to the
    whole function as it was;
  - `:fixed`: how many functions are no longer unhealthy, or no longer there. To
    ignore one is not to fix it;
  - `:ignored`: only those that were not, with `:ignored` as their `:change`.

  Functions are matched by name, so a renamed one is both new and fixed. Those
  that share a name, such as the methods of a multimethod, are matched in order."
  [{:keys [unhealthy] :as analysis} base]
  (loop [[{:keys [name] :as function} & more] unhealthy
         before   (group-by :name (:unhealthy base))
         compared []]
    (if function
      (let [old    (first (before name))
            change (fn [{:keys [reasons] :as place}]
                     (assoc place :change (cond
                                            (nil? old)                      :new
                                            (worse? (:reasons old) reasons) :worse)))]
        (recur more
               (update before name rest)
               (conj compared (update (change function) :places (partial mapv change)))))
      (let [ignored (newly-ignored analysis base)
            gone    (reduce #(update %1 (:name %2) rest) before ignored)]
        (assoc analysis
               :unhealthy compared
               :fixed     (transduce (map count) + 0 (vals gone))
               :ignored   ignored)))))
