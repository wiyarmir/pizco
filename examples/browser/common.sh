# shellcheck shell=bash
# Shared by build.sh, live.sh and tests/build-gate-test.sh. Sourced, never run.
#
# Defines $here, $root, $chrome; puts yarn on PATH; and provides the evidence-mode build and the
# report checks. Sourcing it has no side effect beyond PATH and those variables.

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
chrome="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

# The consumer's JUnit cases in Karma at the time of writing; fewer means a suite went missing.
unit_floor=47

# yarn: the one on PATH, else the yarn the Kotlin/JS Gradle plugin provisions under ~/.gradle/yarn
# (the version directory is globbed and the highest version taken, so a Kotlin upgrade that bumps
# it does not break this). The Playwright webServer commands (`yarn static`, `yarn fault`) inherit
# this PATH.
if ! command -v yarn >/dev/null; then
  provisioned="$(printf '%s\n' "$HOME"/.gradle/yarn/yarn-v*/bin | sort -V | tail -n 1)"
  if [[ -x "$provisioned/yarn" ]]; then
    PATH="$provisioned:$PATH"
    export PATH
  fi
fi

require_tools() {
  command -v yarn >/dev/null || {
    echo "yarn is required: none on PATH and no Gradle-provisioned one under ~/.gradle/yarn" \
      "(running any Gradle JS task once, e.g. ./gradlew jsNodeTest, provisions it)" >&2
    exit 2
  }
  [[ -x "$chrome" ]] || { echo "Google Chrome is required at $chrome for Karma" >&2; exit 2; }
  echo "== yarn $(yarn --version) at $(command -v yarn)"
}

# Publishes into a fresh evidence repository ($1), then runs the resolution check, the unit tests in
# Karma and the production bundle against it alone, teeing Gradle's output to $2. Fails unless both
# test and bundle tasks executed, the bundle exists and the unit suite passed in full.
build_consumer() {
  local repo="$1" log="$2"
  echo "== evidence repository: $repo"
  (cd "$root" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)

  # A clean build is the evidence: nothing the record or Playwright reads may survive from an
  # earlier run, so the bundle's compile and webpack tasks are forced too.
  rm -rf "$here/build/dist" "$here/build/reports/profile" "$here/build/pizco-resolution.txt"
  echo "== resolution check, unit tests in headless Chrome, production bundle"
  # --profile writes the per-task durations the record reads jsBrowserTest's from.
  (cd "$here" && ./gradlew -PpizcoRepo="$repo" --profile \
    verifyPizcoResolution jsBrowserTest --rerun compileProductionExecutableKotlinJs --rerun \
    jsBrowserProductionWebpack --rerun jsBrowserDistribution --rerun) | tee "$log"

  local task
  for task in :verifyPizcoResolution :jsBrowserTest :compileProductionExecutableKotlinJs \
    :jsBrowserProductionWebpack :jsBrowserDistribution; do
    if grep -qE "^> Task $task (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$log"; then
      echo "$task did not execute" >&2; exit 1
    fi
    grep -qE "^> Task $task\$" "$log" || { echo "$task does not appear in the Gradle output" >&2; exit 1; }
  done
  local dist="$here/build/dist/js/productionExecutable"
  [[ -s "$dist/pizco-browser-example.js" && -s "$dist/index.html" ]] || { echo "no bundle under $dist" >&2; exit 1; }

  check_unit_results "$here/build/test-results/jsBrowserTest" "$unit_floor"
}

# Fails unless the JUnit XML under $1 holds at least $2 cases, none failed, errored or skipped.
check_unit_results() {
  python3 - "$1" "$2" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET
files = glob.glob(os.path.join(sys.argv[1], "*.xml"))
if not files: sys.exit("no JUnit XML under %s" % sys.argv[1])
total = failed = skipped = 0
for path in files:
    for case in ET.parse(path).getroot().iter("testcase"):
        total += 1
        if case.find("failure") is not None or case.find("error") is not None: failed += 1
        if case.find("skipped") is not None: skipped += 1
print(f"unit (Karma): executed {total - skipped}, skipped {skipped}, failures {failed}")
if total < int(sys.argv[2]) or failed or skipped:
    sys.exit(f"unit suite did not execute as expected (floor {sys.argv[2]})")
PY
}

# Fails unless the Playwright JSON report $1 holds a test whose title starts with each remaining
# argument, and every test in it has status "expected" (not unexpected, flaky or skipped).
check_playwright_report() {
  python3 - "$@" <<'PY'
import json, sys
r = json.load(open(sys.argv[1]))
expected = sys.argv[2:]
seen = {}
def walk(suite):
    for s in suite.get("suites", []): walk(s)
    for spec in suite.get("specs", []):
        for t in spec["tests"]:
            seen[spec["title"]] = t["status"]
for s in r.get("suites", []): walk(s)
missing = [e for e in expected if not any(k.startswith(e) for k in seen)]
bad = {k: v for k, v in seen.items() if v != "expected"}
print("playwright:", seen)
if missing or bad: sys.exit(f"missing {missing}, not passed {bad}")
PY
}

# Installs the e2e package and Playwright's bundled Chromium (both idempotent), then runs the
# Playwright project $1 into a fresh test-results directory. An API key, if given as $2, is put in
# the environment of the test command alone.
run_playwright() {
  (cd "$here/e2e" && yarn install --frozen-lockfile && yarn playwright install chromium \
    && rm -rf test-results \
    && if (( $# > 1 )); then
      PIZCO_LIVE_API_KEY="$2" yarn playwright test --project "$1"
    else
      yarn playwright test --project "$1"
    fi)
}
