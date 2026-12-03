#!/usr/bin/env python3
"""Checks that a consumer build resolved Pizco only from the published release (P-4).

Usage: verify-provenance.py --manifest <release-manifest.json> --gradle-home <home>
                            --version <version> --require <module>...

Walks the consumer run's isolated Gradle user home, where Gradle keeps every downloaded file as
`caches/modules-2/files-2.1/<group>/<module>/<version>/<sha1>/<file>`, and requires:
- every file under the group to have a manifest entry at `<group path>/<module>/<version>/<path>`
  with an equal SHA-256, where <path> is the file's repository name. Gradle names a cached file
  after its module metadata's `files[].name`, which need not be the repository file name
  `files[].url` (an Android AAR is cached as `pizco-core.aar` and published as
  `pizco-core-android-<version>.aar`; R-479). So a cached <file> that the `.module` of the same
  <module>/<version> lists as a `files[].name` resolves through that entry's `url` (a bare file
  name in the same directory); any other cached file resolves to its own name. Only a cached
  `.module` whose own bytes match its manifest entry is read for that mapping;
- every version directory to equal <version>;
- every --require module to have at least one cached file.

Exits 0 and prints `provenance: ok` with the modules it verified, or prints one line per violation
and exits 1.
"""

import argparse
import hashlib
import json
import os
import sys


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def published_names(version_dir, module, version, prefix, entries):
    """Maps each `files[].name` to its `files[].url` set, read from the `.module` files of
    <module>/<version> cached under version_dir whose bytes match their manifest entry at
    <prefix>/<module>-<version>.module. Only bare file names count as urls: a mapping never leaves
    the module's own repository directory."""
    names = {}
    module_file = f"{module}-{version}.module"
    expected = entries.get(f"{prefix}/{module_file}")
    if expected is None:
        return names
    for dirpath, _, filenames in os.walk(version_dir):
        for name in filenames:
            if name != module_file:
                continue
            path = os.path.join(dirpath, name)
            if sha256(path) != expected:
                continue
            with open(path) as f:
                metadata = json.load(f)
            for variant in metadata.get("variants", []):
                for file in variant.get("files", []):
                    url = file.get("url", "")
                    if url and "/" not in url and url not in (".", ".."):
                        names.setdefault(file.get("name"), set()).add(url)
    return names


def main(argv):
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", required=True)
    parser.add_argument("--gradle-home", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--require", nargs="+", default=[])
    args = parser.parse_args(argv)

    with open(args.manifest) as f:
        manifest = json.load(f)
    group = manifest["group"]
    group_path = group.replace(".", "/")
    entries = {e["path"]: e["sha256"] for e in manifest["files"]}

    violations = []
    if manifest.get("version") != args.version:
        violations.append(f"manifest version {manifest.get('version')} != {args.version}")

    cache = os.path.join(args.gradle_home, "caches", "modules-2", "files-2.1", group)
    found = {}
    if os.path.isdir(cache):
        for module in sorted(os.listdir(cache)):
            module_dir = os.path.join(cache, module)
            if not os.path.isdir(module_dir):
                continue
            for version in sorted(os.listdir(module_dir)):
                if version != args.version:
                    violations.append(f"{module}: version directory {version} != {args.version}")
                version_dir = os.path.join(module_dir, version)
                prefix = f"{group_path}/{module}/{version}"
                published = published_names(version_dir, module, version, prefix, entries)
                for dirpath, _, filenames in os.walk(version_dir):
                    for name in sorted(filenames):
                        path = os.path.join(dirpath, name)
                        rel = f"{module}/{version}/{name}"
                        urls = sorted(published.get(name, {name}))
                        listed = [(u, entries[f"{prefix}/{u}"]) for u in urls
                                  if f"{prefix}/{u}" in entries]
                        if not listed:
                            violations.append(f"{rel}: not in the manifest")
                            continue
                        actual = sha256(path)
                        match = [u for u, expected in listed if expected == actual]
                        if not match:
                            for u, expected in listed:
                                label = rel if u == name else f"{rel} ({u})"
                                violations.append(
                                    f"{label}: sha256 {actual} != manifest {expected}")
                            continue
                        found.setdefault(module, []).append(
                            name if match[0] == name else f"{name} ({match[0]})")

    for module in args.require:
        if module not in found:
            violations.append(f"{module}: required module absent")

    if violations:
        for v in violations:
            print(v)
        return 1
    total = sum(len(names) for names in found.values())
    print(f"provenance: ok, {total} files match the manifest for {args.version}")
    for module in sorted(found):
        print(f"  {module}: {', '.join(sorted(found[module]))}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
