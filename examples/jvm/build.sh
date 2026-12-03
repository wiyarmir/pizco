#!/usr/bin/env bash
# Local evidence mode for the JVM consumer.
#
# Publishes pizco-core, pizco-model-http, pizco-testing and shared-domain into a fresh staging
# repository with the four per-module tasks (never the root aggregate, which also carries
# pizco-model-llama), writes its manifest with tools/release/manifest.py, serves it on loopback
# HTTP (R-473, pre-flight F-5: a file: repository is used in place and never reaches the Gradle
# cache the provenance check walks), and runs the shared consumer (consume.sh) against it alone.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
# shellcheck source=consume.sh
source "$here/consume.sh"

version="$(sed -n 's/^pizcoVersion=//p' "$root/gradle.properties")"
tmp="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
tmp="${tmp%/}"
repo="$(mktemp -d "$tmp/pizco-stage.XXXXXX")"
manifest="$(mktemp "$tmp/pizco-manifest.XXXXXX")"
server_pid=""
cleanup() {
  [[ -z "$server_pid" ]] || kill "$server_pid" 2>/dev/null || true
  consume_cleanup
  rm -rf "$repo" "$manifest"
}
trap cleanup EXIT

echo "== staging $version into $repo"
(cd "$root" && ./gradlew -q \
  :pizco-core:publishAllPublicationsToEvidenceRepository \
  :pizco-model-http:publishAllPublicationsToEvidenceRepository \
  :pizco-testing:publishAllPublicationsToEvidenceRepository \
  :examples:shared-domain:publishAllPublicationsToEvidenceRepository \
  -PpizcoEvidenceRepo="$repo")
python3 "$root/tools/release/manifest.py" "$repo" "$version" "v$version" \
  "$(git -C "$root" rev-parse HEAD)" >"$manifest"

port="$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1]); s.close()')"
python3 -m http.server --bind 127.0.0.1 --directory "$repo" "$port" >/dev/null 2>&1 &
server_pid=$!
for _ in $(seq 1 50); do
  curl -sf -o /dev/null "http://127.0.0.1:$port/" && break
  sleep 0.1
done
curl -sf -o /dev/null "http://127.0.0.1:$port/" || { echo "staging server did not start" >&2; exit 1; }
echo "== staging repository served at http://127.0.0.1:$port"

consume "$version" "$manifest" -PpizcoRepo="http://127.0.0.1:$port"
