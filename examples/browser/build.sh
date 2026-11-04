#!/usr/bin/env bash
# Evidence run for the Kotlin/JS browser consumer (spec §7).
#
# Publishes the pizco JS artifacts into a fresh evidence repository, builds and unit-tests the
# consumer against it alone (Karma, installed Chrome), runs the deterministic Playwright suite
# (bundled Chromium) against the production bundle, and prints the evidence record.
set -euo pipefail
# shellcheck source=common.sh
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"

deterministic=("CORS allowed" "credentials over CORS" "CORS denied" "streaming"
  "two-tab session CAS" "two-tab repository replay" "reload recovery" "reload persistence"
  "cancellation after the first delta" "session recreation" "database open failure")

echo "== build gate self-test"
"$here/tests/build-gate-test.sh"

require_tools
repo="$(mktemp -d)"; log="$(mktemp)"
trap 'rm -rf "$repo" "$log"' EXIT
build_consumer "$repo" "$log"

echo "== Playwright"
run_playwright deterministic
check_playwright_report "$here/e2e/test-results/report.json" "${deterministic[@]}"

profile="$(find "$here/build/reports/profile" -name 'profile-*.html' -print -quit)"
duration="$(python3 - "$profile" <<'PY'
import re, sys
html = open(sys.argv[1]).read()
m = re.search(r"<td[^>]*>:jsBrowserTest</td>\s*<td[^>]*>([^<]+)</td>", html)
print(m.group(1) if m else "not found in the Gradle profile")
PY
)"

echo
echo "=============================== evidence record ==============================="
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
# porcelain status, not `git diff`: an untracked file also makes the tree dirty.
echo "working tree:        $(cd "$root" && [[ -z "$(git status --porcelain)" ]] && echo clean || echo dirty)"
echo "resolved coordinates (from examples/browser/build/pizco-resolution.txt):"; sed 's/^/  /' "$here/build/pizco-resolution.txt"
echo "Karma browser:       Google Chrome $("$chrome" --version | sed 's/Google Chrome //')"
echo "Playwright:          $(cd "$here/e2e" && yarn -s playwright --version)"
echo "Playwright browser:  Chromium $(cat "$here/e2e/test-results/browser-version.txt")"
echo "jsBrowserTest duration: $duration (Gradle --profile)"
echo "==============================================================================="
