#!/usr/bin/env bash
# Pull an already completed device run without launching inference again.
set -euo pipefail
if [[ $# -ne 3 ]]; then
  echo "usage: ${BASH_SOURCE[0]##*/} <adb path> <serial> <empty destination>" >&2
  exit 2
fi
adb="$1"
serial="$2"
destination="$3"
app=es.wiyarmir.pizco.example
mkdir -p "$destination"
if [[ -n "$(find "$destination" -mindepth 1 -print -quit)" ]]; then
  echo "refusing occupied evidence directory: $destination" >&2
  exit 1
fi
names="$("$adb" -s "$serial" shell "run-as $app ls files/attempts" | tr -d '\r')"
copied=0
while IFS= read -r name; do
  [[ -n "$name" ]] || continue
  if [[ "$name" != *.json || "$name" == */* ]]; then
    echo "unexpected attempt filename: $name" >&2
    exit 1
  fi
  # adb otherwise forwards the loop's remaining filename input to the remote shell (R-232).
  "$adb" -s "$serial" shell "run-as $app cat files/attempts/$name" </dev/null >"$destination/$name"
  copied=$((copied + 1))
done <<<"$names"
printf '%s\n' "$copied"
