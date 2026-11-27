"""Stages C and D bookkeeping and the decision files of the adjudication (R-439).

Usage: python3 -I compare.py <command> <work> ...
  check-a <work> <blind>         Stage A's accepted decisions as <work>/check-a/{packets,adjudication}/
                                 for the identical-packet consistency check.
  compare <work>                 Stage C: compare Stage A (<work>/adj/<batch>.json) with Stage B
                                 (<work>/conf/<batch>.json) per case; writes <work>/comparison.json and
                                 <work>/disagreements.txt (one case id per line).
  stage <work> <case> <dir>      Stage D input: <dir>/judgements.json holding only that case's two judgements.
  assemble <work> <label> <blind> The decision files, <work>/final/adjudication/<caseId>.json, with
                                 <work>/final/packets/ for the consistency check.

Every command reads the batches from <work>/batches.txt only."""

import json
import pathlib
import shutil
import sys

RESOLVED = " (resolved disagreement)"


def batches(work):
    for line in (work / "batches.txt").read_text(encoding="utf-8").splitlines():
        name, *cases = line.split()
        yield name, cases


def decisions(path):
    doc = json.loads(path.read_text(encoding="utf-8"))
    return {d["caseId"]: {"decision": d["decision"], "reason": d["reason"]} for d in doc["decisions"]}


def write_json(path, value):
    path.write_text(json.dumps(value, indent=4, ensure_ascii=False) + "\n", encoding="utf-8")


def copy_packets(blind, dest, cases):
    dest.mkdir(parents=True)
    for case in cases:
        shutil.copyfile(blind / "packets" / f"{case}.md", dest / f"{case}.md")


def check_a(work, blind):
    root = work / "check-a"
    (root / "adjudication").mkdir(parents=True)
    every = []
    for name, cases in batches(work):
        a = decisions(work / "adj" / f"{name}.json")
        for case in cases:
            write_json(root / "adjudication" / f"{case}.json", {"caseId": case, **a[case]})
            every.append(case)
    copy_packets(blind, root / "packets", every)


def compare(work):
    table = {}
    for name, cases in batches(work):
        a = decisions(work / "adj" / f"{name}.json")
        b = decisions(work / "conf" / f"{name}.json")
        for case in cases:
            table[case] = {"batch": name, "a": a[case], "b": b[case], "agree": a[case]["decision"] == b[case]["decision"]}
    write_json(work / "comparison.json", table)
    disagree = [case for case, row in table.items() if not row["agree"]]
    (work / "disagreements.txt").write_text("".join(f"{c}\n" for c in disagree), encoding="utf-8")
    print(f"compared {len(table)} cases: {len(table) - len(disagree)} agree, {len(disagree)} disagree")


def stage(work, case, dest):
    row = json.loads((work / "comparison.json").read_text(encoding="utf-8"))[case]
    dest.mkdir(parents=True)
    write_json(dest / "judgements.json", {"caseId": case, "judgements": [{"judgement": 1, **row["a"]}, {"judgement": 2, **row["b"]}]})


def assemble(work, label, blind):
    table = json.loads((work / "comparison.json").read_text(encoding="utf-8"))
    out = work / "final" / "adjudication"
    out.mkdir(parents=True)
    every = []
    for name, cases in batches(work):
        for case in cases:
            row = table[case]
            if row["agree"]:
                final, confirmed = row["a"], label
            else:
                final, confirmed = decisions(work / "res" / f"{case}.json")[case], label + RESOLVED
            write_json(out / f"{case}.json", {"caseId": case, "decision": final["decision"], "reason": final["reason"], "adjudicator": label, "confirmedBy": confirmed})
            every.append(case)
    copy_packets(blind, work / "final" / "packets", every)
    print(f"assembled {len(every)} decision files")


def main(argv):
    command, work = argv[1], pathlib.Path(argv[2])
    if command == "check-a":
        check_a(work, pathlib.Path(argv[3]))
    elif command == "compare":
        compare(work)
    elif command == "stage":
        stage(work, argv[3], pathlib.Path(argv[4]))
    elif command == "assemble":
        assemble(work, argv[3], pathlib.Path(argv[4]))
    else:
        raise SystemExit(f"unknown command {command}")


if __name__ == "__main__":
    main(sys.argv)
