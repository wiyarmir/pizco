#!/usr/bin/env bash
#
# A corpus campaign: both models over a frozen corpus, every cell, three repeats, through the
# pinned llama.cpp engine, then the campaign report.
#
# Run it from the repository root, at the recorded freeze, with a clean tree and no CI job active.
# The freeze check itself is `campaign`'s own: it reads PIZCO_CORPUS/FREEZE.json, whose recorded
# evaluation version must be PIZCO_EVALUATION_VERSION. Neither has a default, so one corpus cannot
# run under another's name.
#
# Resumable by re-running the same command with the same PIZCO_OUT, whatever the date. A fresh
# start (no campaign.json under PIZCO_OUT) passes --deadline as now plus 48 hours, which campaign
# stores; a resume passes none and the stored deadline applies. PIZCO_OUT therefore has no default:
# one derived from the date would start a second campaign with a fresh deadline after midnight
# instead of resuming the first.
#
# Both model files are hashed before anything runs: a campaign whose weights are not the ones the
# record names is not the campaign that was planned.
#
# Environment:
#   PIZCO_CORPUS              the corpus directory, relative to the repository root (required)
#   PIZCO_EVALUATION_VERSION  the evaluation version its FREEZE.json records (required)
#   PIZCO_OUT                 the campaign directory (required)
#   PIZCO_CANDIDATE           candidate GGUF (default ~/models/Qwen3-1.7B-Q4_K_M.gguf)
#   PIZCO_REFERENCE           reference GGUF (required)
#   PIZCO_CANDIDATE_SHA256    expected SHA-256 of the candidate (required)
#   PIZCO_REFERENCE_SHA256    expected SHA-256 of the reference (required)
#   PIZCO_DRY_RUN             print the commands instead of running them
#   PIZCO_LAUNCHER            the evaluation launcher (default: the one `installDist` builds,
#                             evaluation/build/install/evaluation/bin/evaluation); set, no build
#                             runs
#
# Exit status: 0 when the campaign completed, 3 when it stopped at its deadline (both followed by
# `campaign report`), 2 when anything was refused (no report). A failed report exits 2 as well.
set -euo pipefail

refuse() {
  echo "$*" >&2
  exit 2
}

require() {
  local name="$1" why="$2"
  if [ -z "${!name:-}" ]; then
    refuse "$name is required: $why"
  fi
}

require PIZCO_CORPUS "the corpus directory the campaign runs"
require PIZCO_EVALUATION_VERSION "the evaluation version the corpus freeze records"
require PIZCO_OUT "the campaign directory, fixed on the first start and reused by every resume"
require PIZCO_REFERENCE "the reference model's GGUF"
require PIZCO_CANDIDATE_SHA256 "the candidate model's expected SHA-256"
require PIZCO_REFERENCE_SHA256 "the reference model's expected SHA-256"

OUT="$PIZCO_OUT"
CANDIDATE="${PIZCO_CANDIDATE:-$HOME/models/Qwen3-1.7B-Q4_K_M.gguf}"
REFERENCE="$PIZCO_REFERENCE"

verify_sha256() {
  local file="$1" expected="$2" actual
  if [ ! -f "$file" ]; then
    refuse "not a model file: $file"
  fi
  actual="$(shasum -a 256 "$file" | cut -d ' ' -f 1)"
  if [ "$actual" != "$expected" ]; then
    refuse "sha256 mismatch for $file: expected $expected, got $actual"
  fi
}

verify_sha256 "$CANDIDATE" "$PIZCO_CANDIDATE_SHA256"
verify_sha256 "$REFERENCE" "$PIZCO_REFERENCE_SHA256"

deadline=""
if [ ! -f "$OUT/campaign.json" ]; then
  at=$(($(date -u +%s) + 48 * 3600))
  # BSD date (macOS) takes -r <epoch>; GNU date takes -d @<epoch>.
  deadline="$(date -u -r "$at" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null ||
    date -u -d "@$at" +%Y-%m-%dT%H:%M:%SZ)"
fi

LAUNCHER="${PIZCO_LAUNCHER:-evaluation/build/install/evaluation/bin/evaluation}"
campaign=(campaign --corpus "$PIZCO_CORPUS" --evaluation-version "$PIZCO_EVALUATION_VERSION"
  --out "$OUT" --candidate "$CANDIDATE" --reference "$REFERENCE")
if [ -n "$deadline" ]; then
  campaign+=(--deadline "$deadline")
fi
report=(campaign report --out "$OUT")

# One command line, every word shell-quoted, as the dry run prints it.
show() {
  local line
  line="$(printf '%q ' "$@")"
  echo "${line% }"
}

if [ -n "${PIZCO_DRY_RUN:-}" ]; then
  show "$LAUNCHER" "${campaign[@]}"
  show "$LAUNCHER" "${report[@]}"
  exit 0
fi

# The installed launcher, not `./gradlew :evaluation:run`: Gradle reports every non-zero exit as its
# own failure, and this script must tell a campaign stopped at its deadline (3) from a refusal (2).
if [ -z "${PIZCO_LAUNCHER:-}" ]; then
  ./gradlew :evaluation:installDist
fi

mkdir -p "$OUT"
exec > >(tee -a "$OUT/run.log") 2>&1

status=0
"$LAUNCHER" "${campaign[@]}" || status=$?
case "$status" in
  0 | 3) ;;
  *)
    echo "campaign refused (exit $status): no report" >&2
    exit 2
    ;;
esac
if ! "$LAUNCHER" "${report[@]}"; then
  echo "campaign report failed" >&2
  exit 2
fi
exit "$status"
