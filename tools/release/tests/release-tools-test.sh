#!/usr/bin/env bash
# Self-test for tools/release/stage-check.py and tools/release/manifest.py, run without Gradle.
#
# Every case starts from a complete fake staging repository generated from inventory.json (root
# publication, every target publication, module metadata whose variants point at the targets,
# POMs with full metadata, maven-metadata.xml and checksum sidecars, as a real Gradle publication
# writes them), breaks exactly one thing and asserts the check's exit code and the violation it
# names. The manifest case checks the listed paths, the exclusions, the order and every SHA-256
# against `shasum -a 256`.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tools="$here/.."
inventory="$tools/inventory.json"
version="0.1.0"
group_path="es/wiyarmir/pizco"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

# Writes a complete staging repository for $version into $1.
generate() {
  python3 -I - "$inventory" "$1" "$version" <<'PY'
import hashlib, json, os, sys

inventory, repo, version = sys.argv[1], sys.argv[2], sys.argv[3]
inv = json.load(open(inventory))
group = inv["group"]
gpath = os.path.join(repo, *group.split("."))

POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>{g}</groupId>
  <artifactId>{a}</artifactId>
  <version>{v}</version>
  <name>{a}</name>
  <description>Fake description of {a}</description>
  <url>https://github.com/wiyarmir/pizco</url>
  <licenses>
    <license>
      <name>Apache-2.0</name>
      <url>https://www.apache.org/licenses/LICENSE-2.0.txt</url>
    </license>
  </licenses>
  <scm>
    <connection>scm:git:https://github.com/wiyarmir/pizco.git</connection>
    <url>https://github.com/wiyarmir/pizco</url>
  </scm>
</project>
"""

def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    data = data.encode() if isinstance(data, str) else data
    with open(path, "wb") as f:
        f.write(data)
    for alg in ("md5", "sha1", "sha256", "sha512"):
        with open(path + "." + alg, "w") as f:
            f.write(hashlib.new(alg, data).hexdigest())

def metadata(artifact):
    write(os.path.join(gpath, artifact, "maven-metadata.xml"),
          f"<metadata><groupId>{group}</groupId><artifactId>{artifact}</artifactId></metadata>\n")

def expand(pattern, artifact):
    return pattern.format(a=artifact, v=version)

for module in inv["modules"]:
    a = module["artifactId"]
    vdir = os.path.join(gpath, a, version)
    variants = [
        {"name": "metadataApiElements", "files": [{"name": f"{a}-{version}.jar", "url": f"{a}-{version}.jar"}]},
        {"name": "metadataSourcesElements", "files": [{"name": f"{a}-{version}-sources.jar", "url": f"{a}-{version}-sources.jar"}]},
    ]
    for t in module["targets"]:
        ta = f"{a}-{t['suffix']}"
        for kind in ("ApiElements", "SourcesElements"):
            variants.append({
                "name": f"{t['suffix']}{kind}-published",
                "available-at": {"url": f"../../{ta}/{version}/{ta}-{version}.module",
                                 "group": group, "module": ta, "version": version},
            })
        tdir = os.path.join(gpath, ta, version)
        files = [f"{ta}-{version}.{t['artifact']}", f"{ta}-{version}-sources.jar"]
        files += [expand(p, ta) for p in t.get("extra", [])]
        tmodule = {
            "formatVersion": "1.1",
            "component": {"url": f"../../{a}/{version}/{a}-{version}.module",
                          "group": group, "module": a, "version": version},
            "variants": [{"name": f"v{i}", "files": [{"name": n, "url": n}]} for i, n in enumerate(files)],
        }
        write(os.path.join(tdir, f"{ta}-{version}.module"), json.dumps(tmodule, indent=2))
        write(os.path.join(tdir, f"{ta}-{version}.pom"), POM.format(g=group, a=ta, v=version))
        for n in files:
            write(os.path.join(tdir, n), f"payload of {n}\n")
        metadata(ta)
    root = {"formatVersion": "1.1",
            "component": {"group": group, "module": a, "version": version},
            "variants": variants}
    for p in module["root"]:
        n = expand(p, a)
        if n.endswith(".module"):
            write(os.path.join(vdir, n), json.dumps(root, indent=2))
        elif n.endswith(".pom"):
            write(os.path.join(vdir, n), POM.format(g=group, a=a, v=version))
        else:
            write(os.path.join(vdir, n), f"payload of {n}\n")
    metadata(a)
PY
}

# Edits the root .module of artifact $2 in repo $1 with the Python expression in $3 (`d` is the
# parsed document).
edit_module() {
  python3 -I - "$1/$group_path/$2/$version/$2-$version.module" "$3" <<'PY'
import json, sys
path, expr = sys.argv[1], sys.argv[2]
d = json.load(open(path))
exec(expr)
json.dump(d, open(path, "w"), indent=2)
PY
}

check() {
  python3 "$tools/stage-check.py" "$1" "$version" "$inventory"
}

# A fresh complete repository under $work/<case>; prints its path.
fresh() {
  local repo="$work/$1"
  generate "$repo"
  echo "$repo"
}

# Runs the stage check on $2 and requires exit 1 and an output line containing $3.
expect_violation() {
  local name="$1" repo="$2" needle="$3" out status
  set +e
  out="$(check "$repo" 2>&1)"
  status=$?
  set -e
  if ((status != 1)); then
    fail "$name: expected exit 1, got $status; output: $out"
  elif ! grep -qF -- "$needle" <<<"$out"; then
    fail "$name: no violation naming '$needle'; output: $out"
  else
    echo "ok: $name"
  fi
}

# complete repo passes
repo="$(fresh complete)"
set +e
out="$(check "$repo" 2>&1)"
status=$?
set -e
if ((status == 0)); then echo "ok: complete repo passes"; else fail "complete repo passes: exit $status; output: $out"; fi

# whole target removed, from the directory tree and from the root module
repo="$(fresh whole-target)"
rm -rf "$repo/$group_path/pizco-core-iosarm64"
edit_module "$repo" pizco-core \
  "d['variants'] = [v for v in d['variants'] if v.get('available-at', {}).get('module') != 'pizco-core-iosarm64']"
expect_violation "whole target removed" "$repo" "pizco-core: missing target iosarm64"

repo="$(fresh target-artifact)"
rm "$repo/$group_path/pizco-core-jvm/$version/pizco-core-jvm-$version.jar"
expect_violation "target artifact missing" "$repo" "pizco-core: missing file $group_path/pizco-core-jvm/$version/pizco-core-jvm-$version.jar"

repo="$(fresh target-pom)"
rm "$repo/$group_path/pizco-model-http-android/$version/pizco-model-http-android-$version.pom"
expect_violation "target POM missing" "$repo" "pizco-model-http: missing file $group_path/pizco-model-http-android/$version/pizco-model-http-android-$version.pom"

repo="$(fresh target-sources)"
rm "$repo/$group_path/pizco-testing-js/$version/pizco-testing-js-$version-sources.jar"
expect_violation "target sources jar missing" "$repo" "pizco-testing: missing file $group_path/pizco-testing-js/$version/pizco-testing-js-$version-sources.jar"

repo="$(fresh root-sources)"
rm "$repo/$group_path/shared-domain/$version/shared-domain-$version-sources.jar"
expect_violation "root sources jar missing" "$repo" "shared-domain: missing file $group_path/shared-domain/$version/shared-domain-$version-sources.jar"

repo="$(fresh extra-target)"
edit_module "$repo" pizco-core "d['variants'].append({'name': 'linuxX64ApiElements-published', \
  'available-at': {'url': '../../pizco-core-linuxx64/$version/pizco-core-linuxx64-$version.module', \
  'group': 'es.wiyarmir.pizco', 'module': 'pizco-core-linuxx64', 'version': '$version'}})"
expect_violation "extra target in root metadata" "$repo" "pizco-core: unexpected target linuxx64"

repo="$(fresh available-at)"
edit_module "$repo" pizco-testing "
for v in d['variants']:
    if v.get('available-at', {}).get('module') == 'pizco-testing-jvm':
        v['available-at']['url'] = '../../pizco-testing-jvm/$version/nowhere.module'
"
expect_violation "available-at points nowhere" "$repo" "nowhere.module"

repo="$(fresh no-licence)"
pom="$repo/$group_path/pizco-core-macosarm64/$version/pizco-core-macosarm64-$version.pom"
python3 -I - "$pom" <<'PY'
import re, sys
p = sys.argv[1]
s = open(p).read()
open(p, "w").write(re.sub(r"<licenses>.*</licenses>", "", s, flags=re.S))
PY
expect_violation "POM without licence" "$repo" "pizco-core-macosarm64-$version.pom: no Apache-2.0 licence"

repo="$(fresh llama)"
mkdir -p "$repo/$group_path/pizco-model-llama/$version"
echo "<project/>" >"$repo/$group_path/pizco-model-llama/$version/pizco-model-llama-$version.pom"
expect_violation "pizco-model-llama present" "$repo" "unexpected module pizco-model-llama"

repo="$(fresh stray-version)"
mkdir -p "$repo/$group_path/pizco-core/0.0.9"
echo x >"$repo/$group_path/pizco-core/0.0.9/pizco-core-0.0.9.pom"
expect_violation "version directory other than the release" "$repo" "pizco-core/0.0.9"

# manifest lists POMs, modules, artifacts and sources; excludes maven-metadata and sidecars;
# sorted; sha256 equals shasum -a 256
repo="$(fresh manifest)"
manifest="$work/manifest.json"
if ! python3 "$tools/manifest.py" "$repo" "$version" "v$version" 0123abcd >"$manifest"; then
  fail "manifest: manifest.py exited non-zero"
else
  expected="$work/expected.txt"
  listed="$work/listed.txt"
  (cd "$repo" && find . -type f ! -name 'maven-metadata.xml*' ! -name '*.md5' ! -name '*.sha1' \
    ! -name '*.sha256' ! -name '*.sha512' | sed 's|^\./||' | LC_ALL=C sort |
    while read -r f; do echo "$f $(shasum -a 256 "$f" | cut -d' ' -f1) $(wc -c <"$f" | tr -d ' ')"; done) \
    >"$expected"
  python3 -I - "$manifest" "$version" >"$listed" <<'PY' || fail "manifest: header or order wrong"
import json, sys
m = json.load(open(sys.argv[1]))
assert m["group"] == "es.wiyarmir.pizco", m["group"]
assert m["version"] == sys.argv[2], m["version"]
assert m["tag"] == "v" + sys.argv[2], m["tag"]
assert m["commit"] == "0123abcd", m["commit"]
assert list(m) == ["group", "version", "tag", "commit", "files"], list(m)
paths = [f["path"] for f in m["files"]]
assert paths == sorted(paths), "not sorted"
for f in m["files"]:
    print(f["path"], f["sha256"], f["size"])
PY
  if ! diff -u "$expected" "$listed" >&2; then
    fail "manifest: entries differ from the repository's payload files"
  else
    for needle in "pizco-core-$version.pom" "pizco-core-$version.module" "pizco-core-jvm-$version.jar" \
      "pizco-core-android-$version.aar" "shared-domain-js-$version.klib" "pizco-testing-$version-sources.jar"; do
      grep -qF "$needle " "$listed" || fail "manifest: $needle not listed"
    done
    if grep -E 'maven-metadata|\.(md5|sha1|sha256|sha512) ' "$listed" >&2; then
      fail "manifest: lists maven-metadata or a checksum sidecar"
    fi
    echo "ok: manifest ($(wc -l <"$listed" | tr -d ' ') files)"
  fi
fi

if ((failures > 0)); then
  echo "$failures release-tools case(s) failed" >&2
  exit 1
fi
echo "release-tools self-test passed"
