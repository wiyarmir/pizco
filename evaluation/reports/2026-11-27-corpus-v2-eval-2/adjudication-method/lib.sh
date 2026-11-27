# Shared by run.sh and confirmation/run.sh (R-439). Sourced with $repo, $rel and $work set.
R=/private/tmp/dinner-corpus-blind
BLIND=$R/adjudicate/blind      # read-only input of every role
OUT=$R/adjudicate/out          # out/<role>/: the one read-write directory of each role
STAGE=$R/adjudicate/stage      # stage/<role>/: a Stage D role's staged judgements, read-only
METHOD="$repo/$rel/adjudication-method"
ENVREC="$repo/docs/evidence/2026-11-27-corpus-v2-blind-env"
MAX_ATTEMPTS=3
pin() { sed -n "s/^$1=//p" "$METHOD/pins.txt"; }
PIN_CLI="$(pin cli_version)"; PIN_MODEL="$(pin model)"; PIN_EFFORT="$(pin effort)"; PIN_LABEL="$(pin label)"
PIN_PATH="$(pin cli_path | sed "s#^~#$HOME#")"
die() { echo "$*" >&2; exit 1; }
log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" | tee -a "$work/run.log"; }

# The launcher that runs is the committed, reviewed one, and it runs the pinned CLI, model and effort.
check_launcher() {
  local f
  for f in profile.sh audit.py audit-regress.sh tools.canonical.json; do
    cmp -s "$R/ctl2/$f" "$ENVREC/ctl2/$f" || die "ctl2/$f differs from its committed copy"
  done
  sed 's#^tok=.*#tok="<OAuth access token read from the login keychain at launch; never written to disk>"#' "$R/ctl2/run-role.sh" \
    | cmp -s - "$ENVREC/ctl2/run-role.sh" || die "ctl2/run-role.sh differs from its committed copy"
  cmp -s "$R/ctl/proxy.py" "$ENVREC/proxy.py" || die "ctl/proxy.py differs from its committed copy"
  grep -qxF "R=$R; CL=$PIN_PATH" "$R/ctl2/run-role.sh" || die "run-role.sh does not run $PIN_PATH"
  grep -qF -- "\"\$CL\" -p --model $(pin model_flag) --effort \"\${EFFORT:-medium}\"" "$R/ctl2/run-role.sh" \
    || die "run-role.sh does not pass --model $(pin model_flag) --effort"
  [ "$("$PIN_PATH" --version)" = "$PIN_CLI (Claude Code)" ] || die "the CLI is not $PIN_CLI"
}

# Nothing but outputs accepted in this work directory may be in out/ when a role starts. A rejected
# output is moved out before anything else runs, so no role ever runs while one exists.
guard_out() {
  local d
  for d in $(ls "$OUT"); do
    grep -qxF "$d" "$work/accepted.txt" 2>/dev/null || die "out/$d is not an accepted output of this run; stopping"
  done
}

# render <template> <prompt file> <output file> <case ids> <staged file or "">
render() {
  python3 -I - "$1" "$2" "$3" "$4" "$5" "$BLIND" "$METHOD/schema.json" <<'PY'
import sys
tpl, dest, outfile, cases, staged, blind, schema = sys.argv[1:8]
source = open(tpl, encoding="utf-8").read()
fill = {"@BLIND@": blind, "@OUTFILE@": outfile, "@STAGED@": staged,
        "@SCHEMA@": open(schema, encoding="utf-8").read().strip(),
        "@CASES@": "\n".join(f"- {c}" for c in cases.split())}
if ("@STAGED@" in source) != bool(staged):
    sys.exit(f"{tpl}: the staged-file placeholder does not match the role")
text = source
for key, value in fill.items():
    text = text.replace(key, value)
open(dest, "w", encoding="utf-8").write(text)
PY
}

# accept <role> <launcher status> <output file> <validate args...>: exit 0, or print why not and exit 1.
accept() {
  local role="$1" st="$2" file="$3"; shift 3
  local ev="$R/evidence/$role" init v
  [ "$st" -eq 0 ] || { echo "launcher exit $st"; return 1; }
  [ "$(sed -n 1p "$ev/verdict.txt")" = "run=0 audit=0" ] && [ "$(sed -n 2p "$ev/verdict.txt")" = ACCEPTED ] \
    || { echo "verdict $(tr '\n' ' ' < "$ev/verdict.txt")"; return 1; }
  [ "$(cat "$ev/audit.txt")" = CLEAN ] || { echo "audit not CLEAN"; return 1; }
  [ "$(cat "$ev/effort.txt")" = "$PIN_EFFORT" ] || { echo "effort $(cat "$ev/effort.txt")"; return 1; }
  init="$(jq -c 'select(.type=="system" and .subtype=="init") | [.model, .claude_code_version]' "$ev/stream.jsonl" | head -1)"
  [ "$init" = "[\"$PIN_MODEL\",\"$PIN_CLI\"]" ] || { echo "init event reports $init"; return 1; }
  v="$(python3 -I "$METHOD/validate.py" "$METHOD/schema.json" "$file" "$@")" || { echo "invalid: $v" | tr '\n' ' '; return 1; }
}

# launch <stage dir> <key> <role base> <output name> <template> <case ids> <staged dir or ""> [<validate args...>]
# Runs the role fresh, under a new name for every attempt, until one output is ACCEPTED, CLEAN and valid,
# and copies that output to <work>/<stage dir>/<key>.json. A rejected or invalid output is moved to
# <work>/discarded/<role>/ and recorded in <work>/discards.txt. Sets ROLE to the accepted role's name.
launch() {
  local stagedir="$1" key="$2" base="$3" outname="$4" tpl="$5" cases="$6" staged="$7"; shift 7
  local attempt n=1 name st ok why ro staged_file=""
  [ -n "$staged" ] && staged_file="$staged/judgements.json"
  for attempt in $(seq 1 "$MAX_ATTEMPTS"); do
    name="$base"; [ "$n" -gt 1 ] && name="$base-r$n"
    while [ -e "$R/roles/$name" ] || [ -e "$R/rt/$name" ] || [ -e "$R/evidence/$name" ] || [ -e "$OUT/$name" ] || [ -e "$work/discarded/$name" ]; do
      n=$((n + 1)); name="$base-r$n"
    done
    n=$((n + 1))
    guard_out
    mkdir "$OUT/$name"
    render "$tpl" "$work/prompts/$name.prompt" "$OUT/$name/$outname" "$cases" "$staged_file"
    ro="$BLIND"; [ -n "$staged" ] && ro="$BLIND:$staged"
    log "launch $name (attempt $attempt): RO=$ro RW=$OUT/$name"
    set +e
    RO="$ro" RW="$OUT/$name" EFFORT="$PIN_EFFORT" "$R/ctl2/run-role.sh" "$name" "$work/prompts/$name.prompt" > "$work/logs/$name.log" 2>&1
    st=$?
    # shellcheck disable=SC2086
    why="$(accept "$name" "$st" "$OUT/$name/$outname" $cases "$@")"
    ok=$?
    set -e
    if [ "$ok" -eq 0 ]; then
      echo "$name" >> "$work/accepted.txt"
      cp "$OUT/$name/$outname" "$work/$stagedir/$key.json"
      ROLE="$name"; log "ACCEPTED $name -> $stagedir/$key.json"; return 0
    fi
    mv "$OUT/$name" "$work/discarded/$name"
    printf '%s %s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$name" "$why" >> "$work/discards.txt"
    log "DISCARDED $name: $why"
  done
  return 1
}
