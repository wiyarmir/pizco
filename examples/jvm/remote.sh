#!/usr/bin/env bash
# Registry mode for the JVM consumer: usage remote.sh <version> <manifest>
#
# Resolves Pizco <version> from GitHub Packages alone, with credentials from
# PIZCO_PACKAGES_USER/PIZCO_PACKAGES_TOKEN, falling back to GITHUB_ACTOR/GITHUB_TOKEN, and runs the
# shared consumer (consume.sh): the same Gradle invocation as build.sh without -PpizcoRepo, a fresh
# Gradle user home, and the provenance check against <manifest>, the release's manifest.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if (($# != 2)); then
  echo "usage: remote.sh <version> <manifest>" >&2
  exit 2
fi
version="$1"
manifest="$(cd "$(dirname "$2")" 2>/dev/null && pwd)/$(basename "$2")" || true
if [[ ! -f "$manifest" ]]; then
  echo "remote.sh: no manifest at $2" >&2
  exit 2
fi
if [[ -z "${PIZCO_PACKAGES_USER:-}" || -z "${PIZCO_PACKAGES_TOKEN:-}" ]] &&
  [[ -z "${GITHUB_ACTOR:-}" || -z "${GITHUB_TOKEN:-}" ]]; then
  echo "remote.sh: set PIZCO_PACKAGES_USER and PIZCO_PACKAGES_TOKEN (or GITHUB_ACTOR and" \
    "GITHUB_TOKEN) to read GitHub Packages" >&2
  exit 2
fi

# shellcheck source=consume.sh
source "$here/consume.sh"
trap consume_cleanup EXIT

consume "$version" "$manifest"
