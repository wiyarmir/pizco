#!/usr/bin/env bash
# The committed `PizcoExample.xcodeproj` must be what XcodeGen produces *anywhere*, not only in a
# checkout that happens to sit in a directory of the maintainer's name.
#
# `project.yml` references the shared scenario folder from outside the project
# (`../../../evaluation/device-scenarios`). With `createIntermediateGroups` and no explicit group,
# XcodeGen synthesised the PBXGroup chain up to that path and named its top group after the
# **checkout directory's basename** — `pizca` here, `pizco` on the CI runner (`_work/pizco/pizco`) —
# and gave that group and the file reference ids derived from it. The committed project then matched
# only the machine that generated it, and `build.sh`'s drift check failed on the runner for a
# project that was perfectly in sync. Fixed by giving the folder reference an explicit `group:`
# (R-206); this test is what keeps it fixed.
#
# The check: regenerate the project in a detached worktree whose path basename is deliberately
# *not* the repository's, and require it to equal what that worktree has committed. The drift check
# in `build.sh` only proves the project matches `project.yml` *here*; this proves it matches
# everywhere, so the two together are determinism rather than coincidence.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
project_path="examples/ios/PizcoExample/PizcoExample.xcodeproj"

# A basename that is neither this checkout's nor the runner's, so a project that encodes either
# would be caught.
tmp="$(mktemp -d)"
alien="$tmp/not-the-pizco-checkout-name"
cleanup() {
  git -C "$root" worktree remove --force "$alien" >/dev/null 2>&1 || true
  rm -rf "$tmp"
}
trap cleanup EXIT

if [ "$(basename "$root")" = "$(basename "$alien")" ]; then
  echo "pick a different alien directory name; it must differ from the checkout's" >&2
  exit 1
fi

echo "== xcodeproj determinism: regenerating at HEAD in $alien"
git -C "$root" worktree add --detach "$alien" HEAD >/dev/null
# Deliberately with DEVELOPMENT_TEAM unset, exactly as `build.sh` generates it.
(cd "$alien/examples/ios/PizcoExample" && env -u DEVELOPMENT_TEAM xcodegen generate --quiet)

if ! git -C "$alien" diff --quiet -- "$project_path"; then
  echo "the committed PizcoExample.xcodeproj depends on the checkout directory name:" >&2
  echo "regenerating it under $alien produced a different project." >&2
  git -C "$alien" diff -- "$project_path" >&2
  exit 1
fi

# The invariant behind the diff, stated directly: no group in the generated project carries the
# name of a directory outside the project.
for name in "$(basename "$alien")" "$(basename "$root")" pizco pizca; do
  if grep -qE "^[[:space:]]+(name|path) = \"?$name\"?;" \
    "$alien/$project_path/project.pbxproj"; then
    echo "the generated project names a group after the directory '$name'" >&2
    exit 1
  fi
done

echo "== xcodeproj determinism: the committed project regenerates identically from another path"
