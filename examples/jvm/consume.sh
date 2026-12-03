# Sourced by build.sh and remote.sh: the one consumer run both modes share.
#
# consume <version> <manifest> [gradle arguments...]
#
# Builds, checks and tests examples/jvm and runs DinnerDemo with a fresh, empty Gradle user home,
# so every Pizco file the build uses is downloaded during this run, then checks every downloaded
# Pizco file against <manifest> with tools/release/verify-provenance.py. The caller's EXIT trap
# calls consume_cleanup.

consume_here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
consume_root="$(cd "$consume_here/../.." && pwd)"
consume_home=""
consume_log=""

consume() {
  local version="$1" manifest="$2"
  shift 2
  local tmp="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
  tmp="${tmp%/}"
  consume_home="$(mktemp -d "$tmp/pizco-gradle-home.XXXXXX")"
  consume_log="$(mktemp "$tmp/pizco-consumer-log.XXXXXX")"
  echo "== consumer: fresh Gradle user home $consume_home"

  "$consume_here/gradlew" -p "$consume_here" --gradle-user-home "$consume_home" \
    ktfmtCheck test run -PpizcoVersion="$version" "$@" --rerun-tasks | tee "$consume_log"

  if ! grep -qx "saved plan-1, ledger 1" "$consume_log"; then
    echo "DinnerDemo did not print 'saved plan-1, ledger 1'" >&2
    return 1
  fi
  python3 - "$consume_here/build/test-results/test" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET
tests = skipped = failed = 0
for path in glob.glob(os.path.join(sys.argv[1], "TEST-*.xml")):
    suite = ET.parse(path).getroot()
    tests += int(suite.get("tests"))
    skipped += int(suite.get("skipped"))
    failed += int(suite.get("failures")) + int(suite.get("errors"))
print(f"== consumer tests: {tests - skipped - failed} passed, {skipped} skipped, {failed} failed")
sys.exit(1 if failed or tests - skipped == 0 else 0)
PY

  echo "== provenance against $manifest"
  python3 "$consume_root/tools/release/verify-provenance.py" --manifest "$manifest" \
    --gradle-home "$consume_home" --version "$version" --require \
    pizco-core pizco-core-jvm pizco-model-http pizco-model-http-jvm \
    pizco-testing pizco-testing-jvm shared-domain shared-domain-jvm
}

# Stops the daemon this run started in the throwaway home, then removes the home and the log.
consume_cleanup() {
  if [[ -n "$consume_home" ]]; then
    "$consume_here/gradlew" -p "$consume_here" --gradle-user-home "$consume_home" --stop -q \
      >/dev/null 2>&1 || true
    rm -rf "$consume_home"
  fi
  [[ -z "$consume_log" ]] || rm -f "$consume_log"
}
