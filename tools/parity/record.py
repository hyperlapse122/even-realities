"""Copy passed live runs into the public action ledger of their platform.

Keeps what was matched and where, and drops the words shown on screen. An action counts once its
newest run passed; a later failure takes it back.
"""

import argparse
import csv
import json
from pathlib import Path
import re
import subprocess
import sys

from catalog import Catalog, read_json, require

ROOT = Path(__file__).resolve().parents[2]
LEDGER = ROOT / "android/parity/actions.tsv"
EVIDENCE = {name: ROOT / f"docs/migration/evidence/{name}-live.json" for name in ("android", "ios")}


def public(line):
    """`ui name='words'` names the control only."""
    return re.sub(r"^(ui [\w./=-]+)=.*", r"\1", line, flags=re.S) if line.startswith("ui ") else line


def merge(known, reports, platform="android"):
    result = dict(known)
    for report in reports:
        matrix = report["matrix"]
        require(matrix["platform"] == platform, f"Only {platform} runs belong here")
        for step in report["steps"]:
            entry = matrix["entries"].get(step["id"], {})
            if step["outcome"] == "passed":
                result[step["id"]] = {"plan": entry["plan"], "run": matrix["run_id"],
                                      "evidence": [public(line) for line in entry["evidence"]]}
            elif step["outcome"] == "failed":
                result.pop(step["id"], None)
    return dict(sorted(result.items()))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("reports", type=Path, nargs="+", help="report.json files, oldest first")
    options = parser.parse_args()
    catalog = Catalog()
    reports = [read_json(p) for p in options.reports]
    platform = reports[0]["matrix"]["platform"]
    evidence = EVIDENCE[platform]
    passed = merge(read_json(evidence) if evidence.exists() else {}, reports, platform)
    evidence.write_text(json.dumps(passed, indent=1, ensure_ascii=False) + "\n")
    print(f"{len(passed)} of {len(catalog.entries)} actions passed on {platform}")
    if platform == "ios":
        subprocess.run([sys.executable, ROOT / "apple/action-coverage.py"], check=True)
        return
    by_id = {catalog.test_ids[name]["id"]: name for name in catalog.entries}
    with LEDGER.open(newline="") as source:
        table = list(csv.DictReader(source, delimiter="\t"))
    for row in table:
        name = by_id[row["source_action"]]
        if name in passed:
            outcome = passed[name]["plan"]
            row["android_status"] = "exercised"
            row["evidence"] = f"docs/migration/evidence/android-live.json {name}: native app, Pixel 9 emulator, real firmware"
            row["remaining_gap"] = "Physical glasses and ring unverified" if outcome == "pass" else \
                f"Same limit as the original matrix ({outcome}); physical glasses and ring unverified"
    with LEDGER.open("w", newline="") as target:
        writer = csv.DictWriter(target, table[0].keys(), delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(table)


if __name__ == "__main__":
    main()
