import json
import tempfile
import unittest
from pathlib import Path

from catalog import Catalog, PARITY, ROOT, read_json
from report import Report, aggregate, firmware_of, judge, process_exit_code, summarize, validate_report

CONTRACT = read_json(ROOT / "crates/even-emulator-core/tests/fixtures/report-contract.json")
ACTION = "action-devices-start-scan"


class ReportTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.path = self.root / "report.json"

    def contract_report(self):
        example = CONTRACT["report"]
        return Report(self.path, scenario=example["scenario"], steps=example["steps"],
                      repro=example["repro"], matrix={"platform": "node"}, clock=lambda: 0)

    def test_matches_the_shared_example_and_persists_progress(self):
        writer = self.contract_report()
        example = CONTRACT["report"]
        writer.describe_firmware(example["firmware"])
        for step in example["steps"]:
            if step["outcome"] != "not_run":
                writer.record(step["id"], step["outcome"], step["detail"], {"evidence": []})
        unfinished = read_json(self.path)
        self.assertEqual(unfinished["verdict"], "unfinished")
        self.assertIsNone(unfinished["exit_code"])
        self.assertIsNone(unfinished["reason"])
        self.assertEqual(unfinished["steps"], example["steps"])
        writer.finish()
        report = read_json(self.path)
        self.assertEqual(report.pop("matrix")["platform"], "node")
        self.assertEqual(report, example)

    def test_initial_steps_are_not_run_and_finished_report_is_immutable(self):
        writer = self.contract_report()
        self.assertEqual([s["outcome"] for s in read_json(self.path)["steps"]], ["not_run"] * 5)
        writer.finish({"interrupted": 2})
        writer.record("first", "passed", None, {})
        report = read_json(self.path)
        self.assertEqual((report["verdict"], report["exit_code"]), ("interrupted", 130))
        self.assertEqual(report["matrix"]["entries"], {})
        self.assertEqual(report["steps"][0]["outcome"], "not_run")

    def test_second_writer_cannot_reuse_a_run_report_path(self):
        writer = self.contract_report()
        original = writer.finish()
        with self.assertRaises(FileExistsError):
            self.contract_report()
        self.assertEqual(read_json(self.path), original)
        self.assertEqual(list(self.root.iterdir()), [self.path])

    def test_verdicts_match_the_shared_examples(self):
        for case in CONTRACT["verdicts"]:
            with self.subTest(case=case):
                steps = [dict(id=str(i), outcome=outcome, detail="why" if outcome in ("failed", "unconfirmed") else None)
                         for i, outcome in enumerate(case["outcomes"])]
                expected = {k: case[k] for k in ("verdict", "exit_code", "reason")}
                self.assertEqual(judge(steps, case["stop"]), expected)

    def test_exit_priority_matches_the_shared_examples(self):
        for case in CONTRACT["aggregate"]:
            with self.subTest(case=case):
                self.assertEqual(aggregate(case["codes"]), case["exit_code"])

    def test_saved_fault_settings_include_zero_percent_battery_and_reject_invalid_values(self):
        report = self.native_report()
        report["matrix"]["faults"] = {"battery": 0, "soak": 3}
        self.path.write_text(json.dumps(report), encoding="utf-8")
        self.assertEqual(self.validate_saved(read_json(self.path))["exit_code"], 0)
        for setting in ({"battery": 101}, {"soak": 0}, {"drop-every": None},
                        {"delay-ms": 1.5}, {"battery": False}):
            with self.subTest(setting=setting):
                report["matrix"]["faults"] = setting
                self.path.write_text(json.dumps(report), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "needs an integer"):
                    self.validate_saved(read_json(self.path))

    def test_saved_fault_log_must_agree_with_report_and_fault_schedule(self):
        report = self.native_report()
        faults = {"battery": 0, "delay-ms": 30, "drop-every": 2, "disconnect-after": 4}
        report["matrix"]["faults"] = faults
        self.path.write_text(json.dumps(report), encoding="utf-8")
        log = self.root / "faults.jsonl"
        packet = {"type": "notification"}
        original = [
            {"kind": "configuration", "options": faults},
            {"kind": "battery", "soc": 0},
            {"kind": "delay", "notification": 1, "ms": 30, "packet": packet},
            {"kind": "drop", "notification": 2, "packet": packet},
            {"kind": "disconnect", "notification": 4, "packet": packet},
        ]

        def save(events):
            log.write_text("".join(json.dumps(event) + "\n" for event in events), encoding="utf-8")

        save(original)
        self.assertEqual(self.validate_saved(read_json(self.path))["exit_code"], 0)
        for row, change, error in (
            (0, {"options": {"battery": 1}}, "configuration differs"),
            (1, {"soc": 1}, "unexpected battery"),
            (2, {"ms": 1}, "wrong delay"),
            (3, {"notification": 1}, "increasing notification index"),
            (4, {"kind": "drop"}, "disagrees with the fault configuration"),
        ):
            with self.subTest(row=row, change=change):
                events = list(original)
                events[row] = {**events[row], **change}
                save(events)
                with self.assertRaisesRegex(ValueError, error):
                    self.validate_saved(read_json(self.path))

    def test_platform_limitation_requires_catalog_reason_and_ui_evidence(self):
        action = "action-ai-g2-even-ai-simulate-hey-even"
        matrix = dict(platform="android", run_id="current", device="example-android", only=action)
        writer = Report(self.path, scenario={"id": "action-matrix"}, steps=[dict(id=action, op="expect")],
                        repro="saved capture", matrix=matrix)
        writer.record(action, "passed", None, {
            "plan": "unavailable_on_platform", "markerSeq": 9,
            "reason": "With real firmware only the glasses start a session, so the app disables its try button. "
                      "The workbench says Hey Even instead.",
            "evidence": [f"ui {action} disabled", "wire_in g2_r/5401#10"],
        })
        writer.finish()
        report = read_json(self.path)
        self.assertEqual(self.validate_saved(report, actions=[action])["plan_counts"],
                         {"unavailable_on_platform": 1})
        entry = report["matrix"]["entries"][action]
        entry["evidence"].pop(0)
        with self.assertRaisesRegex(ValueError, "needs UI evidence"):
            self.validate_saved(report, actions=[action])
        entry["evidence"].insert(0, f"ui {action} disabled")
        entry["reason"] = "No device available"
        with self.assertRaisesRegex(ValueError, "needs the stated plan reason"):
            self.validate_saved(report, actions=[action])

    def test_process_signals_preserve_a_finished_single_run_and_count_for_missing_runs(self):
        for codes, planned, signal, expected in (
            ([1], 1, 15, 1), ([0], 1, 2, 0), ([], 1, 15, 143), ([0], 3, 2, 130), ([0, 1], 2, None, 1),
        ):
            with self.subTest(codes=codes, planned=planned, signal=signal):
                self.assertEqual(process_exit_code(codes, planned, signal), expected)

    def test_parallel_summary_keeps_finished_exit_and_lists_open_actions(self):
        def report(verdict, *outcomes):
            return {"verdict": verdict, "reason": None, "elapsed_ms": 0,
                    "steps": [dict(id=f"action-{i}", outcome=o) for i, o in enumerate(outcomes)]}

        passed = summarize(report("passed", "passed"), 0)
        self.assertEqual((passed["exit_code"], passed["not_passed"]), (0, []))
        interrupted = summarize(report("interrupted", "passed", "not_run"), 143)
        self.assertEqual((interrupted["exit_code"], interrupted["not_passed"]), (143, ["action-1"]))

    def test_parallel_summary_rejects_crashes_and_zero_exit_without_finished_pass(self):
        unfinished = {"verdict": "unfinished", "reason": None, "elapsed_ms": 50,
                      "steps": [dict(id="action-0", outcome="passed"),
                                dict(id="action-1", outcome="not_run")]}
        crashed = summarize(unfinished, None)
        self.assertEqual((crashed["exit_code"], crashed["verdict"]), (1, None))
        missing = summarize(None, 0)
        self.assertEqual((missing["exit_code"], missing["actions"]), (1, 0))
        unfinished["steps"].pop()
        self.assertEqual(summarize(unfinished, 0)["exit_code"], 1)

    def test_firmware_uses_bundle_version_and_unknown_for_unversioned_images(self):
        def inspect(file):
            data = {"sha256": f"sha of {file}"}
            if file == "bundle":
                data["bundle"] = {"version": "1.0"}
            return data

        self.assertEqual(firmware_of({"g2_bundle": "bundle", "g2_main": None, "r1_app": "app"}, inspect),
                         {"g2": {"version": "1.0", "sha256": "sha of bundle", "file": "bundle"},
                          "r1": {"version": "unknown", "sha256": "sha of app", "file": "app"}})

    def test_separate_main_image_takes_precedence_and_missing_image_is_null(self):
        def inspect(file):
            self.assertEqual(file, "main")
            return {"sha256": "sha of main"}

        paths = {"g2_bundle": "bundle", "g2_main": "main", "r1_app": None}
        self.assertEqual(firmware_of(paths, inspect),
                         {"g2": {"version": "unknown", "sha256": "sha of main", "file": "main"}, "r1": None})

    def native_report(self, *, finish=True, outcome="passed", attachment=None):
        matrix = {"platform": "android", "run_id": "current", "device": "example-android", "only": ACTION}
        report = Report(self.path, scenario={"id": "action-matrix", "name": "Native action matrix (rn)"},
                        steps=[dict(id=ACTION, op="tap")], repro="saved capture",
                        matrix=matrix, clock=lambda: 0)
        evidence = {"plan": "pass", "markerSeq": 9, "evidence": ["bridge scan_start at event seq 10"]}
        if attachment is not None:
            evidence["attachment"] = attachment
        report.record(ACTION, outcome, None if outcome == "passed" else "missing observation", evidence)
        return report.finish() if finish else read_json(self.path)

    def validate_saved(self, report, **override):
        options = dict(platform="android", run_id="current", device="example-android",
                       actions=[ACTION], process_code=0)
        return validate_report(Catalog(), report, self.root, **{**options, **override})

    def test_rejects_stale_scope_and_mismatched_exit_or_verdict(self):
        report = self.native_report()
        self.assertEqual(self.validate_saved(report)["exit_code"], 0)
        with self.assertRaisesRegex(ValueError, "Stale report"):
            self.validate_saved(report, run_id="previous")
        with self.assertRaisesRegex(ValueError, "Stale report"):
            self.validate_saved(report, device="another-android")
        with self.assertRaisesRegex(ValueError, "selection differs"):
            self.validate_saved(report, actions=[])
        with self.assertRaisesRegex(ValueError, "Process exit code disagrees"):
            self.validate_saved(report, process_code=1)
        report["steps"][0]["outcome"] = "failed"
        with self.assertRaisesRegex(ValueError, "disagrees with its steps"):
            self.validate_saved(report)

    def test_pass_requires_raw_evidence_after_the_marker(self):
        report = self.native_report()
        entry = report["matrix"]["entries"][ACTION]
        entry["evidence"] = ['ui scan-status="Scan: scanning"']
        with self.assertRaisesRegex(ValueError, "needs raw evidence"):
            self.validate_saved(report)
        entry["evidence"] = ["wire_in g2_r/5401#9"]
        with self.assertRaisesRegex(ValueError, "before its evidence marker"):
            self.validate_saved(report)

    def test_unfinished_report_with_all_steps_recorded_cannot_pass(self):
        report = self.native_report(finish=False)
        result = self.validate_saved(report)
        self.assertEqual((result["exit_code"], result["verdict"], result["counts"]), (1, None, {"passed": 1}))

    def test_failed_report_keeps_failure_detail_and_action(self):
        report = self.native_report(outcome="failed")
        result = self.validate_saved(report, process_code=1)
        self.assertEqual(result["not_passed"], [ACTION])
        self.assertEqual(result["reason"], f"step {ACTION}: missing observation")
        self.assertEqual(result["exit_code"], 1)

    def test_mounted_touch_requires_receipt_and_pre_touch_screenshot(self):
        device = self.root / "device"
        device.mkdir()
        photo = PARITY / "gallery-pick.png"
        (device / "after.png").write_bytes(photo.read_bytes())
        log = self.root / "interactions.jsonl"
        event = dict(action=ACTION, target=ACTION, op="touch", ok=True, receipt="previous-action")
        log.write_text(json.dumps(event) + "\n", encoding="utf-8")
        report = self.native_report(attachment="device/after.png")
        with self.assertRaisesRegex(ValueError, "touch receipt"):
            self.validate_saved(report, mounted_log=log.name, touch_only=True)
        event["receipt"] = ACTION
        log.write_text(json.dumps(event) + "\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "before-action"):
            self.validate_saved(report, mounted_log=log.name, touch_only=True)
        (device / f"before-{ACTION}.png").write_bytes(photo.read_bytes())
        self.assertEqual(self.validate_saved(report, mounted_log=log.name, touch_only=True)["exit_code"], 0)

    def test_screenshots_cannot_escape_or_borrow_another_run(self):
        report = self.native_report(attachment="../older/after.png")
        with self.assertRaisesRegex(ValueError, "Invalid run asset path"):
            self.validate_saved(report)
        outside = tempfile.TemporaryDirectory()
        self.addCleanup(outside.cleanup)
        old = Path(outside.name) / "old.png"
        old.write_bytes((PARITY / "gallery-pick.png").read_bytes())
        alias = self.root / "after.png"
        alias.symlink_to(old)
        report["matrix"]["entries"][ACTION]["attachment"] = alias.name
        with self.assertRaisesRegex(ValueError, "symlink or escapes"):
            self.validate_saved(report)


if __name__ == "__main__":
    unittest.main()
