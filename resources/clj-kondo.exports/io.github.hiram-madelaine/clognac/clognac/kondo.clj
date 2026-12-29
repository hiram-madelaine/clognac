(ns clognac.kondo
  "The rules of `clognac.source` as a clj-kondo hook.

  clj-kondo runs what is in this directory and nothing else: `source.clj` and
  `summary.clj` are copies of those of `src`, for it does not install links, and
  `rewrite-clj` is replaced by the nodes of clj-kondo."
  (:require [clj-kondo.hooks-api :as api]
            [clognac.source :as source]
            [clognac.summary :as summary]))

(defn- place
  "Where the name of a function is. Not the start of its form: a
  `#_:clj-kondo/ignore` only covers what is inside."
  [function]
  (let [[head named] (:children function)]
    (select-keys (meta (if (api/token-node? named) named head)) [:row :col :end-row :end-col])))

(defn check
  "Reports what makes the functions of a form unhealthy, where it is, or on the
  name of the function when it is about the whole of it. nil, for clj-kondo to go
  on with the form as it is."
  [{:keys [node]}]
  (doseq [function (source/functions node)
          {:keys [reason measure] :as violation} (source/violations function)]
    (api/reg-finding! (assoc (merge (place function) (dissoc violation :reason :measure))
                             :type    :clognac/unhealthy
                             :message (str (source/label function) ": "
                                           (summary/why {:reasons {reason measure}}))))))
