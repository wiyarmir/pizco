#!/usr/bin/env python3
"""Checks that a consumer build resolved Pizco only from the published release (P-4).

Usage: verify-provenance.py --manifest <release-manifest.json> --gradle-home <home>
                            --version <version> --require <module>...

Walks the consumer run's isolated Gradle user home, where Gradle keeps every downloaded file as
`caches/modules-2/files-2.1/<group>/<module>/<version>/<sha1>/<file>`, and requires:
- every file under the group to have a manifest entry at `<group path>/<module>/<version>/<file>`
  with an equal SHA-256;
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
                for dirpath, _, filenames in os.walk(version_dir):
                    for name in sorted(filenames):
                        path = os.path.join(dirpath, name)
                        rel = f"{module}/{version}/{name}"
                        expected = entries.get(f"{group_path}/{rel}")
                        if expected is None:
                            violations.append(f"{rel}: not in the manifest")
                            continue
                        actual = sha256(path)
                        if actual != expected:
                            violations.append(f"{rel}: sha256 {actual} != manifest {expected}")
                            continue
                        found.setdefault(module, []).append(name)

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
