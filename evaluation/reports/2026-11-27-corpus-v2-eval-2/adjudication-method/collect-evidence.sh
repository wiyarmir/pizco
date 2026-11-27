#!/bin/bash
# collect-evidence.sh <repo> <rel> <work>: the sanitised role evidence and work-directory records (R-439): no stream transcript, captured request, stderr or token; $HOME becomes ~.
set -euo pipefail
repo="$1"; rel="$2"; work="$3"; R=/private/tmp/dinner-corpus-blind
M="$repo/$rel/adjudication-method"; test ! -e "$M/roles"; test ! -e "$M/run"
mkdir -p "$M/roles" "$M/run"
san() { sed "s#$HOME#~#g" "$1" > "$2"; }
roles=$(cat "$work/accepted.txt"; awk '{print $2}' "$work/discards.txt")
for r in $roles; do
  d="$M/roles/$r"; mkdir -p "$d"; ev="$R/evidence/$r"
  for f in prompt.txt sandbox.sb verdict.txt audit.txt ro.txt rw.txt effort.txt; do [ -f "$ev/$f" ] && san "$ev/$f" "$d/$f"; done
  jq -c 'select(.type=="system" and .subtype=="init") | {model, claude_code_version, cwd, mcp_servers, permissionMode}' "$ev/stream.jsonl" | head -1 | sed "s#$HOME#~#g" > "$d/init.json"
  jq -c 'select(.type=="result") | {subtype, is_error, num_turns}' "$ev/stream.jsonl" > "$d/result.json"
  ls "$ev/api" | wc -l | tr -d ' ' > "$d/captured-requests.txt"
  for o in "$R/adjudicate/out/$r" "$work/discarded/$r"; do [ -d "$o" ] && for f in "$o"/*; do [ -f "$f" ] && san "$f" "$d/output-$(basename "$f")"; done; done
done
for f in pins.txt cli-version.txt cases.txt batches.txt accepted.txt discards.txt comparison.json disagreements.txt consistency-a.txt consistency-final.txt run.log; do
  [ -f "$work/$f" ] && san "$work/$f" "$M/run/$f"
done
for d in adj conf res; do [ -d "$work/$d" ] && { mkdir -p "$M/run/$d"; for f in "$work/$d"/*.json; do [ -f "$f" ] && san "$f" "$M/run/$d/$(basename "$f")"; done; }; done
if grep -rIl -E "$HOME|sk-ant|accessToken|refreshToken" "$M/roles" "$M/run"; then echo "sanitisation check failed" >&2; exit 1; fi
echo collected
