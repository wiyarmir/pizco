#!/usr/bin/env bash
# Stages B, C and D of the blind adjudication of eval-2 (R-439), on the work directory run.sh completed.
# Stage B: one role conf-<batch> per batch forms its own judgement from the blind inputs only.
# Stage C: mechanical comparison with Stage A. Stage D: one role res-<case> per disagreement, once.
# Usage: confirmation/run.sh <repo> <reportdir-rel> <workdir>
set -euo pipefail
repo="$1"; rel="$2"; work="$3"
here="$(cd "$(dirname "$0")" && pwd)"
test -f "$work/stage-a.done" || { echo "refusing: Stage A is not complete in $work" >&2; exit 2; }
test ! -e "$work/conf" || { echo "refusing: Stage B already started in $work" >&2; exit 2; }
# adjudication/ may already hold the Step 2 blinding re-scan's README.md; no decision file may exist yet.
[ -z "$(ls "$repo/$rel/adjudication" 2>/dev/null | grep -E '^case-[0-9]{4}\.json$')" ] \
  || { echo "refusing: $repo/$rel/adjudication already holds decision files" >&2; exit 2; }
source "$(dirname "$here")/lib.sh"
check_launcher
"$METHOD/build-blind.sh" "$repo" "$rel" --check
cmp -s "$METHOD/pins.txt" "$work/pins.txt" || die "pins.txt changed since Stage A"
mkdir -p "$work/conf" "$work/res"
while read -r batch cases <&3; do
  test -f "$work/adj/$batch.json" || die "Stage A of $batch is not accepted"
  launch conf "$batch" "conf-$batch" judgements.json "$METHOD/confirmation/prompt-head.md" "$cases" "" --same-as "$work/adj/$batch.json" \
    || die "Stage B $batch: no ACCEPTED, CLEAN and valid output in $MAX_ATTEMPTS attempts"
done 3< "$work/batches.txt"
python3 -I "$METHOD/compare.py" compare "$work" | tee -a "$work/run.log"
mkdir -p "$STAGE"
while read -r case <&3; do
  python3 -I "$METHOD/compare.py" stage "$work" "$case" "$STAGE/res-$case"
  chmod -R a-w "$STAGE/res-$case"
  launch res "$case" "res-$case" resolution.json "$METHOD/resolution/prompt-head.md" "$case" "$STAGE/res-$case" \
    || die "Stage D $case: no ACCEPTED, CLEAN and valid output in $MAX_ATTEMPTS attempts"
done 3< "$work/disagreements.txt"
python3 -I "$METHOD/compare.py" assemble "$work" "$PIN_LABEL" "$BLIND" | tee -a "$work/run.log"
python3 -I "$METHOD/consistency/identical-packets.py" "$work/final" | tee "$work/consistency-final.txt" \
  || die "final decisions: identical packets carry different decisions"
mkdir -p "$repo/$rel/adjudication"
cp "$work/final/adjudication/"case-*.json "$repo/$rel/adjudication/"
log "decisions written to $rel/adjudication/"
