#!/usr/bin/env bash
# Self-test for tools/release/stage-check.py, tools/release/manifest.py,
# tools/release/verify-provenance.py and tools/release/verify-registry.sh, run without Gradle.
#
# Every case starts from a complete fake staging repository generated from inventory.json (root
# publication, every target publication, module metadata whose variants point at the targets,
# POMs with full metadata, maven-metadata.xml and checksum sidecars, as a real Gradle publication
# writes them), breaks exactly one thing and asserts the check's exit code and the violation it
# names. The manifest case checks the listed paths, the exclusions, the order and every SHA-256
# against `shasum -a 256`. The provenance cases build a fake consumer Gradle cache from a complete
# repository and its manifest, break one thing each, and assert the exit code and the violation;
# the fake Android publications name their AAR for the cache apart from its repository path, as
# Gradle does, so an Android consumer's cache holds `pizco-core.aar` (R-479).
# The registry cases serve a complete repository over loopback HTTP, directly, through redirects
# and with delayed visibility, and break one served file each.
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
        # Gradle names a file for its consumers' cache (`files[].name`) apart from its repository
        # path (`files[].url`); for the Android AAR they differ, as in a real publication:
        # `pizco-core.aar` -> `pizco-core-android-0.1.0.aar`.
        def cache_name(n):
            return f"{a}.aar" if t["suffix"] == "android" and n.endswith(".aar") else n
        tmodule = {
            "formatVersion": "1.1",
            "component": {"url": f"../../{a}/{version}/{a}-{version}.module",
                          "group": group, "module": a, "version": version},
            "variants": [{"name": f"v{i}", "files": [{"name": cache_name(n), "url": n}]}
                         for i, n in enumerate(files)],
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

# verify-provenance.py: a fake consumer Gradle home whose cache holds files copied from a complete
# staging repository, laid out as Gradle lays them out
# (caches/modules-2/files-2.1/<group>/<module>/<version>/<sha1>/<file>), checked against that
# repository's manifest.
prov_repo="$(fresh provenance)"
prov_manifest="$work/provenance-manifest.json"
python3 "$tools/manifest.py" "$prov_repo" "$version" "v$version" 0123abcd >"$prov_manifest"

# Copies <module>/<version>/<file> from the staging repository into the cache of Gradle home $1,
# under the name $4 when given (Gradle caches a file under its module metadata's `files[].name`,
# which for an Android AAR is not the repository file name).
cache_file() {
  local home="$1" module="$2" file="$3" name="${4:-$3}" src dest
  src="$prov_repo/$group_path/$module/$version/$file"
  dest="$home/caches/modules-2/files-2.1/es.wiyarmir.pizco/$module/$version/$(shasum -a 1 "$src" | cut -d' ' -f1)"
  mkdir -p "$dest"
  cp "$src" "$dest/$name"
}

# A fresh Gradle home under $work/<case> holding pizco-core and pizco-core-jvm as a JVM consumer
# downloads them; prints its path.
fresh_home() {
  local home="$work/home-$1"
  cache_file "$home" pizco-core "pizco-core-$version.module"
  cache_file "$home" pizco-core "pizco-core-$version.pom"
  cache_file "$home" pizco-core-jvm "pizco-core-jvm-$version.module"
  cache_file "$home" pizco-core-jvm "pizco-core-jvm-$version.pom"
  cache_file "$home" pizco-core-jvm "pizco-core-jvm-$version.jar"
  echo "$home"
}

provenance() {
  local home="$1"
  shift
  python3 "$tools/verify-provenance.py" --manifest "$prov_manifest" --gradle-home "$home" \
    --version "$version" --require "$@"
}

# Runs the provenance check on home $2 with the required modules in $4.. and requires exit 1 and
# an output line containing $3.
expect_provenance_violation() {
  local name="$1" home="$2" needle="$3" out status
  shift 3
  set +e
  out="$(provenance "$home" "$@" 2>&1)"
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

home="$(fresh_home pass)"
set +e
out="$(provenance "$home" pizco-core pizco-core-jvm 2>&1)"
status=$?
set -e
if ((status != 0)); then
  fail "provenance passes on matching cache: exit $status; output: $out"
elif ! grep -qF "provenance: ok" <<<"$out" || ! grep -qF "pizco-core-jvm" <<<"$out"; then
  fail "provenance passes on matching cache: no 'provenance: ok' naming pizco-core-jvm; output: $out"
else
  echo "ok: provenance passes on matching cache"
fi

home="$(fresh_home unlisted)"
stray="$home/caches/modules-2/files-2.1/es.wiyarmir.pizco/pizco-core-jvm/$version/0000/pizco-core-jvm-$version-extra.jar"
mkdir -p "$(dirname "$stray")"
echo "not published" >"$stray"
expect_provenance_violation "cached file not in manifest" "$home" \
  "pizco-core-jvm/$version/pizco-core-jvm-$version-extra.jar: not in the manifest" \
  pizco-core pizco-core-jvm

home="$(fresh_home sha)"
jar="$(find "$home" -name "pizco-core-jvm-$version.jar")"
echo "tampered" >>"$jar"
expect_provenance_violation "sha differs" "$home" \
  "pizco-core-jvm/$version/pizco-core-jvm-$version.jar: sha256" pizco-core pizco-core-jvm

home="$(fresh_home version)"
old="$home/caches/modules-2/files-2.1/es.wiyarmir.pizco/pizco-core/0.0.9/1111"
mkdir -p "$old"
echo "<project/>" >"$old/pizco-core-0.0.9.pom"
expect_provenance_violation "version directory differs" "$home" \
  "pizco-core: version directory 0.0.9" pizco-core pizco-core-jvm

# A manifest for another release: every cached file still matches by path and SHA-256, so only the
# manifest's own version can reject it.
home="$(fresh_home manifest-version)"
good_manifest="$prov_manifest"
prov_manifest="$work/provenance-manifest-0.0.9.json"
python3 -I - "$good_manifest" "$prov_manifest" <<'PY2'
import json, sys
m = json.load(open(sys.argv[1]))
m["version"] = "0.0.9"
json.dump(m, open(sys.argv[2], "w"), indent=2)
PY2
expect_provenance_violation "manifest version differs" "$home" \
  "manifest version 0.0.9 != $version" pizco-core pizco-core-jvm
prov_manifest="$good_manifest"

home="$(fresh_home absent)"
expect_provenance_violation "required module absent" "$home" \
  "shared-domain-jvm: required module absent" pizco-core pizco-core-jvm shared-domain-jvm

# An Android consumer's cache, laid out as Gradle really lays it out: the AAR is cached as
# `pizco-core.aar` (its module metadata's `files[].name`) while the repository and the manifest hold
# it as `pizco-core-android-0.1.0.aar` (`files[].url`). Only the manifest-verified
# pizco-core-android .module can map one to the other.
fresh_android_home() {
  local home="$work/home-android-$1"
  cache_file "$home" pizco-core "pizco-core-$version.module"
  cache_file "$home" pizco-core "pizco-core-$version.pom"
  cache_file "$home" pizco-core-android "pizco-core-android-$version.module"
  cache_file "$home" pizco-core-android "pizco-core-android-$version.pom"
  cache_file "$home" pizco-core-android "pizco-core-android-$version.aar" pizco-core.aar
  echo "$home"
}

home="$(fresh_android_home pass)"
set +e
out="$(provenance "$home" pizco-core pizco-core-android 2>&1)"
status=$?
set -e
if ((status != 0)); then
  fail "provenance maps a cached name to its publication path: exit $status; output: $out"
elif ! grep -qF "provenance: ok, 5 files" <<<"$out" ||
  ! grep -qF "pizco-core.aar (pizco-core-android-$version.aar)" <<<"$out"; then
  fail "provenance maps a cached name to its publication path: no 'provenance: ok, 5 files'" \
    "naming pizco-core.aar as pizco-core-android-$version.aar; output: $out"
else
  echo "ok: provenance maps a cached name to its publication path"
fi

home="$(fresh_android_home sha)"
aar="$(find "$home" -name pizco-core.aar)"
echo "tampered" >>"$aar"
expect_provenance_violation "mapped name with other bytes" "$home" \
  "pizco-core-android/$version/pizco-core.aar (pizco-core-android-$version.aar): sha256" \
  pizco-core pizco-core-android

# A cached name no verified .module lists: nothing maps it, and the name itself is not published.
home="$(fresh_android_home unlisted)"
stray="$home/caches/modules-2/files-2.1/es.wiyarmir.pizco/pizco-core-android/$version/0000/pizco-core-extra.aar"
mkdir -p "$(dirname "$stray")"
cp "$aar" "$stray"
expect_provenance_violation "cached name no verified module lists" "$home" \
  "pizco-core-android/$version/pizco-core-extra.aar: not in the manifest" \
  pizco-core pizco-core-android

# A .module that does not match the manifest is not trusted to map names: the genuine AAR it lists
# is then rejected too, not only the .module itself.
home="$(fresh_android_home module)"
module="$(find "$home" -name "pizco-core-android-$version.module")"
python3 -I - "$module" <<'PY5'
import json, sys
p = sys.argv[1]
d = json.load(open(p))
d["variants"].append({"name": "extra", "files": [{"name": "x.jar", "url": "x.jar"}]})
json.dump(d, open(p, "w"), indent=2)
PY5
expect_provenance_violation "untrusted module maps nothing (module)" "$home" \
  "pizco-core-android/$version/pizco-core-android-$version.module: sha256" \
  pizco-core pizco-core-android
expect_provenance_violation "untrusted module maps nothing (aar)" "$home" \
  "pizco-core-android/$version/pizco-core.aar: not in the manifest" \
  pizco-core pizco-core-android

# verify-registry.sh: a complete staging repository served over loopback by a small
# `http.server` registry stands in for GitHub Packages (no credentials are set, so none are sent),
# checked against that repository's manifest. Besides plain files, the server answers
# `/redirect/<path>` with a 302 to `/<path>` (as GitHub Packages redirects to its blob storage) and
# `/late<N>/<path>` with 404 for the first N requests of each path, then the file. Each case breaks
# one served file, runs the check and restores the file.
reg_repo="$(fresh registry)"
reg_manifest="$work/registry-manifest.json"
python3 "$tools/manifest.py" "$reg_repo" "$version" "v$version" 0123abcd >"$reg_manifest"
python3 -I - "$reg_repo" "$work/registry-port" 2>"$work/http.log" <<'PY4' &
import collections, functools, http.server, re, sys

repo, port_file = sys.argv[1], sys.argv[2]
seen = collections.Counter()

class Handler(http.server.SimpleHTTPRequestHandler):
    def do_GET(self):
        m = re.match(r"^/late(\d+)(/.*)$", self.path)
        if self.path.startswith("/redirect/"):
            self.send_response(302)
            self.send_header("Location", self.path[len("/redirect"):])
            self.send_header("Content-Length", "0")
            self.end_headers()
        elif m:
            seen[m.group(2)] += 1
            if seen[m.group(2)] <= int(m.group(1)):
                self.send_error(404)
            else:
                self.path = m.group(2)
                super().do_GET()
        else:
            super().do_GET()

server = http.server.ThreadingHTTPServer(
    ("127.0.0.1", 0), functools.partial(Handler, directory=repo))
with open(port_file, "w") as f:
    f.write(str(server.server_address[1]))
sys.stderr.flush()
server.serve_forever()
PY4
reg_pid=$!
trap 'kill "$reg_pid" 2>/dev/null || true; rm -rf "$work"' EXIT
for _ in $(seq 1 50); do
  [[ -s "$work/registry-port" ]] && curl -sf -o /dev/null "http://127.0.0.1:$(cat "$work/registry-port")/" && break
  sleep 0.1
done
if ! [[ -s "$work/registry-port" ]] ||
  ! curl -sf -o /dev/null "http://127.0.0.1:$(cat "$work/registry-port")/"; then
  echo "staging server did not start" >&2
  exit 1
fi
reg_url="http://127.0.0.1:$(cat "$work/registry-port")"

# Runs verify-registry.sh against $reg_url$1 with no credentials and no retry delay.
registry() {
  env -u PIZCO_PACKAGES_USER -u PIZCO_PACKAGES_TOKEN -u GITHUB_ACTOR -u GITHUB_TOKEN \
    PIZCO_REGISTRY_RETRY_DELAY=0 "$tools/verify-registry.sh" "$reg_manifest" "$reg_url${1:-}"
}

# Runs the registry check under prefix $3 and requires exit 1 and an output line containing $2.
expect_registry_violation() {
  local name="$1" needle="$2" out status
  set +e
  out="$(registry "${3:-}" 2>&1)"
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

# Requests in the server log whose path starts with $1.
requests() {
  grep -cF "\"GET $1" "$work/http.log" || true
}

# Runs the registry check under prefix $2 and requires exit 0 and `registry: ok (<n> files)`.
expect_registry_ok() {
  local name="$1" out status
  set +e
  out="$(registry "${2:-}" 2>&1)"
  status=$?
  set -e
  if ((status != 0)); then
    fail "$name: exit $status; output: $out"
    return 1
  elif ! grep -qF "registry: ok ($reg_files files)" <<<"$out"; then
    fail "$name: no 'registry: ok ($reg_files files)'; output: $out"
    return 1
  fi
}

reg_files="$(python3 -I -c 'import json, sys; print(len(json.load(open(sys.argv[1]))["files"]))' "$reg_manifest")"
if expect_registry_ok "registry matches manifest"; then
  if (($(requests /es/) != reg_files)); then
    fail "registry matches manifest: expected $reg_files downloads, server log has $(requests /es/)"
  else
    echo "ok: registry matches manifest"
  fi
fi

jar_path="$group_path/pizco-core-jvm/$version/pizco-core-jvm-$version.jar"
cp "$reg_repo/$jar_path" "$work/saved"
echo "tampered" >>"$reg_repo/$jar_path"
expect_registry_violation "registry file differs" "$jar_path: "
cp "$work/saved" "$reg_repo/$jar_path"

aar_path="$group_path/pizco-core-android/$version/pizco-core-android-$version.aar"
mv "$reg_repo/$aar_path" "$work/saved"
before="$(requests "/$aar_path")"
expect_registry_violation "registry file missing (404) after every retry" "$aar_path: HTTP 404"
if (($(requests "/$aar_path") - before != 6)); then
  fail "registry file missing: expected 6 attempts, server log has $(($(requests "/$aar_path") - before))"
else
  echo "ok: registry file missing is tried 6 times"
fi
mv "$work/saved" "$reg_repo/$aar_path"

# Same size, different bytes: only the SHA-256 can reject it.
pom_path="$group_path/shared-domain-js/$version/shared-domain-js-$version.pom"
cp "$reg_repo/$pom_path" "$work/saved"
python3 -I - "$reg_repo/$pom_path" <<'PY3'
import sys
p = sys.argv[1]
s = open(p).read()
open(p, "w").write(s.replace("Fake description", "Faux description"))
PY3
expect_registry_violation "registry POM checked like any other file" "$pom_path: sha256"
cp "$work/saved" "$reg_repo/$pom_path"

# Every file answered with a 302 to its real path: the check follows it and compares the final
# bytes, both when they match and when they differ (a saved redirect body would match neither).
before="$(requests /es/)"
if expect_registry_ok "registry redirects" /redirect; then
  if (($(requests /redirect/) != reg_files || $(requests /es/) - before != reg_files)); then
    fail "registry redirects: expected $reg_files redirects and $reg_files followed downloads"
  else
    echo "ok: registry redirects are followed"
  fi
fi
cp "$reg_repo/$jar_path" "$work/saved"
echo "tampered" >>"$reg_repo/$jar_path"
expect_registry_violation "registry redirect target differs" \
  "$jar_path: size $(wc -c <"$reg_repo/$jar_path" | tr -d ' ') != manifest" /redirect
cp "$work/saved" "$reg_repo/$jar_path"

# Every file 404s twice, then appears (post-publish visibility): retried, then passes.
if expect_registry_ok "registry files appear after 404s" /late2; then
  if (($(requests /late2/) != 3 * reg_files)); then
    fail "registry files appear after 404s: expected $((3 * reg_files)) requests, got $(requests /late2/)"
  else
    echo "ok: registry files appear after 404s"
  fi
fi

# A file that differs is not retried.
cp "$reg_repo/$jar_path" "$work/saved"
echo "tampered" >>"$reg_repo/$jar_path"
before="$(requests "/$jar_path")"
expect_registry_violation "registry mismatch is not retried" "$jar_path: size"
if (($(requests "/$jar_path") - before != 1)); then
  fail "registry mismatch is not retried: $(($(requests "/$jar_path") - before)) requests"
fi
cp "$work/saved" "$reg_repo/$jar_path"

if ((failures > 0)); then
  echo "$failures release-tools case(s) failed" >&2
  exit 1
fi
echo "release-tools self-test passed"
