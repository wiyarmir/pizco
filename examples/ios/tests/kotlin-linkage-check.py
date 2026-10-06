#!/usr/bin/env python3
"""Require one Kotlin runtime owner across an app, its frameworks and hosted tests."""
import pathlib
import subprocess
import sys

app = pathlib.Path(sys.argv[1])
if not app.is_dir():
    sys.exit(f"missing app bundle: {app}")
owners = []
for binary in app.rglob("*"):
    if not binary.is_file() or binary.suffix not in ("", ".dylib"):
        continue
    symbols = subprocess.run(
        ["xcrun", "nm", "-gU", str(binary)], capture_output=True, text=True
    ).stdout
    if any(line.split()[-1:] == ["_OBJC_CLASS_$_PizcoSessionHandle"] for line in symbols.splitlines()):
        owners.append(str(binary.relative_to(app)))
if len(owners) != 1:
    sys.exit(f"expected one Kotlin runtime owner, found {len(owners)}: {owners}")
print(f"single Kotlin runtime owner: {owners[0]}")
