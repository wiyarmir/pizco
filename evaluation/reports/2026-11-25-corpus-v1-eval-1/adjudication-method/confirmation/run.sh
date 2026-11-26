#!/usr/bin/env bash
# Blind codex confirmation of eval-1 adjudication decisions. Usage: run.sh <repo> <reportdir-rel> <workdir> <batchsize>
set -euo pipefail
repo="$1"; rel="$2"; work="$3"; size="$4"
here="$(cd "$(dirname "$0")" && pwd)"
blind="$work/blind"; outd="$work/out"
test ! -e "$work" || { echo "refusing: $work exists; use a fresh workdir" >&2; exit 2; }
mkdir -p "$blind/packets" "$blind/decisions" "$outd" "$work/batches" "$work/prompts" "$work/logs"
cp "$repo/$rel"/packets/case-*.md "$blind/packets/"
cp "$repo/$rel"/adjudication/case-*.json "$blind/decisions/"
cp "$repo/evaluation/corpus-v1/RUBRIC.md" "$repo/evaluation/corpus-v1/INGREDIENTS.md" "$blind/"
cp "$repo/examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/Recipes.kt" "$blind/"
test ! -e "$blind/packets/mapping.json"
source "$HOME/.nvm/nvm.sh"; nvm use stable >/dev/null
codex --version
ls "$blind/packets" | sed 's/\.md$//' | sort > "$work/cases.txt"
split -l "$size" "$work/cases.txt" "$work/batches/batch-"
for b in "$work"/batches/batch-*; do
  name="$(basename "$b")"
  { cat "$here/prompt-head.md"; sed 's/^/- /' "$b"; } > "$work/prompts/$name.prompt"
  echo "run $name ($(wc -l < "$b") cases) $(date -u +%H:%M:%S)"
  codex exec -s read-only --skip-git-repo-check -C "$blind" --color never \
    --output-schema "$here/schema.json" -o "$outd/$name.json" - < "$work/prompts/$name.prompt" > "$work/logs/$name.log" 2>&1 \
    || { echo "FAILED $name"; rm -f "$outd/$name.json"; }
done
echo done
