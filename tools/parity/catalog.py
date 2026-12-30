"""Read the original plans and the native parity inventory."""

import csv
import json
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PARITY = ROOT / "docs/migration/parity"
PLATFORMS = ("android", "ios", "node")
PLAN_OUTCOMES = ("pass", "unsupported_by_emulator", "unavailable_on_platform")
NATIVE_STATUSES = ("ui-wired", "exercised", "partial", "platform-limited")
RAW_KEYS = {"g2", "r1", "raw", "bridge", "scanStopped", "state", "drew", "restarted", "quiet"}
NATIVE_COLUMNS = (
    "action", "screen", "original_android", "original_ios",
    "native_android", "native_ios", "ios_observation",
)
RAW_PREFIXES = ("wire_in ", "bridge ", "snapshot ", "lens frame ", "no wire_in ",
                "g2 firmware restart ", "r1 firmware restart ")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_json(path):
    return decode_json(path.read_text(encoding="utf-8"), path)


def decode_json(data, source):
    def unique_object(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, f"{source} has duplicate JSON key {key!r}")
            result[key] = value
        return result

    def invalid_number(value):
        raise ValueError(f"{source} has invalid JSON number {value}")

    return json.loads(data, object_pairs_hook=unique_object, parse_constant=invalid_number)


def table(path, columns):
    with path.open(encoding="utf-8", newline="") as source:
        rows = csv.DictReader(source, delimiter="\t", quoting=csv.QUOTE_NONE)
        require(rows.fieldnames == list(columns), f"{path} has an unexpected header")
        for row in rows:
            require(None not in row and all(row.values()), f"{path}:{rows.line_num} has missing or extra cells")
            yield row


def index_by(rows, field, source):
    require(isinstance(rows, list), f"{source} must be an array")
    result = {}
    for row in rows:
        require(isinstance(row, dict), f"{source} entries must be objects")
        key = row.get(field)
        require(isinstance(key, str) and key.strip(), f"{source} has a missing {field}")
        require(key not in result, f"{source} has duplicate {field} {key!r}")
        result[key] = row
    return result


def same_actions(expected, actual, label):
    missing = sorted(set(expected) - set(actual))
    unknown = sorted(set(actual) - set(expected))
    require(not (missing or unknown), f"{label} has missing actions {missing} and unknown actions {unknown}")


def plan_for(entry, platform, filtered=False):
    override = entry.get(platform, {})
    selection = {**entry.get("whenFiltered", {}), **override.get("whenFiltered", {})} if filtered else {}
    plan = {**entry, **override}
    plan["expect"] = selection.get("expect", plan.get("expect", []))
    plan["tap"] = plan.get("tap") is not False
    plan.setdefault("outcome", "pass")
    plan.setdefault("timeoutMs", 8000)
    return plan


def validate_plan(plan, label):
    outcome = plan["outcome"]
    expects = plan["expect"]
    require(outcome in PLAN_OUTCOMES, f"{label} has unknown outcome {outcome!r}")
    require(isinstance(expects, list) and expects, f"{label} has no expectations")
    for expect in expects:
        require(isinstance(expect, dict) and len(expect.keys() & (RAW_KEYS | {"ui"})) == 1,
                f"{label} has an invalid expectation {expect!r}")
    raw = any(e.keys() & RAW_KEYS for e in expects)
    ui = any("ui" in e for e in expects)
    if outcome == "pass":
        require(raw, f"{label} needs a raw expectation")
    else:
        require(ui, f"{label} must check the reason shown in the UI")
    if outcome != "pass" or "rejects" in plan or any(e.get("quiet") for e in expects):
        reason = plan.get("reason")
        require(isinstance(reason, str) and reason.strip(), f"{label} needs a reason")
    timeout = plan["timeoutMs"]
    require(type(timeout) is int and timeout > 0, f"{label} needs a positive timeoutMs")


class Catalog:
    def __init__(self, actions=PARITY / "actions.json", native=PARITY / "native.tsv",
                 expectations=PARITY / "expectations.json"):
        registry = read_json(actions)["actions"]
        ids = index_by(registry, "id", actions)
        self.test_ids = index_by(registry, "testID", actions)
        require(ids, f"{actions} has no actions")
        self.native = index_by(list(table(native, NATIVE_COLUMNS)), "action", native)
        same_actions(ids, self.native, native)
        spec = read_json(expectations)
        # The SDK keeps each lens link alive on its own. The original list names only app heartbeats.
        self.heartbeats = [*spec["HEARTBEATS"], {"g2": 128, "command": 14, "field": 13, "why": "lens link heartbeat"}]
        self.entries = index_by(spec["entries"], "action", expectations)
        same_actions(self.test_ids, self.entries, expectations)
        for test_id, entry in self.entries.items():
            action = self.test_ids[test_id]
            native_row = self.native[action["id"]]
            require(native_row["screen"].startswith("/"), f"{action['id']} has an invalid native screen")
            for platform in PLATFORMS:
                base = plan_for(entry, platform)
                validate_plan(base, f"{test_id} ({platform})")
                validate_plan(plan_for(entry, platform, True), f"{test_id} ({platform}, filtered)")
                if platform == "node":
                    continue
                require(native_row[f"original_{platform}"] == base["outcome"],
                        f"{test_id} has a different original {platform} outcome in {native}")
                require(native_row[f"native_{platform}"] in NATIVE_STATUSES,
                        f"{test_id} has an unknown native {platform} status")

    def selected(self, action_ids):
        if not action_ids:
            return list(self.entries)
        require(len(action_ids) == len(set(action_ids)), "Select each test ID once")
        unknown = set(action_ids) - self.entries.keys()
        require(not unknown, f"Unknown test IDs {sorted(unknown)}")
        return [test_id for test_id in self.entries if test_id in action_ids]

    def counts(self):
        return {field: dict(Counter(row[field] for row in self.native.values()))
                for field in NATIVE_COLUMNS[2:6]}

    def historical(self, platform, path):
        columns = ("action", "platform", "result", "evidence")
        rows = index_by(list(table(path, columns)), "action", path)
        same_actions(self.entries, rows, path)
        for test_id, row in rows.items():
            native_row = self.native[self.test_ids[test_id]["id"]]
            require(row["platform"] == platform, f"{test_id} has the wrong platform in {path}")
            require(row["result"] == native_row[f"original_{platform}"],
                    f"{test_id} has a different historical outcome in {path}")
            check_pointers(row["result"], row["evidence"].split(" | "), test_id)
        return dict(Counter(row["result"] for row in rows.values()))


def check_pointers(outcome, pointers, label):
    require(isinstance(pointers, list) and all(isinstance(p, str) and p.strip() for p in pointers),
            f"{label} needs a list of evidence pointers")
    prefixes = RAW_PREFIXES if outcome == "pass" else ("ui ",)
    require(any(p.startswith(prefixes) and p.strip() not in {prefix.strip() for prefix in prefixes}
                for p in pointers),
            f"{label} needs {'raw' if outcome == 'pass' else 'UI'} evidence")
