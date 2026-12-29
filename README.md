<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="intellij/src/main/resources/META-INF/pluginIcon_dark.svg">
    <img src="intellij/src/main/resources/META-INF/pluginIcon.svg" width="160" alt="Clognac logo: a cognac glass drawn with two parentheses">
  </picture>
</p>

# Clognac - the health of your Clojure namespaces, while you read them

*Clognac* = **Cl**ojure + **cognac**. It tells which namespaces of a project are hard to change, and why: functions with too many conditionals, files that change all the time, code that nobody tests or that nobody left knows.

> [!NOTE]
> Work in progress. The analysis works, from the command line. The IntelliJ plugin, next to [Cursive](https://cursive-ide.com), is a first draft: it shows the unhealthy functions of the file being read, and what the project knows of this file.

## Try it

```shell
git clone https://github.com/hiram-madelaine/clognac.git && cd clognac
clojure -M -m clognac.project path/to/a/git/repository
```

It prints the files with unhealthy functions, those that have the most first, then those that change the most. Under this table come the lines to blame in these functions, with the reasons and the measure of each:

```text
src/a/foo.clj:47: parse-order: too deep (6)
src/a/foo.clj:121: total: tangled condition (3)
```

Both stop at 30 files. The last lines are about the whole project, and tell whether it declines or only grows:

```text
12 of 80 files have unhealthy functions
31 unhealthy functions, 20 a year ago (+55%); 9100 lines, 7000 a year ago (+30%)
```

Nothing to configure, and the project is only read, never loaded.

## On a branch

With `--check`, it only prints what got worse since the branch left the main one, committed or not, and exits with 1 if anything did: for CI, a Git hook, or a coding agent.

```shell
clojure -M -m clognac.project --check path/to/a/git/repository
```

```text
src/a/foo.clj:47: parse-order: too deep (6) (worse)
src/a/foo.clj:121: total: tangled condition (3) (new)
src/a/bar.clj:12: routes: too long (90) (ignored)
5 changed files since 5521a35: 2 got worse, 1 unhealthy function fixed
```

What was already unhealthy passes, as long as it does not get worse. Two more things do not pass:

* a new `#_:clognac/ignore` before an unhealthy function: it is not a repair, someone has to agree. Once merged, it is no longer reported;
* a file that does not parse.

It exits with 2 when there is nothing to compare to, such as in a clone without its history. This is the default of GitHub Actions: ask for all of it.

```yaml
- uses: actions/checkout@v4
  with:
    fetch-depth: 0
```

The main branch is `origin/HEAD`, `main` or `master`. For another one: `git remote set-head origin develop`, in CI too, after the checkout. On the main branch itself, only what is not pushed yet is checked.

A hook of Claude Code only blocks on 2, and only reads the errors:

```shell
clojure -M -m clognac.project --check >&2 || exit 2
```

## In IntelliJ

The status bar shows how many functions of the file are unhealthy; its tooltip says which ones and why. A click lists them, and choosing one goes to its line. On a branch, it also tells what you changed since you left the main one: `3 unhealthy (+1 -2)` means one more unhealthy function and two fixed, and the list marks those that are new or worse: with one more reason, or a measure that grew, the number of lines aside. It follows the file being read, and its changes one second after the last keystroke.

A small glass in the gutter marks each line to blame, such as the test that is tangled; its tooltip says why. It goes with the status bar: without the Clognac widget, there is none.

The last line of the tooltip is about the file in the project: `42 commits in 12 months, 1 author knows half of it, not tested`. It dates from the opening of the project.

The *Clognac* tool window, on the left or from *Tools | Clognac: Hotspots*, lists the files of the project with unhealthy functions, those that have the most first, then those that change the most. In a monorepo, they are under their modules, those with the most unhealthy functions first. Under each file: its commits, authors and tests, how many more or fewer unhealthy functions it has than a year ago, then these functions, with the reasons. Below the list, a line compares the project to what it was a year ago. Double-click a function, or press Enter, to go to it; the other way round, the file being read is expanded and selected in the list, when it is there; type to search the files and the functions; the buttons at the top expand or collapse everything. Five filters, above the list, add up: *Module*, in a monorepo, only keeps the files of one module; *Violation*, the functions that are too deep, bumpy, too long or tangled; *Tests*, the files that are tested or not; *Authors*, those that so many active authors know half of; *Trend*, those that are getting worse or better: they have more or fewer unhealthy functions than a year ago, when they already existed. They only offer what the project has, and a cross clears each one. The project is analyzed when the tool window first opens, then with its *Refresh* button, on what is saved.

*Settings | Tools | Clognac* holds what each project can change: whether the list follows the file being read, and the thresholds of the functions that are too long, too deep or tangled. They apply at once to the file being read, and to the list with *Refresh*, which it offers when they have changed. Only the plugin follows them: `--check` and the clj-kondo hook keep the default ones, so they may report a function that the IDE finds healthy, or the other way round.

To build the plugin, with Java 17:

```shell
cd intellij && ./gradlew buildPlugin
```

Then *Settings | Plugins | ⚙ | Install Plugin from Disk…*, pick `intellij/build/distributions/clognac-0.1.0.zip`, and restart. It needs IntelliJ 2023.3 or later; it has been tried on 2026.2 only.

## With clj-kondo

The rules on the functions also run as a [clj-kondo](https://github.com/clj-kondo/clj-kondo) hook, so wherever clj-kondo does: editors, clojure-lsp, CI. Add Clognac to the `deps.edn` of the project, with a commit of `master`:

```clojure
:aliases {:clognac {:extra-deps {io.github.hiram-madelaine/clognac {:git/sha "..."}}}}
```

then copy its configuration, once:

```shell
mkdir -p .clj-kondo
clj-kondo --lint "$(clojure -A:clognac -Spath)" --copy-configs --skip-lint
```

```text
src/a/foo.clj:47:9: warning: parse-order: too deep (6)
```

To leave a function out, write `#_{:clj-kondo/ignore [:clognac/unhealthy]}` before it, not before the expression to blame, where it has no effect: the hook does not see `#_:clognac/ignore`. Set the level of `:clognac/unhealthy` under `:linters`, as for any other.

## What it looks at

In the file (`clognac.source`):

| Metric | Meaning |
|---|---|
| `:unhealthy` | the functions that break one of the rules below, with their line, the reasons and the measure of each, and the lines to blame |
| `:ignored` | those that would be unhealthy, without a `#_:clognac/ignore` |
| `:longest` | the longest function |
| `:nesting` | the deepest nesting of `(`, `[` and `{` |
| `:lines` | the lines that are not blank |

In the project (`clognac.project`):

| Metric | Meaning |
|---|---|
| `:commits` | commits over the last 12 months |
| `:bus-factor` | how many active authors gather half of the lines, 0 when the knowledge is gone |
| `:tested?` | a test namespace requires it, or bears its name followed by `-test` |
| `:module` | the closest directory with a `deps.edn`, a `shadow-cljs.edn` or a Leiningen `project.clj`, blank for the root |
| `:trend` | how many more unhealthy functions than 12 months before the last commit, all of them for a new file |

A function is unhealthy when it is:

* `:deep`: more than 3 levels of conditionals;
* `:bumpy`: more than one block with at least 3 levels of conditionals, one after the other;
* `:long`: more than 70 lines, with such a block or more than 9 conditionals. A table is read one entry at a time: when a map or a call of at least 15 entries takes half of the function, each entry is judged alone, and so is the function without the table;
* `:tangled`: a branch whose test has more than 2 logical operators, with an `and` or an `or` inside another. `(and a b c)` has 2, and a conditional in the test counts as one. What is inside an anonymous function, such as the predicate of a `some`, does not count. Give the condition a name.

The measure of a reason, 6 in `too deep (6)`, is the number of levels, of blocks, of lines, or of operators in the worst test.

The lines to blame are those of the conditionals one level too deep, of each of the bumps, of the tests that are tangled, and the first line of a function that is too long. Each one has its own measure: a test with 3 operators says 3, even when another one has 5.

To leave a function out, write `#_:clognac/ignore` before it, as you would with clj-kondo.

The thresholds are absolute: the health of a namespace does not depend on that of the others. Those above are the default ones, and the only ones outside of the plugin.

## Known limits

* Only the conditionals of `clojure.core` count, by their name: a macro that branches is not seen.
* `:tangled` looks at the tests of `if`, `when`, `while`, `cond`, `cond->` and their variants, not at the `:when` of a `for` or a `doseq`.
* Some tables are not recognized, and their function is `:long` although it is easy to read: nested vectors, such as routes, and a map in a vector after a name, `[row {...}]`, which looks like a component and its props. Ignore them.
* The clj-kondo hook only sees what `def`, `defn`, `defn-`, `defmacro`, `defmethod`, `deftest`, `defrecord`, `deftype`, `extend-type` and `extend-protocol` define. For a macro of yours, add it to the `:hooks` of your configuration, with `clognac.kondo/check`.
* `:tested?` says that a test loads the namespace, not that it covers it.
* The tests are the files under a `test` directory.
* A renamed file starts a new history. `:trend` follows it, as long as Git recognizes it.
* `--check` compares a function to the worst it had: one more tangled test, no worse than the first, is not seen. An unhealthy function that is renamed, moved to another file, or no longer ignored, is new. The tests are not checked, nor a file that did not parse before.
* `:trend` counts the unhealthy functions: one that gets worse, or is replaced by another, does not change it. It is blank when the project is younger than a year, or when a version of the file does not parse.

## Development

```shell
./test.sh
```

The clj-kondo hook has its own copy of `source.clj` and `summary.clj`: after a change to one of them, a test fails until it is copied again:

```shell
cp src/clognac/{source,summary}.clj resources/clj-kondo.exports/io.github.hiram-madelaine/clognac/clognac/
```

Clognac is developed with Clognac: a test fails when one of its own functions is unhealthy. Fix the function, not the threshold.

## Credits

The rules come from the work of Adam Tornhill, *Your Code as a Crime Scene* and *Software Design X-Rays*: hotspots, bumpy roads, and knowledge that leaves with people. The code is read with [rewrite-clj](https://github.com/clj-commons/rewrite-clj).

## License

MIT, see [LICENSE](LICENSE).
