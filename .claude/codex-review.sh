#!/usr/bin/env bash
# Non-interactive codex review. Usage: .claude/codex-review.sh <outfile> < prompt
set -euo pipefail
out="$1"
repo="$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)"
rm -f "$out"
source "$HOME/.nvm/nvm.sh"
nvm use stable >/dev/null
status=0
codex exec -s read-only -C "$repo" --color never -o "$out" - >/dev/null 2>"$out.log" || status=$?
[ -f "$out" ] && cat "$out"
exit "$status"
