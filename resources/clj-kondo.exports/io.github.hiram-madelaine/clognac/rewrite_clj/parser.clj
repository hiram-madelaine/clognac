(ns rewrite-clj.parser
  "`clognac.source` requires it, but clj-kondo has already parsed the file.")

(defn parse-string-all [_]
  (throw (ex-info "Not available in a clj-kondo hook" {})))
