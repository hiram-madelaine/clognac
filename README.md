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

## Without the JVM

Clognac also runs on [babashka](https://babashka.org), as it is and with the same options: put `bb -cp src` in place of `clojure -M`.

```shell
bb -cp src -m clognac.project path/to/a/git/repository
```

It starts in a tenth of a second instead of more than one, which is most of the time that `--check` takes. On the whole of a large project, the JVM catches up: from about a thousand files, the difference is small.

To call it from any project, as `clognac --check`, put this script in your `PATH`:

```shell
#!/bin/sh
exec bb -cp /path/to/clognac/src -m clognac.project "$@"
```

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

Claude Code only blocks on 2, and only reads the errors. So as a `Stop` hook, in a project with [the `:clognac` alias](#with-clj-kondo):

```bash
#!/bin/bash
# once per turn: an ignore that someone agreed to is reported until it is merged
grep -q '"stop_hook_active": *true' && exit 0
cd "$CLAUDE_PROJECT_DIR" || exit 0
out=$(clojure -M:clognac -m clognac.project --check 2>&1)
# nothing to compare to is not for the agent to repair
[ $? -eq 1 ] || exit 0
echo "$out" >&2
exit 2
```

## Before changing a file

With `--file`, it prints what the project knows of one file, healthy or not: for a coding agent, or an editor without the plugin.

```shell
clojure -M -m clognac.project --file src/a/foo.clj path/to/a/git/repository
```

```text
src/a/foo.clj: 1 unhealthy function, 42 commits in 12 months, 1 author knows half of it, not tested
src/a/foo.clj:47: parse-order: too deep (6)
changes with src/b/mail.clj (6 commits)
```

The path is absolute, or starts from the repository, as those it prints. The last lines are the files that [change with it](#what-changes-together). It exits with 2 when Git does not know the file, or when it is a test.

## What changes together

With `--coupling`, it prints the pairs of files that change together although neither requires the other, the strongest first:

```shell
clojure -M -m clognac.project --coupling path/to/a/git/repository
```

```text
6 commits in common: src/a/invoice.clj (60% of its own), src/b/mail.clj (35%)
5 commits in common: src/a/order.clj (50% of its own), src/a/words.clj (6%)
pairs of files that change together without a require: 2
```

Something links them that the `ns` forms do not say: a copy, a format that both know, a feature with a part in each. It is a lead, not a fault: read what these commits have in common. When it is the same line each time, give it a single place.

Above, `words.clj` changes with everything, as translations do, and only 6% of the time with `order.clj`: such pairs come last, and seldom teach anything.

Two files are a pair from 5 commits in common over the last 12 months, when these are at least 30% of the commits of one of them. The tests do not count, nor the commits of more than 20 Clojure files, such as a renaming.

## In IntelliJ

The status bar shows how many functions of the file are unhealthy; its tooltip says which ones and why. A click lists them, and choosing one goes to its line; under them come the files that [change with this one](#what-changes-together), and choosing one opens it. On a branch, it also tells what you changed since you left the main one: `3 unhealthy (+1 -2)` means one more unhealthy function and two fixed, and the list marks those that are new or worse: with one more reason, or a measure that grew, the number of lines aside. It follows the file being read, and its changes one second after the last keystroke.

A small glass in the gutter marks each line to blame, such as the test that is tangled; its tooltip says why. It goes with the status bar: without the Clognac widget, there is none.

The last lines of the tooltip are about the file in the project: `42 commits in 12 months, 1 author knows half of it, not tested`, then, if any, the files that change with it although neither requires the other: `changes with mail.clj (6 commits), order.clj (5)`. They date from the opening of the project.

The *Clognac* tool window, on the left or from *Tools | Clognac: Hotspots*, lists the files of the project with unhealthy functions, those that have the most first, then those that change the most. In a monorepo, they are under their modules, those with the most unhealthy functions first. Under each file: its commits, authors and tests, how many more or fewer unhealthy functions it has than a year ago, then the files that [change with it](#what-changes-together), and these functions, with the reasons. Below the list, a line compares the project to what it was a year ago. Double-click a function or one of these files, or press Enter, to go to it; the other way round, the file being read is expanded and selected in the list, when it is there; type in the list to jump to a file or a function; the buttons at the top expand or collapse everything. The search field, above the list, only keeps the files whose path or namespace contains what you type, and in the others the functions whose name does. The five filters under it add up, with the search too: *Module*, in a monorepo, only keeps the files of one module; *Violation*, the functions that are too deep, bumpy, too long or tangled; *Tests*, the files that are tested or not; *Authors*, those that so many active authors know half of; *Trend*, those that are getting worse or better: they have more or fewer unhealthy functions than a year ago, when they already existed. They only offer what the project has, and a cross clears each one. The project is analyzed when the tool window first opens, then with its *Refresh* button, on what is saved.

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

Two questions, one after the other. Is this code hard to read? The file alone answers. Does it matter? Only the project knows: a complicated function that nobody touches costs little, the same one in a file that changes every week, without tests, costs each time.

### A function: healthy or not

There is no score. A function is unhealthy when it breaks at least one of four rules, and the number that follows a reason, 4 in `too deep (4)`, is its measure: what to bring back under the threshold.

What counts is the conditionals: all that branches or loops, such as `if`, `when`, `cond`, `case`, `for`, `doseq`, `loop` or `catch`.

**Too deep** (`:deep`): more than 3 levels of conditionals, one inside the other. To understand the last one, you have to keep all the others in mind. The measure is the number of levels.

```clojure
(defn ship [order]
  (when (:paid? order)               ; 1
    (doseq [line (:lines order)]     ; 2
      (if (:in-stock? line)          ; 3
        (when-not (:shipped? line)   ; 4: too deep (4)
          (send! line))
        (back-order! line)))))
```

Give a name to what is inside: here, a function that ships one line.

**Bumpy** (`:bumpy`): more than one block with at least 3 levels of conditionals, one after the other. Each one is bearable, but they are often as many functions that were never separated. The measure is the number of blocks.

```clojure
(defn import! [orders customers]
  (doseq [order orders]              ; first bump: bumpy (2)
    (when (valid? order)
      (if (known? order) (update! order) (insert! order))))
  (doseq [customer customers]        ; second bump: bumpy (2)
    (when (active? customer)
      (if (known? customer) (update! customer) (insert! customer)))))
```

Make a function of each bump.

**Too long** (`:long`): more than 70 lines, with such a block or more than 9 conditionals. Length alone is not a fault: a long function without much logic passes. The measure is the number of lines.

A table is read one entry at a time: when a map or a call of at least 15 entries takes half of the function, each entry is judged alone, and so is the function without the table.

**Tangled condition** (`:tangled`): a branch whose test has more than 2 logical operators, with an `and` or an `or` inside another. The measure is the number of operators in the worst test: `(and a b c)` has 2, as in `a && b && c`, and a conditional in the test counts as one.

```clojure
(if (or admin? (and owner? (not locked?) (< age 30)))  ; tangled condition (3)
  (edit doc)
  (view doc))
```

Give the condition a name, such as `may-edit?`. A flat `(and a b c d e)` passes, whatever its length. What is inside an anonymous function, such as the predicate of a `some`, does not count.

A `def` is data: it is never bumpy nor too long, but it can be too deep or tangled.

The lines to blame are those of the conditionals one level too deep, of each of the bumps, of the tests that are tangled, and the first line of a function that is too long. Each one has its own measure: a test with 3 operators says 3, even when another one has 5.

The thresholds are absolute: the health of a namespace does not depend on that of the others. Those above are the default ones, and the only ones outside of the plugin.

To leave a function out, write `#_:clognac/ignore` before it, as you would with clj-kondo.

### A file: where to start

These are the columns of the command line, and what the plugin says of a file. No threshold here: they help to choose among the files with unhealthy functions.

| Metric | What it measures | How to read it |
|---|---|---|
| `:unhealthy` | its unhealthy functions | the files that have the most come first |
| `:commits` | the commits over the last 12 months | the more a file changes, the more often its faults are paid for, and the sooner a repair pays off. It decides between files with as many unhealthy functions |
| `:trend` | how many more unhealthy functions than 12 months before, all of them for a new file | `2`: it got worse; `-1`: it got better; `0`: as many as before, not always the same ones |
| `:bus-factor` | how many active authors, those with a commit in the last 12 months, it takes to gather half of the lines ever added to the file | `1`: a single person knows at least half of it, so have someone else review or change it; `0`: most of what was known left with former authors, so read before you change |
| `:tested?` | whether a test namespace requires it, or bears its name followed by `-test` | `false`: write a test before you repair. `true` does not say that the test covers it |
| `:lines` | the lines that are not blank | the size, to put the rest into perspective |

The 12 months are counted back from the last commit, not from today: same commit, same figures.

A file with many unhealthy functions, many commits and a positive trend is the first to repair. With as many unhealthy functions but no commit in a year, it can wait.

### The project: decline or growth

```text
31 unhealthy functions, 20 a year ago (+55%); 9100 lines, 7000 a year ago (+30%)
```

Compare the two percentages. Here the unhealthy functions grow faster than the code: the project declines. With the same one on both sides, it only grows.

### From Clojure

`clognac.source/analyze` takes the text of a file, `clognac.project/analyze` the root of a repository. They also give what the table of the command line does not show:

| Metric | Meaning |
|---|---|
| `:ignored` | the functions that would be unhealthy, without a `#_:clognac/ignore` |
| `:longest` | the longest function |
| `:nesting` | the deepest nesting of `(`, `[` and `{` |
| `:coupled` | the files that change with it although neither requires the other, and in how many commits |
| `:module` | the closest directory with a `deps.edn`, a `shadow-cljs.edn` or a Leiningen `project.clj`, blank for the root |

## Known limits

* Only the conditionals of `clojure.core` count, by their name: a macro that branches is not seen.
* `:tangled` looks at the tests of `if`, `when`, `while`, `cond`, `cond->` and their variants, not at the `:when` of a `for` or a `doseq`.
* Some tables are not recognized, and their function is `:long` although it is easy to read: nested vectors, such as routes, and a map in a vector after a name, `[row {...}]`, which looks like a component and its props. Ignore them.
* The clj-kondo hook only sees what `def`, `defn`, `defn-`, `defmacro`, `defmethod`, `deftest`, `defrecord`, `deftype`, `extend-type` and `extend-protocol` define. For a macro of yours, add it to the `:hooks` of your configuration, with `clognac.kondo/check`.
* `:tested?` says that a test loads the namespace, not that it covers it.
* The tests are the files under a `test` directory.
* A renamed file starts a new history. `:trend` follows it, as long as Git recognizes it.
* `--coupling` only sees what is committed together: not a change made in several commits, nor one lost in a large commit. It does not know the usual pairs, such as the events and the subscriptions of re-frame, nor two files that a third one requires.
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
