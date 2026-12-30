import csv
import json
import tempfile
import unittest
from pathlib import Path

from catalog import Catalog, PARITY, plan_for, read_json


class CatalogTest(unittest.TestCase):
    def setUp(self):
        self.catalog = Catalog()
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "input.json"

    def write(self, content):
        self.path.write_text(json.dumps(content), encoding="utf-8")

    def test_every_action_has_one_plan_with_raw_evidence_or_a_reason(self):
        self.assertEqual(len(self.catalog.entries), 154)
        self.assertEqual(set(self.catalog.entries), set(self.catalog.test_ids))
        bind = self.catalog.entries["action-console-ring-bind-to-glasses"]
        self.assertIsNot(bind.get("tap"), False)
        self.assertTrue(plan_for(bind, "android")["tap"])

    def test_historical_and_native_status_counts(self):
        counts = self.catalog.counts()
        self.assertEqual({k: v for k, v in counts.items() if k.startswith("original_")}, {
            "original_android": {"pass": 135, "unsupported_by_emulator": 18, "unavailable_on_platform": 1},
            "original_ios": {"pass": 132, "unsupported_by_emulator": 18, "unavailable_on_platform": 4},
        })
        # Native results change as individual actions are exercised. Verify every
        # count against the current rows and pin the shared device flows by ID.
        with (PARITY / "native.tsv").open(encoding="utf-8", newline="") as source:
            rows = list(csv.DictReader(source, delimiter="\t", quoting=csv.QUOTE_NONE))
        self.assertEqual(len(rows), 154)
        for platform in ("android", "ios"):
            historical = self.catalog.historical(platform, PARITY / platform / "full-matrix.tsv")
            self.assertEqual(historical, counts[f"original_{platform}"])
            field = f"native_{platform}"
            results = [row[field] for row in rows]
            self.assertEqual(counts[field], {value: results.count(value) for value in set(results)})
            for action in ("connect-g2", "connect-ring", "start-scan", "stop-scan"):
                self.assertEqual(self.catalog.native[f"action.devices.{action}"][field], "exercised")

    def test_ready_links_do_not_imply_successful_offline_pairing(self):
        pairing = self.catalog.native["action.devices.start-offline-pairing"]
        self.assertEqual(pairing["native_android"], "exercised")
        evidence = PARITY.parents[2] / "apple" / "evidence"
        self.assertIs(read_json(evidence / "fresh-offline-pairing.json")["linked"], True)
        self.assertIs(read_json(evidence / "heartbeat-stability.json")["offlinePaired"], False)
        self.assertEqual(pairing["native_ios"], "exercised")
        report = "mobile21-pairing-autonomous.json"
        self.assertIn(report, pairing["ios_observation"])
        observation = read_json(evidence / report)
        self.assertGreaterEqual(observation["virtualElapsedMs"], 50000)
        self.assertIs(observation["firmwareSnapshot"]["g2Authenticated"], True)
        for flag in ("g2Ready", "r1Ready", "linked", "pairingComplete"):
            self.assertIs(observation["ui"][flag], True)

    def test_rejects_a_duplicate_plan_even_with_unchanged_count(self):
        spec = read_json(PARITY / "expectations.json")
        spec["entries"][-1] = spec["entries"][0]
        self.write(spec)
        with self.assertRaisesRegex(ValueError, "duplicate action"):
            Catalog(expectations=self.path)

    def test_rejects_missing_and_unknown_test_ids(self):
        actions = read_json(PARITY / "actions.json")
        actions["actions"][0]["testID"] = "action-unknown"
        self.write(actions)
        with self.assertRaisesRegex(ValueError, "missing actions.*unknown actions"):
            Catalog(actions=self.path)

    def test_rejects_a_pass_with_only_ui_and_a_limitation_without_a_reason(self):
        for key, patch, message in (
            ("pass", {"expect": [{"ui": "label", "contains": "Ready"}]}, "raw expectation"),
            ("limitation", {"outcome": "unsupported_by_emulator", "reason": "",
                            "expect": [{"ui": "label", "contains": "Unavailable"}]}, "needs a reason"),
            ("quiet", {"expect": [{"quiet": True}], "reason": ""}, "needs a reason"),
        ):
            with self.subTest(key=key):
                spec = read_json(PARITY / "expectations.json")
                spec["entries"][0]["ios"] = patch
                self.write(spec)
                with self.assertRaisesRegex(ValueError, message):
                    Catalog(expectations=self.path)

    def test_historical_pointer_cannot_be_only_phone_ui_for_a_pass(self):
        original = PARITY / "ios" / "full-matrix.tsv"
        lines = original.read_text(encoding="utf-8").splitlines()
        cells = lines[1].split("\t")
        cells[-1] = 'ui bluetooth-state="Bluetooth ready"'
        lines[1] = "\t".join(cells)
        self.path.write_text("\n".join(lines) + "\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "needs raw evidence"):
            self.catalog.historical("ios", self.path)


if __name__ == "__main__":
    unittest.main()
