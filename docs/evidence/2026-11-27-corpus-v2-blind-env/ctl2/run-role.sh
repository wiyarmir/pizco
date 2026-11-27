#!/bin/bash
# run-role.sh <role> <prompt-file>: one-shot blind role. Exit 0 only if the run succeeded AND its captured context audits CLEAN.
set -euo pipefail
R=/private/tmp/dinner-corpus-blind; CL=/Users/wiyarmir/.local/share/claude/versions/2.1.332
role="$1"; pf="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"; [ -f "$pf" ] || { echo "no prompt $pf" >&2; exit 2; }
for d in "$R/roles/$role" "$R/rt/$role" "$R/evidence/$role"; do [ -e "$d" ] && { echo "refusing: $d exists" >&2; exit 2; }; done
mkdir -p "$R/roles/$role" "$R/rt/$role/config" "$R/rt/$role/tmp" "$R/evidence/$role/api"
cp "$pf" "$R/evidence/$role/prompt.txt"; prompt="$(cat "$R/evidence/$role/prompt.txt")"
echo '{}' > "$R/rt/$role/config/settings.json"

port="$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1]);s.close()')"
"$R/ctl2/profile.sh" "$role" "$port" "${RO:-}" "${RW:-}" > "$R/evidence/$role/sandbox.sb"; printf "%s\n" "${RO:-}" > "$R/evidence/$role/ro.txt"; printf "%s\n" "${RW:-}" > "$R/evidence/$role/rw.txt" ; printf "%s\n" "${EFFORT:-medium}" > "$R/evidence/$role/effort.txt"
python3 "$R/ctl/proxy.py" "$port" "$R/evidence/$role/api" "$R/evidence/$role/proxy.ready" & ppid=$!
trap 'kill $ppid 2>/dev/null || true' EXIT
for i in $(seq 1 50); do [ -f "$R/evidence/$role/proxy.ready" ] && break; sleep 0.1; done
[ "$(cat "$R/evidence/$role/proxy.ready" 2>/dev/null)" = "$ppid $port" ] || { echo "proxy not ready/owned" >&2; exit 4; }
tok="<OAuth access token read from the login keychain at launch; never written to disk>"
cd "$R/roles/$role"
set +e
env -i HOME=/Users/wiyarmir USER=wiyarmir LOGNAME=wiyarmir PATH=/opt/homebrew/bin:/usr/bin:/bin:/usr/sbin:/sbin TERM=dumb LANG=en_US.UTF-8 \
  TMPDIR="$R/rt/$role/tmp/" TMPPREFIX="$R/rt/$role/tmp/zsh" CLAUDE_CODE_TMPDIR="$R/rt/$role/tmp" CLAUDE_TMPDIR="$R/rt/$role/tmp" CLAUDE_CONFIG_DIR="$R/rt/$role/config" \
  ANTHROPIC_BASE_URL="http://127.0.0.1:$port" CLAUDE_CODE_OAUTH_TOKEN="$tok" DISABLE_TELEMETRY=1 DISABLE_ERROR_REPORTING=1 CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1 \
  /usr/bin/sandbox-exec -f "$R/evidence/$role/sandbox.sb" "$CL" -p --model opus --effort "${EFFORT:-medium}" --strict-mcp-config --setting-sources user --dangerously-skip-permissions --no-session-persistence --output-format stream-json --verbose "$prompt" \
  < /dev/null > "$R/evidence/$role/stream.jsonl" 2> "$R/evidence/$role/stderr"
st=$?
echo "exit $st" >> "$R/evidence/$role/stderr"
jq -e 'select(.type=="result") | (.is_error==false and .subtype=="success")' "$R/evidence/$role/stream.jsonl" >/dev/null || { [ $st -eq 0 ] && st=3; }
python3 "$R/ctl2/audit.py" "$R/evidence/$role" > "$R/evidence/$role/audit.txt" 2>&1; ast=$?
set -e
echo "run=$st audit=$ast" > "$R/evidence/$role/verdict.txt"
[ $st -eq 0 ] && [ $ast -eq 0 ] && { echo ACCEPTED >> "$R/evidence/$role/verdict.txt"; exit 0; }
echo REJECTED >> "$R/evidence/$role/verdict.txt"; [ $st -ne 0 ] && exit $st; exit 5
