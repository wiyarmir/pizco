#!/usr/bin/env bash
# Dry checks of the adjudication drivers, with no model call (R-439). Usage: dry-check/run.sh <repo> <reportdir-rel> <scratch dir>
# Exit 0 only when every check behaves as expected.
set -uo pipefail
repo="$1"; rel="$2"; scratch="$3"
M="$repo/$rel/adjudication-method"; F="$M/dry-check/fixtures"; S="$M/schema.json"
test ! -e "$scratch" || { echo "refusing: $scratch exists" >&2; exit 2; }
mkdir -p "$scratch"; fail=0
expect() { # expect <wanted exit> <label> <command...>
  local want="$1" label="$2"; shift 2
  local out st; out="$("$@" 2>&1)"; st=$?
  if [ "$st" -eq "$want" ]; then echo "ok   $label (exit $st)"; else echo "FAIL $label (exit $st, wanted $want)"; fail=1; fi
  printf '%s\n' "$out" | sed "s#$scratch#<scratch>#g; s#$repo#<repo>#g; s/^/     /"
}
ids="case-0001 case-0002 case-0003 case-0004 case-0005 case-0006"
echo "== 1. the driver refuses an existing work directory"
mkdir "$scratch/existing"
expect 2 "run.sh with an existing work directory" bash "$M/run.sh" "$repo" "$rel" "$scratch/existing" 6
expect 0 "the existing work directory is untouched" test -z "$(ls -A "$scratch/existing")"
echo "== 2. batches.txt is written once from the verified blind packets (DRY=1: no role is launched)"
expect 0 "DRY=1 run.sh with a fresh work directory" env DRY=1 bash "$M/run.sh" "$repo" "$rel" "$scratch/work" 6
echo "     batches.txt:"; sed 's/^/       /' "$scratch/work/batches.txt"
expect 0 "no role was launched (no accepted output, no discard, no Stage A file)" test ! -s "$scratch/work/accepted.txt" -a ! -s "$scratch/work/discards.txt" -a -z "$(ls -A "$scratch/work/adj")"
expect 0 "the rendered Stage A prompt names the blind directory, the cases and the output file, and no placeholder is left" \
  bash -c "grep -qF '/private/tmp/dinner-corpus-blind/adjudicate/blind' '$scratch/work/prompts/adj-b1.prompt' && grep -qx -- '- case-0006' '$scratch/work/prompts/adj-b1.prompt' && grep -qF 'adjudicate/out/adj-b1/decisions.json' '$scratch/work/prompts/adj-b1.prompt' && ! grep -q '@[A-Z]*@' '$scratch/work/prompts/adj-b1.prompt'"
expect 2 "the same work directory again" bash "$M/run.sh" "$repo" "$rel" "$scratch/work" 6
echo "== 3. validation"
v() { python3 -I "$M/validate.py" "$S" "$@"; }
expect 0 "a valid batch" v "$F/good.json" $ids
expect 1 "missing id" v "$F/missing-id.json" $ids
expect 1 "extra id" v "$F/extra-id.json" $ids
expect 1 "duplicate id" v "$F/duplicate-id.json" $ids
expect 1 "bad decision value" v "$F/bad-value.json" $ids
expect 1 "empty reason" v "$F/empty-reason.json" $ids
expect 1 "extra key" v "$F/extra-key.json" $ids
expect 1 "missing key" v "$F/missing-key.json" $ids
expect 1 "no decisions" v "$F/empty-decisions.json" $ids
expect 1 "not JSON" v "$F/not-json.json" $ids
expect 1 "no output file" v "$F/absent.json" $ids
expect 1 "Stage B coverage differs from Stage A's" v "$F/good.json" $ids --same-as "$F/a-five-cases.json"
expect 0 "Stage B coverage equal to Stage A's" v "$F/conf-disagrees-on-0003.json" $ids --same-as "$F/good.json"
expect 0 "Stage D answering exactly its case" v "$F/res-one-case.json" case-0003
expect 1 "Stage D answering two cases" v "$F/res-two-cases.json" case-0003
expect 1 "Stage D answering another case" v "$F/res-one-case.json" case-0004
echo "== 4. Stages C and D bookkeeping on fixture judgements (no role)"
w="$scratch/cmp"; mkdir -p "$w/adj" "$w/conf" "$w/res"
echo "b1 $ids" > "$w/batches.txt"
cp "$F/good.json" "$w/adj/b1.json"; cp "$F/conf-disagrees-on-0003.json" "$w/conf/b1.json"; cp "$F/res-one-case.json" "$w/res/case-0003.json"
blind=/private/tmp/dinner-corpus-blind/adjudicate/blind
expect 0 "compare" python3 -I "$M/compare.py" compare "$w"
expect 0 "the one disagreement is case-0003" test "$(cat "$w/disagreements.txt")" = case-0003
expect 0 "stage case-0003" python3 -I "$M/compare.py" stage "$w" case-0003 "$w/stage/res-case-0003"
echo "     staged judgements.json:"; sed 's/^/       /' "$w/stage/res-case-0003/judgements.json"
expect 0 "assemble" python3 -I "$M/compare.py" assemble "$w" "$(sed -n 's/^label=//p' "$M/pins.txt")" "$blind"
echo "     final/adjudication/case-0003.json and case-0004.json:"; sed 's/^/       /' "$w/final/adjudication/case-0003.json" "$w/final/adjudication/case-0004.json"
expect 0 "consistency check on the assembled fixture decisions" python3 -I "$M/consistency/identical-packets.py" "$w/final"
echo "== 5. the role acceptance gate, on canary 9's real ACCEPTED evidence (no role is launched)"
gate() { bash -c 'repo="$1"; rel="$2"; work="$3"; shift 3; source "$repo/$rel/adjudication-method/lib.sh"; accept "$@"' _ "$repo" "$rel" "$scratch/work" "$@"; }
expect 0 "ACCEPTED, CLEAN, pinned init event and effort, valid output" gate canary-9 0 "$F/good.json" $ids
expect 1 "the same with a non-zero launcher status" gate canary-9 5 "$F/good.json" $ids
expect 1 "the same with an invalid output" gate canary-9 0 "$F/missing-id.json" $ids
echo "== 6. ctl2 audit regression"
expect 0 "audit-regress.sh" bash /private/tmp/dinner-corpus-blind/ctl2/audit-regress.sh
exit $fail
