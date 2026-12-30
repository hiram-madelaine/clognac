#!/bin/bash
# Tells Claude Code what got worse on the branch, before it stops.

# once per turn: an ignore that someone agreed to is reported until it is merged
grep -q '"stop_hook_active": *true' && exit 0
cd "$CLAUDE_PROJECT_DIR" || exit 0
# babashka starts ten times faster; without it, the JVM rather than no check at all
run="clojure -M"
command -v bb >/dev/null && run="bb -cp src"
out=$($run -m clognac.project --check 2>&1)
# nothing to compare to is not for the agent to repair
[ $? -eq 1 ] || exit 0
echo "$out" >&2
exit 2
