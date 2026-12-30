import io
import json
import subprocess
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

from validate import main


class CliTest(unittest.TestCase):
    def invoke(self, args):
        stdout, stderr = io.StringIO(), io.StringIO()
        with redirect_stdout(stdout), redirect_stderr(stderr):
            code = main(args)
        result = json.loads(stdout.getvalue()) if stdout.getvalue() else None
        return code, result, stderr.getvalue()

    def test_inventory_emits_machine_readable_counts(self):
        code, result, error = self.invoke(["inventory"])
        self.assertEqual((code, error), (0, ""))
        self.assertEqual(result["actions"], 154)
        self.assertEqual(result["historical"]["ios"]["pass"], 132)
        from catalog import Catalog
        for platform in ("native_ios", "native_android"):
            statuses = result["inventory"][platform]
            self.assertEqual(sum(statuses.values()), 154)
            self.assertEqual(statuses["exercised"], sum(
                entry[platform] == "exercised" for entry in Catalog().native.values()
            ))

    def test_replay_exit_status_distinguishes_failed_proof_and_stale_input(self):
        action = "action-devices-start-scan"
        capture = {
            "action": action, "platform": "android", "run_id": "recorded-1",
            "started_ms": 0, "first_proof_ms": 100, "ended_ms": 1100,
            "marker": {"seq": 9, "commandIndex": 2},
            "events": [],
            "commands": [{"index": 3, "type": "scan_start"}],
            "snapshot": {},
            "ui": {"scan-status": {"text": "Scan: scanning"},
                   "device-name-g2_r": {"text": "Even G2"}},
        }
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "capture it's $parity.json"
            args = ["replay", str(path), "--platform", "android", "--action", action, "--run-id", "recorded-1"]
            path.write_text(json.dumps(capture), encoding="utf-8")
            code, result, error = self.invoke(args)
            self.assertEqual((code, result["errors"], error), (0, [], ""))
            replay = subprocess.run(["/bin/sh", "-c", result["repro"]], cwd=directory,
                                    check=True, capture_output=True, text=True, timeout=5)
            self.assertEqual(json.loads(replay.stdout), result)
            capture["commands"] = []
            path.write_text(json.dumps(capture), encoding="utf-8")
            code, result, error = self.invoke(args)
            self.assertEqual((code, result["missing"], error), (1, [{"bridge": "scan_start"}], ""))
            capture["run_id"] = "previous"
            path.write_text(json.dumps(capture), encoding="utf-8")
            code, result, error = self.invoke(args)
            self.assertEqual((code, result), (2, None))
            self.assertIn("Stale capture", error)

    def test_unavailable_action_needs_an_explicit_absence_observation(self):
        action = "action-devices-required-permissions"
        capture = {
            "action": action, "platform": "android", "run_id": "recorded-1",
            "started_ms": 0, "first_proof_ms": 100, "ended_ms": 1100,
            "marker": {"seq": 9, "commandIndex": 0}, "events": [], "commands": [],
            "snapshot": {}, "ui": {"bluetooth-state": {"text": "Bluetooth ready"}},
        }
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "capture.json"
            args = ["replay", str(path), "--platform", "android", "--action", action, "--run-id", "recorded-1"]
            path.write_text(json.dumps(capture), encoding="utf-8")
            code, result, error = self.invoke(args)
            self.assertEqual((code, result["missing"], error), (1, [{"ui": action, "absent": True}], ""))
            capture["ui"][action] = {"text": None}
            path.write_text(json.dumps(capture), encoding="utf-8")
            code, result, error = self.invoke(args)
            self.assertEqual((code, result["plan"], result["missing"], error),
                             (0, "unsupported_by_emulator", [], ""))


if __name__ == "__main__":
    unittest.main()
