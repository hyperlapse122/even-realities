import json
import tempfile
import unittest
from pathlib import Path

from catalog import Catalog, PARITY
from history import collect
from report import Report

ACTION = "action-devices-start-scan"


class MountedHistoryTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.catalog = Catalog()

    def run_record(self, run_id, *, recorded, completed):
        root = self.root / run_id
        root.mkdir()
        report = Report(
            root / "report.json", scenario={"id": "action-matrix", "name": "Native action matrix (rn)"},
            steps=[{"id": ACTION, "op": "tap"}], repro="saved report",
            matrix={"platform": "android", "run_id": run_id, "device": "example", "only": ACTION},
        )
        events = []
        if recorded:
            (root / "after.png").write_bytes((PARITY / "gallery-pick.png").read_bytes())
            events.append(dict(action=ACTION, target=ACTION, op="tap", ok=True))
            report.record(ACTION, "passed", None, {
                "plan": "pass", "markerSeq": 10, "evidence": ["bridge scan_start at event seq 11"],
                "attachment": "after.png",
            })
        if completed:
            report.finish()
        path = root / "interactions.jsonl"
        path.write_text("".join(json.dumps(e) + "\n" for e in events), encoding="utf-8")
        return {"report": f"{run_id}/report.json", "run_id": run_id, "device": "example",
                "process_code": (0 if recorded else 3) if completed else None,
                "log": path.name, "actions": [ACTION]}

    def test_latest_incomplete_attempt_does_not_fall_back_to_previous_pass(self):
        older = self.run_record("first", recorded=True, completed=True)
        later = self.run_record("second", recorded=False, completed=True)
        result = collect(self.catalog, {"runs": [older, later]}, self.root)
        attempts = next(row["attempts"] for row in result["actions"] if row["id"] == ACTION)
        self.assertEqual([a["outcome"] for a in attempts], ["passed", "not_run"])
        self.assertEqual(attempts[0]["screenshot"], "first/after.png")
        self.assertIsNone(attempts[1]["screenshot"])
        self.assertEqual(result["counts"]["outcome"], {"not_run": 1})
        self.assertEqual(len(result["missing"]), 153)
        self.assertFalse(result["complete"])

    def test_unfinished_run_with_a_passed_step_counts_as_unconfirmed(self):
        run = self.run_record("first", recorded=True, completed=False)
        result = collect(self.catalog, {"runs": [run]}, self.root)
        self.assertEqual(result["counts"]["outcome"], {"unconfirmed": 1})
        self.assertFalse(result["complete"])

    def test_same_report_cannot_count_twice(self):
        run = self.run_record("first", recorded=True, completed=True)
        with self.assertRaisesRegex(ValueError, "Duplicate mounted run"):
            collect(self.catalog, {"runs": [run, run]}, self.root)


if __name__ == "__main__":
    unittest.main()
