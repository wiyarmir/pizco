#!/usr/bin/env python3
"""Summarises one performance run's records (P-14), for either platform but never both at once.

    python3 examples/perf/perf_summary.py <dir>

Reads every `<dir>/records/*.json` (one record per fresh-process invocation, written by the device
harness and pulled by perf.sh) and writes `<dir>/summary.json`:

    {"platform": "android",
     "cases": {"<case>": {"warmUp": {"repeat": 0, "pid": …, "metrics": {…}, "labels": {…}},
                          "measured": 10, "cancelled": <n>, "pids": [...],
                          "metrics": {"<key>": {"n", "median", "p90", "min", "max"}}}}}

- The warm-up is reported apart, under `warmUp`, and never enters an aggregate.
- `median` is the middle value (the mean of the two middle values for an even n); `p90` is the
  nearest-rank 90th percentile, the value at rank ceil(0.9 * n) of the sorted values.
- A record labelled `cancelled: "true"` is excluded from every decode aggregate (a metric whose key
  starts with `decode`); it still counts toward every other metric and toward the invocation count.
- Exits 1, naming what is wrong and writing no summary.json, unless every case has exactly one warm-up and exactly ten measured
  records, the eleven records of each case carry eleven distinct pids (each is a fresh process), and
  every record names the same platform. Metrics are never combined across platforms.
"""

import glob
import json
import math
import os
import sys

MEASURED = 10


def median(values):
    ordered = sorted(values)
    middle = len(ordered) // 2
    if len(ordered) % 2:
        return ordered[middle]
    return (ordered[middle - 1] + ordered[middle]) / 2


def p90(values):
    ordered = sorted(values)
    return ordered[max(0, math.ceil(0.9 * len(ordered)) - 1)]


def aggregate(values):
    return {
        "n": len(values),
        "median": float(median(values)),
        "p90": float(p90(values)),
        "min": float(min(values)),
        "max": float(max(values)),
    }


def is_cancelled(record):
    return record.get("labels", {}).get("cancelled") == "true"


def summarise(directory):
    paths = sorted(glob.glob(os.path.join(directory, "records", "*.json")))
    errors = []
    if not paths:
        return None, [f"no records under {os.path.join(directory, 'records')}"]

    records = []
    for path in paths:
        try:
            records.append(json.load(open(path)))
        except (OSError, ValueError) as error:
            errors.append(f"{os.path.basename(path)}: unreadable record: {error}")

    platforms = sorted({record.get("platform") for record in records}, key=str)
    if len(platforms) != 1:
        errors.append(f"records from more than one platform {platforms}: never combined")

    cases = {}
    for record in records:
        cases.setdefault(record.get("case"), []).append(record)

    out = {}
    for case in sorted(cases, key=str):
        items = cases[case]
        warm = [r for r in items if r.get("warmUp") is True]
        measured = sorted((r for r in items if r.get("warmUp") is False), key=lambda r: r["repeat"])
        if len(warm) != 1:
            errors.append(f"{case}: {len(warm)} warm-up records, expected exactly 1")
        if len(measured) != MEASURED:
            errors.append(f"{case}: {len(measured)} measured records, expected exactly {MEASURED}")
        pids = [r.get("pid") for r in items]
        if len(set(pids)) != len(pids):
            repeated = sorted({p for p in pids if pids.count(p) > 1}, key=str)
            errors.append(
                f"{case}: pid {repeated} appears in more than one record; each record must come "
                "from its own fresh process"
            )

        metrics = {}
        keys = sorted({key for r in measured for key in r.get("metrics", {})})
        for key in keys:
            source = measured
            if key.startswith("decode"):
                source = [r for r in measured if not is_cancelled(r)]
            values = [r["metrics"][key] for r in source if r.get("metrics", {}).get(key) is not None]
            if values:
                metrics[key] = aggregate(values)

        out[case] = {
            "warmUp": (
                {key: warm[0].get(key) for key in ("repeat", "pid", "metrics", "labels")}
                if warm
                else None
            ),
            "measured": len(measured),
            "cancelled": sum(1 for r in measured if is_cancelled(r)),
            "pids": pids,
            "metrics": metrics,
        }

    return {"platform": platforms[0] if len(platforms) == 1 else None, "cases": out}, errors


def main(argv):
    if len(argv) != 2:
        print(f"usage: {os.path.basename(argv[0])} <run directory>", file=sys.stderr)
        return 2
    summary, errors = summarise(argv[1])
    # An incomplete run gets no summary.json: a file of that name is always a complete run's.
    for error in errors:
        print(f"perf_summary: {error}", file=sys.stderr)
    if errors:
        return 1
    with open(os.path.join(argv[1], "summary.json"), "w") as handle:
        json.dump(summary, handle, indent=2, sort_keys=True)
        handle.write("\n")
    for case, figures in summary["cases"].items():
        print(f"{case}: {figures['measured']} measured, {figures['cancelled']} cancelled")
        for key, value in figures["metrics"].items():
            print(
                f"  {key}: n={value['n']} median={value['median']} p90={value['p90']} "
                f"min={value['min']} max={value['max']}"
            )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
