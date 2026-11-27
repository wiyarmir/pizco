#!/usr/bin/env bash
# The blind input directory of every adjudication role (R-439). Usage: build-blind.sh <repo> <reportdir-rel> [--check]
# Without --check it builds /private/tmp/dinner-corpus-blind/adjudicate/blind/ fresh (refusing an existing one) and
# makes it read-only. Both modes then check that it holds exactly packets/case-NNNN.md, corpus-v2's RUBRIC.md and
# INGREDIENTS.md and Recipes.kt, each byte-identical to the repository's, and no mapping.json.
set -euo pipefail
repo="$1"; rel="$2"; mode="${3:-}"
blind=/private/tmp/dinner-corpus-blind/adjudicate/blind
expected() {
  ls "$repo/$rel/packets" | grep -E '^case-[0-9]{4}\.md$' | while read -r f; do printf 'packets/%s\t%s\n' "$f" "$repo/$rel/packets/$f"; done
  printf 'RUBRIC.md\t%s\n' "$repo/evaluation/corpus-v2/RUBRIC.md"
  printf 'INGREDIENTS.md\t%s\n' "$repo/evaluation/corpus-v2/INGREDIENTS.md"
  printf 'Recipes.kt\t%s\n' "$repo/examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/Recipes.kt"
}
if [ "$mode" != "--check" ]; then
  test ! -e "$blind" || { echo "refusing: $blind exists" >&2; exit 2; }
  mkdir -p "$blind/packets"
  expected | while IFS=$'\t' read -r dst src; do cp "$src" "$blind/$dst"; done
  chmod -R a-w "$blind"
fi
test -d "$blind" || { echo "no blind directory $blind" >&2; exit 1; }
[ -z "$(find "$blind" ! -type f ! -type d)" ] || { echo "blind: a non-regular file is present" >&2; exit 1; }
[ -z "$(find "$blind" -name mapping.json)" ] || { echo "blind: mapping.json is present" >&2; exit 1; }
diff <(expected | cut -f1 | sort) <(cd "$blind" && find . -type f | sed 's#^\./##' | sort) >&2 || { echo "blind: file list differs from the expected one" >&2; exit 1; }
expected | while IFS=$'\t' read -r dst src; do cmp -s "$src" "$blind/$dst" || { echo "blind: $dst differs from $src" >&2; exit 1; }; done
echo "blind OK: $(cd "$blind" && find . -type f | wc -l | tr -d ' ') files"
