#!/usr/bin/env bash
#
# The desktop corpus of design §6.1: the fourteen development tasks over both generation modes at
# three repeats, and — only under the held-out procedure of evaluation/reports/README.md — the six
# held-out tasks.
#
# Run it from the repository root. The evidence it produces is labelled
# "desktop llama.cpp on macOS, model-quality evidence, not embedded": it says what this model can
# do on a Mac, and nothing about what a phone can do.
#
# One invocation per mode and repeat, because the runner takes one --mode and one engine per run
# set (R-168) and the mode order alternates per repeat (R-169): repeat 1 runs constrained first,
# repeat 2 unconstrained first, and so on. `--seed-base` carries the repeat, so each attempt's seed
# is seedBase + stableHash(taskId) + (repeat - 1) and both modes of a task share it.
#
# Environment:
#   PIZCO_LLAMA_MODEL   path to the GGUF (default ~/models/Qwen3-1.7B-Q4_K_M.gguf)
#   PIZCO_COMMIT        recorded in every attempt; set it to the commit under test
#   PIZCO_FROZEN_COMMIT the held-out partition runs only when this is set and equals HEAD
#   PIZCO_REPEATS       default 3
#   PIZCO_SEED_BASE     default 1
#   PIZCO_DRY_RUN       print the commands instead of running them
set -euo pipefail

MODEL="${PIZCO_LLAMA_MODEL:-$HOME/models/Qwen3-1.7B-Q4_K_M.gguf}"
REPEATS="${PIZCO_REPEATS:-3}"
SEED_BASE="${PIZCO_SEED_BASE:-1}"
VARIANT="${PIZCO_VARIANT:-all}"
DATE="$(date -u +%Y-%m-%d)"
ROOT="${PIZCO_OUT_ROOT:-evaluation/reports}/$DATE-desktop-llama"

gradle_run() {
  if [ -n "${PIZCO_DRY_RUN:-}" ]; then
    echo "$*"
  else
    ./gradlew :evaluation:run --args="$*"
  fi
}

# One run set: one partition, one mode, one repeat.
run_set() {
  local partition="$1" mode="$2" repeat="$3"
  local out="$ROOT/$partition/$mode-r$repeat"
  gradle_run "live --adapter llama --model $MODEL --mode $mode --tasks evaluation/tasks" \
    "--partition $partition --variant $VARIANT --repeats 1" \
    "--seed-base $((SEED_BASE + repeat - 1)) --out $out"
}

# The two modes of one repeat, in the order that repeat runs them.
run_repeat() {
  local partition="$1" repeat="$2"
  if [ $((repeat % 2)) -eq 1 ]; then
    run_set "$partition" constrained "$repeat"
    run_set "$partition" unconstrained "$repeat"
  else
    run_set "$partition" unconstrained "$repeat"
    run_set "$partition" constrained "$repeat"
  fi
}

# One comparison per repeat: the two run sets of a repeat share their seed schedule, so they are
# the pair the manifest gate can compare. A comparison across repeats would be comparing two
# different seed schedules and `compare` refuses it, as it should.
compare_repeat() {
  local partition="$1" repeat="$2"
  gradle_run "compare --dimension mode" \
    "--sets $ROOT/$partition/constrained-r$repeat $ROOT/$partition/unconstrained-r$repeat" \
    "--out $ROOT/$partition/COMPARE-r$repeat.md"
}

run_partition() {
  local partition="$1"
  for repeat in $(seq 1 "$REPEATS"); do
    run_repeat "$partition" "$repeat"
  done
  for repeat in $(seq 1 "$REPEATS"); do
    compare_repeat "$partition" "$repeat"
  done
}

run_partition development

# The held-out partition is evidence only while it is untouched: it runs after the implementation,
# the prompts and the model settings are frozen by a named commit, and only when that commit is
# the one checked out.
if [ -z "${PIZCO_FROZEN_COMMIT:-}" ]; then
  echo "held-out partition skipped: PIZCO_FROZEN_COMMIT is not set" >&2
  exit 0
fi

HEAD_COMMIT="$(git rev-parse HEAD)"
if [ "$PIZCO_FROZEN_COMMIT" != "$HEAD_COMMIT" ]; then
  echo "held-out partition refused: PIZCO_FROZEN_COMMIT is $PIZCO_FROZEN_COMMIT but HEAD is $HEAD_COMMIT" >&2
  exit 1
fi

echo "held-out partition frozen at $HEAD_COMMIT" >&2
run_partition held-out
