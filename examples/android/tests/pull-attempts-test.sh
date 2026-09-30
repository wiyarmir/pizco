#!/usr/bin/env bash
# A stdin-consuming adb must not steal the names of later attempt files.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cat >"$tmp/adb" <<'ADB'
#!/usr/bin/env bash
set -euo pipefail
[[ "$1" == -s && "$2" == TESTSERIAL && "$3" == shell ]]
case "$4" in
  *'ls files/attempts') printf 'first.json\r\nsecond.json\r\nthird.json\r\n' ;;
  *'cat files/attempts/'*)
    cat >/dev/null
    printf '{"file":"%s"}\n' "${4##*/}"
    ;;
  *) exit 2 ;;
esac
ADB
chmod +x "$tmp/adb"
count="$("$here/../pull-attempts.sh" "$tmp/adb" TESTSERIAL "$tmp/records")"
[[ "$count" == 3 ]]
for name in first second third; do
  [[ "$(cat "$tmp/records/$name.json")" == "{\"file\":\"$name.json\"}" ]]
done
if "$here/../pull-attempts.sh" "$tmp/adb" TESTSERIAL "$tmp/records" 2>/dev/null; then
  echo 'occupied evidence was overwritten' >&2
  exit 1
fi
echo 'all records copied despite stdin-consuming adb; occupied evidence refused'
