# Clognac

- Before changing a file: `bb -cp src -m clognac.project --file <path>`, to know what changes with it and whether it is tested.
- Before finishing: `./test.sh`, and `bb -cp src -m clognac.project --check`, which prints what got worse on the branch.
- Without babashka, `clojure -M` instead of `bb -cp src`: the same, but slower.
- After a change to `source.clj` or `summary.clj`, copy them for the clj-kondo hook, or a test fails:
  `cp src/clognac/{source,summary}.clj resources/clj-kondo.exports/io.github.hiram-madelaine/clognac/clognac/`
- Never add `#_:clognac/ignore` nor change a threshold without asking: fix the function.
- Constants, i.e. a `def` of a plain value, are in `UPPER-KEBAB-CASE`, tests included.
- In a threading macro, functions of one argument keep their parentheses: `(-> s (str/trim))`, not `(-> s str/trim)`.
