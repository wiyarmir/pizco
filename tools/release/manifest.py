#!/usr/bin/env python3
"""Writes the release manifest of a staging Maven repository to stdout (P-2).

Usage: manifest.py <repo> <version> <tag> <commit> > release-manifest.json

Lists every immutable publication payload (module metadata, POMs, binary artifacts, sources jars and
any other published file) with its SHA-256 and size, paths relative to <repo>, sorted. Excludes
exactly Maven's mutable `maven-metadata.xml` (and its sidecars) and the checksum sidecars
`*.md5`, `*.sha1`, `*.sha256`, `*.sha512`.
"""

import hashlib
import json
import os
import sys

GROUP = "es.wiyarmir.pizco"
SIDECARS = (".md5", ".sha1", ".sha256", ".sha512")


def main(repo, version, tag, commit):
    files = []
    for dirpath, _, filenames in os.walk(repo):
        for n in filenames:
            if n.startswith("maven-metadata.xml") or n.endswith(SIDECARS):
                continue
            path = os.path.join(dirpath, n)
            digest = hashlib.sha256()
            with open(path, "rb") as f:
                for chunk in iter(lambda: f.read(1 << 20), b""):
                    digest.update(chunk)
            files.append(
                {
                    "path": os.path.relpath(path, repo).replace(os.sep, "/"),
                    "sha256": digest.hexdigest(),
                    "size": os.path.getsize(path),
                }
            )
    files.sort(key=lambda f: f["path"])
    manifest = {"group": GROUP, "version": version, "tag": tag, "commit": commit, "files": files}
    json.dump(manifest, sys.stdout, indent=2)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 5:
        print("usage: manifest.py <repo> <version> <tag> <commit>", file=sys.stderr)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
