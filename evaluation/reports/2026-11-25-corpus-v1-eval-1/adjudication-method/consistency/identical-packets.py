"""Group the packets whose content is identical after their `# case-NNNN` heading and report any
group whose decisions differ. Usage: python3 -I identical-packets.py <report dir>. Exit 1 when a
group of identical packets carries more than one decision."""

import json
import pathlib
import sys
from collections import defaultdict

root = pathlib.Path(sys.argv[1])
groups = defaultdict(list)
for packet in sorted((root / "packets").glob("case-*.md")):
    body = packet.read_text(encoding="utf-8").split("\n", 1)[1]
    groups[body].append(packet.stem)

shared = [ids for ids in groups.values() if len(ids) > 1]
inconsistent = []
for ids in shared:
    decisions = {
        case: json.loads((root / "adjudication" / f"{case}.json").read_text(encoding="utf-8"))[
            "decision"
        ]
        for case in ids
    }
    if len(set(decisions.values())) > 1:
        inconsistent.append(decisions)

print(f"packets: {sum(len(ids) for ids in groups.values())}")
print(f"groups of identical packets: {len(shared)} ({sum(len(ids) for ids in shared)} packets)")
print(f"groups with differing decisions: {len(inconsistent)}")
for decisions in inconsistent:
    print("  " + ", ".join(f"{case}={decision}" for case, decision in sorted(decisions.items())))
sys.exit(1 if inconsistent else 0)
