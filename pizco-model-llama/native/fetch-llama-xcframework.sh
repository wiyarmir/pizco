#!/usr/bin/env bash
#
# Fetches the upstream llama.cpp XCFramework at the pinned build and verifies it against the pinned
# checksum before anything uses it.
#
# The same asset and the same checksum the Swift package's `binaryTarget` would carry (R-150,
# pizco-model-llama/pinned.properties): the shim's Apple slices compile against this framework's
# headers and SwiftPM links the app against this very framework, so there is one engine binary in
# the process and it is the pinned one.
#
#     fetch-llama-xcframework.sh <build> <sha256> <output.xcframework>
#
set -euo pipefail

build="${1:?usage: fetch-llama-xcframework.sh <build> <sha256> <output.xcframework>}"
expected="${2:?missing sha256}"
out="${3:?missing output path}"

work="$(dirname "$out")/llama-xcframework-download"
zip="$work/llama-$build-xcframework.zip"
url="https://github.com/ggml-org/llama.cpp/releases/download/$build/llama-$build-xcframework.zip"
mkdir -p "$work"

if [ ! -f "$zip" ]; then
  echo "curl -fsSL -o $zip $url"
  curl -fsSL -o "$zip.part" "$url"
  mv "$zip.part" "$zip"
fi

actual="$(shasum -a 256 "$zip" | cut -d' ' -f1)"
echo "shasum -a 256 $zip -> $actual"
if [ "$actual" != "$expected" ]; then
  # Removed rather than kept: a mismatching archive must never be the thing a retry finds cached.
  rm -f "$zip"
  echo "checksum mismatch for $url"
  echo "  expected $expected (pinned.properties llamaXcframeworkSha256)"
  echo "  actual   $actual"
  exit 1
fi

rm -rf "$out" "$work/extracted"
mkdir -p "$work/extracted"
unzip -q "$zip" -d "$work/extracted"
# The release archive holds build-apple/llama.xcframework.
mv "$work/extracted/build-apple/llama.xcframework" "$out"
echo "llama.xcframework at $out"
