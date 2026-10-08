#!/usr/bin/env bash
# Opt-in live run for the Kotlin/JS browser consumer (spec §8).
#
# Builds the consumer in evidence mode exactly as build.sh does, then runs the Playwright `live`
# project against an OpenAI-compatible server the caller started (its CORS must allow
# http://localhost:4173). A run whose live scenarios skipped fails. The API key is read by the
# spec from the environment and typed into the page's password field; it is never echoed, never a
# Gradle property and never in a URL, and the live project records no trace, video or screenshot.
set -euo pipefail
# shellcheck source=common.sh
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

live=("live tool call" "live streaming" "live cancellation" "live session recreation")

if [[ "${PIZCO_LIVE:-}" != "1" ]]; then
  echo "live.sh needs PIZCO_LIVE=1 with PIZCO_LIVE_BASE_URL and PIZCO_LIVE_MODEL" \
    "(PIZCO_LIVE_API_KEY optional)" >&2
  exit 2
fi
for var in PIZCO_LIVE_BASE_URL PIZCO_LIVE_MODEL; do
  [[ -n "${!var:-}" ]] || { echo "PIZCO_LIVE=1 needs $var" >&2; exit 2; }
done
echo "== live run requested: $PIZCO_LIVE_MODEL at $PIZCO_LIVE_BASE_URL"
# The key reaches only the Playwright test command, never Gradle or its daemon.
api_key="${PIZCO_LIVE_API_KEY:-}"
unset PIZCO_LIVE_API_KEY

require_tools
repo="$(mktemp -d)"; log="$(mktemp)"
trap 'rm -rf "$repo" "$log"' EXIT
build_consumer "$repo" "$log"

echo "== Playwright (live)"
status=0
if [[ -n "$api_key" ]]; then
  run_playwright live "$api_key" || status=$?
else
  run_playwright live || status=$?
fi
# The key must not survive in anything the run leaves behind (spec §4.3). Searched for, never
# printed; a hit deletes the results and fails the run.
if [[ -n "$api_key" ]] \
  && grep -rqF -- "$api_key" "$here/e2e/test-results" "$here/e2e/playwright-report" 2>/dev/null; then
  rm -rf "$here/e2e/test-results" "$here/e2e/playwright-report"
  echo "the API key was found in the Playwright output; it has been deleted" >&2
  exit 1
fi
(( status == 0 )) || exit "$status"
check_playwright_report "$here/e2e/test-results/report.json" "${live[@]}"

echo
echo "=============================== live record ==================================="
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
# porcelain status, not `git diff`: an untracked file also makes the tree dirty.
echo "working tree:        $(cd "$root" && [[ -z "$(git status --porcelain)" ]] && echo clean || echo dirty)"
echo "model:               $PIZCO_LIVE_MODEL at $PIZCO_LIVE_BASE_URL"
echo "Playwright:          $(cd "$here/e2e" && yarn -s playwright --version)"
echo "Playwright browser:  Chromium $(cat "$here/e2e/test-results/browser-version.txt")"
echo "==============================================================================="
