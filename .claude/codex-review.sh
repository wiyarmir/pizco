#!/usr/bin/env bash
# Non-interactive codex review. Usage: .claude/codex-review.sh <outfile> < prompt
set -euo pipefail
out="$1"
source "$HOME/.nvm/nvm.sh"
nvm use stable >/dev/null
codex exec -s read-only -C /Volumes/sourcecode/pizca --color never -o "$out" - >/dev/null 2>"$out.log" || true
cat "$out"
