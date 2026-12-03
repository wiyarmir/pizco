#!/usr/bin/env bash
# Checks a registry against the release manifest (P-2): usage verify-registry.sh <manifest> <registry-url>
#
# Downloads every path the manifest lists from <registry-url>/<path>, following redirects (GitHub
# Packages answers with a 302 to its blob storage; curl drops the credentials on a cross-host
# redirect), and compares its size and SHA-256 with the manifest's. A 404 is retried, up to 6
# attempts per file, PIZCO_REGISTRY_RETRY_DELAY seconds apart (default 10), because a file can
# become visible shortly after the publish; any other failure and any mismatch fail at once.
# Prints one line per mismatch or failed download and exits 1 on any; prints
# `registry: ok (<n> files)` and exits 0 when every file matches.
# Credentials, sent only when set: PIZCO_PACKAGES_USER/PIZCO_PACKAGES_TOKEN when both are set, else
# GITHUB_ACTOR/GITHUB_TOKEN when both are set.
set -euo pipefail

if (($# != 2)); then
  echo "usage: verify-registry.sh <manifest> <registry-url>" >&2
  exit 2
fi
manifest="$1"
registry="${2%/}"
if [[ ! -f "$manifest" ]]; then
  echo "verify-registry.sh: no manifest at $manifest" >&2
  exit 2
fi

auth=()
if [[ -n "${PIZCO_PACKAGES_USER:-}" && -n "${PIZCO_PACKAGES_TOKEN:-}" ]]; then
  auth=(-u "$PIZCO_PACKAGES_USER:$PIZCO_PACKAGES_TOKEN")
elif [[ -n "${GITHUB_ACTOR:-}" && -n "${GITHUB_TOKEN:-}" ]]; then
  auth=(-u "$GITHUB_ACTOR:$GITHUB_TOKEN")
fi

tmp="$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/pizco-registry.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

# <path> <sha256> <size>, one line per manifest file.
entries="$tmp/entries"
python3 -I - "$manifest" >"$entries" <<'PY'
import json, sys
for f in json.load(open(sys.argv[1]))["files"]:
    print(f["path"], f["sha256"], f["size"])
PY

attempts=6
delay="${PIZCO_REGISTRY_RETRY_DELAY:-10}"
failures=0
count=0
while read -r path sha size; do
  count=$((count + 1))
  file="$tmp/download"
  for ((attempt = 1; ; attempt++)); do
    rm -f "$file"
    set +e
    code="$(curl -fsSL ${auth[@]+"${auth[@]}"} -o "$file" -w '%{http_code}' "$registry/$path" 2>"$tmp/curl.err")"
    status=$?
    set -e
    if ((status == 0 || attempt >= attempts)) || [[ "$code" != 404 ]]; then
      break
    fi
    sleep "$delay"
  done
  if ((status != 0)); then
    echo "$path: HTTP $code after $attempt attempt(s) (curl exit $status: $(tr '\n' ' ' <"$tmp/curl.err"))"
    failures=$((failures + 1))
    continue
  fi
  got_size="$(wc -c <"$file" | tr -d ' ')"
  got_sha="$(shasum -a 256 "$file" | cut -d' ' -f1)"
  if [[ "$got_size" != "$size" ]]; then
    echo "$path: size $got_size != manifest $size"
    failures=$((failures + 1))
  elif [[ "$got_sha" != "$sha" ]]; then
    echo "$path: sha256 $got_sha != manifest $sha"
    failures=$((failures + 1))
  fi
done <"$entries"

if ((failures > 0)); then
  echo "registry: $failures of $count files differ from $manifest" >&2
  exit 1
fi
echo "registry: ok ($count files)"
