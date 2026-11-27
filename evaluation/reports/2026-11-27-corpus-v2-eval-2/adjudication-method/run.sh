#!/usr/bin/env bash
# Stage A of the blind adjudication of eval-2 (R-439): one role adj-<batch> per batch, under ctl2/run-role.sh.
# Usage: run.sh <repo> <reportdir-rel> <workdir> <batchsize>    (DRY=1: stop before the first role)
# Then: confirmation/run.sh <repo> <reportdir-rel> <workdir>
set -euo pipefail
repo="$1"; rel="$2"; work="$3"; size="$4"
here="$(cd "$(dirname "$0")" && pwd)"
test ! -e "$work" || { echo "refusing: $work exists; use a fresh workdir" >&2; exit 2; }
source "$here/lib.sh"
[ -z "$(ls -A "$OUT" 2>/dev/null)" ] || { echo "refusing: $OUT is not empty" >&2; exit 2; }
test ! -e "$STAGE" || { echo "refusing: $STAGE exists" >&2; exit 2; }
check_launcher
"$METHOD/build-blind.sh" "$repo" "$rel" --check
mkdir -p "$work/prompts" "$work/logs" "$work/adj" "$work/discarded" "$OUT"
: > "$work/accepted.txt"; : > "$work/discards.txt"
cp "$METHOD/pins.txt" "$work/pins.txt"; "$PIN_PATH" --version > "$work/cli-version.txt"
ls "$BLIND/packets" | sed 's/\.md$//' | sort > "$work/cases.txt"
# The batch list is written once and is the only thing iterated: "<batch> <caseId>...".
awk -v n="$size" '{ b = int((NR - 1) / n) + 1; line[b] = line[b] " " $0 } END { for (i = 1; i <= b; i++) print "b" i line[i] }' \
  "$work/cases.txt" > "$work/batches.txt"
log "pins: $PIN_LABEL; $(wc -l < "$work/cases.txt" | tr -d ' ') cases in $(wc -l < "$work/batches.txt" | tr -d ' ') batches"
if [ "${DRY:-0}" = 1 ]; then
  while read -r batch cases <&3; do
    render "$METHOD/prompt-head.md" "$work/prompts/adj-$batch.prompt" "$OUT/adj-$batch/decisions.json" "$cases" ""
  done 3< "$work/batches.txt"
  log "DRY: prompts rendered; stopping before the first role"; exit 0
fi
while read -r batch cases <&3; do
  launch adj "$batch" "adj-$batch" decisions.json "$METHOD/prompt-head.md" "$cases" "" \
    || die "Stage A $batch: no ACCEPTED, CLEAN and valid output in $MAX_ATTEMPTS attempts"
done 3< "$work/batches.txt"
# The identical-packet consistency check on Stage A's decisions, before confirmation (spec §9).
python3 -I "$METHOD/compare.py" check-a "$work" "$BLIND"
python3 -I "$METHOD/consistency/identical-packets.py" "$work/check-a" | tee "$work/consistency-a.txt" \
  || die "Stage A: identical packets carry different decisions; resolve once as in R-343 before confirmation"
date -u +%Y-%m-%dT%H:%M:%SZ > "$work/stage-a.done"
log "Stage A complete"
