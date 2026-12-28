(ns rewrite-clj.node
  "What `clognac.source` needs of rewrite-clj, over the nodes of clj-kondo."
  (:require [clj-kondo.hooks-api :as api]))

(def tag api/tag)
(def children :children)
(def inner? (comp some? :children))
(def string str)
