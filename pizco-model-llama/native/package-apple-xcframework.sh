#!/usr/bin/env bash
#
# Packages the shim's Apple static libraries as PizcoLlamaC.xcframework, which the Swift package
# consumes as a `binaryTarget(path:)`.
#
# One XCFramework rather than two loose archives because a binary target is the only way SwiftPM
# links a prebuilt library without `unsafeFlags`, which a package that another package depends on
# may not use.
#
#     package-apple-xcframework.sh <native-dir> <macos.a> <ios.a> <output.xcframework>
#
set -euo pipefail

native="${1:?usage: package-apple-xcframework.sh <native-dir> <macos.a> <ios.a> <output>}"
macos_library="${2:?missing the macOS archive}"
ios_library="${3:?missing the iOS archive}"
out="${4:?missing the output path}"

# `-headers` copies a whole directory into the slice, so it is staged: the source directory also
# holds the shim's .c files and its CMakeLists.txt, which have no business in a distributed
# framework.
headers="$(dirname "$out")/pizco-llama-headers"
rm -rf "$headers"
mkdir -p "$headers"
cp "$native/pizco_llama.h" "$native/apple/module.modulemap" "$headers/"

rm -rf "$out"
set -x
xcodebuild -create-xcframework \
  -library "$macos_library" -headers "$headers" \
  -library "$ios_library" -headers "$headers" \
  -output "$out"
