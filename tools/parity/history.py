"""Collect mounted Android action attempts from explicitly identified saved runs."""

import csv
import sys
from collections import Counter
from pathlib import PurePosixPath

from catalog import read_json, require
from report import artifact, validate_report

FIELDS = ("interaction", "outcome", "plan", "detail", "before", "screenshot", "report")


def collect(catalog, manifest, root, *, touch_only=False):
    runs = manifest["runs"]
    require(isinstance(runs, list) and runs, "Mounted history needs at least one saved run")
    history = {action: [] for action in catalog.entries}
    seen, report_paths = set(), set()
    for run in runs:
        run_id, device = run["run_id"], run["device"]
        path = artifact(root, run["report"])
        key = (run_id, device)
        require(key not in seen and path not in report_paths, f"Duplicate mounted run {key!r}")
        seen.add(key)
        report_paths.add(path)
        report = read_json(path)
        result = validate_report(catalog, report, path.parent, platform="android",
                                 run_id=run_id, device=device, actions=run.get("actions", []),
                                 process_code=run["process_code"], mounted_log=run["log"])
        prefix = PurePosixPath(run["report"]).parent
        entries = report["matrix"]["entries"]
        for step in report["steps"]:
            action = step["id"]
            evidence = entries.get(action, {})
            interaction = "not_run"
            if step["outcome"] != "not_run":
                interaction = "expect" if step["op"] == "expect" else result["interactions"].get(action, "blocked")
            outcome = step["outcome"]
            if outcome == "passed" and (run["process_code"] is None or result["verdict"] in (None, "could_not_run")):
                outcome = "unconfirmed"
            before = f"device/before-{action}.png"
            screenshot = evidence.get("attachment")
            history[action].append({
                "interaction": interaction, "outcome": outcome, "plan": evidence.get("plan"),
                "detail": step["detail"],
                "before": str(prefix / before) if interaction == "touch" and outcome == "passed" else None,
                "screenshot": str(prefix / screenshot) if screenshot is not None else None, "report": run["report"],
                "run_id": run_id, "device": device, "evidence": evidence.get("evidence", []),
            })
    latest = [attempts[-1] for attempts in history.values() if attempts]
    disallowed_taps = [action for action, attempts in history.items()
                       if touch_only and attempts and attempts[-1]["interaction"] == "tap"]
    complete = (len(latest) == len(history) and not disallowed_taps
                and all(result["outcome"] == "passed" for result in latest))
    return {
        "actions": [{"id": action, "attempts": attempts} for action, attempts in history.items()],
        "counts": {field: dict(Counter(row[field] for row in latest if row[field] is not None))
                   for field in ("interaction", "outcome", "plan")},
        "missing": [action for action, attempts in history.items() if not attempts],
        "missing_touch_receipts": disallowed_taps,
        "complete": complete,
    }


def write_tsv(history):
    table = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n", quoting=csv.QUOTE_NONE, quotechar=None)
    table.writerow(("action", *FIELDS))
    for row in history["actions"]:
        latest = row["attempts"][-1] if row["attempts"] else {}
        cells = [str(latest.get(key) or "").replace("\t", " ").replace("\n", " ").replace("\r", " ")
                 for key in FIELDS]
        table.writerow([row["id"], *cells])
