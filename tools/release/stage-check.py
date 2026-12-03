#!/usr/bin/env python3
"""Checks a local staging Maven repository against the expected publication inventory.

Usage: stage-check.py <repo> <version> <inventory.json>

Exits 0 when the repository holds exactly the inventory's publications, or prints one line per
violation and exits 1. Checks:
- every file the inventory names exists (root publication and every target publication);
- each root `.module` names exactly the inventory's targets through its `available-at` variants;
- every `available-at.url` and `files[].url` in every `.module` resolves to an existing file;
- every POM has a name, description, url, an `Apache-2.0` licence and an scm url;
- every version directory equals <version>;
- no module outside the inventory is present (pizco-model-llama, pizco-interop-apple, evaluation).
"""

import json
import os
import sys
import xml.etree.ElementTree as ET

POM_NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def main(repo, version, inventory_path):
    with open(inventory_path) as f:
        inventory = json.load(f)
    group = inventory["group"]
    group_dir = os.path.join(repo, *group.split("."))
    violations = []

    def rel(path):
        return os.path.relpath(path, repo)

    allowed = set()
    for module in inventory["modules"]:
        a = module["artifactId"]
        allowed.add(a)
        root_dir = os.path.join(group_dir, a, version)
        for pattern in module["root"]:
            path = os.path.join(root_dir, pattern.format(a=a, v=version))
            if not os.path.isfile(path):
                violations.append(f"{a}: missing file {rel(path)}")

        expected = {t["suffix"] for t in module["targets"]}
        for t in module["targets"]:
            ta = f"{a}-{t['suffix']}"
            allowed.add(ta)
            names = [
                f"{ta}-{version}.module",
                f"{ta}-{version}.pom",
                f"{ta}-{version}.{t['artifact']}",
                f"{ta}-{version}-sources.jar",
            ] + [p.format(a=ta, v=version) for p in t.get("extra", [])]
            for n in names:
                path = os.path.join(group_dir, ta, version, n)
                if not os.path.isfile(path):
                    violations.append(f"{a}: missing file {rel(path)}")

        root_module = os.path.join(root_dir, f"{a}-{version}.module")
        if os.path.isfile(root_module):
            named = set()
            for variant in load_module(root_module, violations, rel)["variants"]:
                target = variant.get("available-at", {}).get("module")
                if target is None:
                    continue
                if target.startswith(a + "-"):
                    named.add(target[len(a) + 1 :])
                else:
                    violations.append(f"{a}: variant {variant.get('name')} points at module {target}")
            for t in sorted(expected - named):
                violations.append(f"{a}: missing target {t}")
            for t in sorted(named - expected):
                violations.append(f"{a}: unexpected target {t}")

    for dirpath, dirnames, filenames in os.walk(repo):
        dirnames.sort()
        for n in sorted(filenames):
            path = os.path.join(dirpath, n)
            if os.path.commonpath([path, group_dir]) != group_dir:
                violations.append(f"unexpected file outside {group}: {rel(path)}")
            elif n.endswith(".module"):
                check_urls(path, violations, rel)
            elif n.endswith(".pom"):
                check_pom(path, violations, rel)

    if os.path.isdir(group_dir):
        for artifact in sorted(os.listdir(group_dir)):
            artifact_dir = os.path.join(group_dir, artifact)
            if not os.path.isdir(artifact_dir):
                violations.append(f"unexpected file {rel(artifact_dir)}")
                continue
            if artifact not in allowed:
                violations.append(f"unexpected module {artifact}")
            for entry in sorted(os.listdir(artifact_dir)):
                if os.path.isdir(os.path.join(artifact_dir, entry)) and entry != version:
                    violations.append(
                        f"version directory {rel(os.path.join(artifact_dir, entry))} is not {version}"
                    )
    else:
        violations.append(f"missing group directory {rel(group_dir)}")

    for v in violations:
        print(v)
    return 1 if violations else 0


def load_module(path, violations, rel):
    try:
        with open(path) as f:
            return json.load(f)
    except (OSError, ValueError) as e:
        violations.append(f"{rel(path)}: unreadable module metadata ({e})")
        return {"variants": []}


def check_urls(path, violations, rel):
    base = os.path.dirname(path)
    for variant in load_module(path, violations, rel).get("variants", []):
        urls = [f.get("url") for f in variant.get("files", [])]
        if "available-at" in variant:
            urls.append(variant["available-at"].get("url"))
        for url in urls:
            if not url or not os.path.isfile(os.path.normpath(os.path.join(base, url))):
                violations.append(
                    f"{rel(path)}: variant {variant.get('name')} references missing {url}"
                )


def check_pom(path, violations, rel):
    try:
        root = ET.parse(path).getroot()
    except (OSError, ET.ParseError) as e:
        violations.append(f"{rel(path)}: unreadable POM ({e})")
        return

    def text(xpath):
        node = root.find(xpath, POM_NS)
        return (node.text or "").strip() if node is not None else ""

    for field in ("name", "description", "url"):
        if not text(f"m:{field}"):
            violations.append(f"{rel(path)}: no {field}")
    licences = [(n.text or "").strip() for n in root.findall("m:licenses/m:license/m:name", POM_NS)]
    if "Apache-2.0" not in licences:
        violations.append(f"{rel(path)}: no Apache-2.0 licence")
    if not text("m:scm/m:url"):
        violations.append(f"{rel(path)}: no scm url")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        print("usage: stage-check.py <repo> <version> <inventory.json>", file=sys.stderr)
        sys.exit(2)
    sys.exit(main(*sys.argv[1:]))
