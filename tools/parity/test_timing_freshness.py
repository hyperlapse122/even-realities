import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

from catalog import ROOT, read_json
from freshness import (
    DEFAULT_ANDROID, DEFAULT_IOS, create_run_directory, device_file, device_for, ensure_build,
    fingerprint, new_run_id, reusable_build, run_directory,
)
from timing import DeviceTime


class TimingTest(unittest.TestCase):
    def clock(self, step, limit=20):
        elapsed = 0
        position = 0

        def sample(boundary):
            nonlocal position, elapsed
            position = min(boundary, position + step)
            elapsed += 5
            return position

        return DeviceTime(sample, lambda: elapsed, limit)

    def test_poll_times_depend_on_device_time_not_host_progress_rate(self):
        def checked_at(rate):
            clock = self.clock(rate)
            seen = []

            def look(last):
                seen.append(clock.now_ms)
                return "found" if clock.now_ms >= 1500 else None

            self.assertEqual(clock.until(3000, look), "found")
            return seen

        self.assertEqual(checked_at(7), checked_at(100_000))
        self.assertEqual(checked_at(7), [0, 200, 500, 950, 1625])

    def test_checks_deadline_once_before_giving_up(self):
        clock = self.clock(100_000)
        checks = []
        self.assertIsNone(clock.until(900, lambda last: checks.append((clock.now_ms, last))))
        self.assertEqual(clock.now_ms, 900)
        self.assertEqual(checks, [(0, False), (200, False), (500, False), (900, True)])

    def test_reports_stalled_capture_clock(self):
        clock = self.clock(0)
        with self.assertRaisesRegex(TimeoutError, "stood still at 0 ms"):
            clock.advance(100)


class FreshnessTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.source = self.write("app/main.swift", "let level = 37")
        self.app = self.write("output/example.app.bin", "native build")
        self.record = self.root / "output/build-record.json"
        self.manifest = {"inputs": ["app"], "settings": {"bridge_url": "ws://127.0.0.1:47811/", "inference": "mock"}}

    def write(self, name, content):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        return path

    def current(self):
        return fingerprint(self.root, self.manifest)

    def saved(self):
        self.record.write_text(json.dumps({"sources": self.current(), "app": self.app.name}), encoding="utf-8")

    def test_build_reused_while_sources_are_unchanged(self):
        self.saved()
        self.assertIsNotNone(reusable_build(self.record, self.current()))

    def test_same_length_working_tree_edit_makes_report_stale(self):
        self.saved()
        self.source.write_text("let level = 38", encoding="utf-8")
        self.assertIsNone(reusable_build(self.record, self.current()))

    def test_new_or_removed_input_changes_fingerprint_and_unlisted_files_do_not(self):
        self.saved()
        self.write("notes/unrelated.md", "outside inputs")
        self.assertIsNotNone(reusable_build(self.record, self.current()))
        extra = self.write("app/new.swift", "let enabled = true")
        self.assertIsNone(reusable_build(self.record, self.current()))
        extra.unlink()
        self.assertIsNotNone(reusable_build(self.record, self.current()))

    def test_setting_order_is_immaterial_and_a_baked_setting_change_is_stale(self):
        self.saved()
        self.manifest["settings"] = {"inference": "mock", "bridge_url": "ws://127.0.0.1:47811/"}
        self.assertIsNotNone(reusable_build(self.record, self.current()))
        self.manifest["settings"]["bridge_url"] = "ws://10.0.2.2:47811/"
        self.assertIsNone(reusable_build(self.record, self.current()))

    def test_old_corrupt_and_missing_asset_records_are_not_reusable(self):
        self.record.write_text(json.dumps({"app": self.app.name}), encoding="utf-8")
        self.assertIsNone(reusable_build(self.record, self.current()))
        self.record.write_text("{", encoding="utf-8")
        self.assertIsNone(reusable_build(self.record, self.current()))
        self.saved()
        self.app.unlink()
        self.assertIsNone(reusable_build(self.record, self.current()))

    def test_default_platform_and_planted_names(self):
        self.assertEqual(run_directory(self.root, "ios", DEFAULT_IOS, "run").parent.name, "ios")
        self.assertEqual(run_directory(self.root, "android", DEFAULT_ANDROID, "run", planted=True).parent.name,
                         "android-planted")
        self.assertEqual(run_directory(self.root, "node", None, "run").parent.name, "node")

    def test_device_and_run_paths_are_isolated(self):
        self.assertEqual(len({
            run_directory(self.root, "android", serial, "run")
            for serial in ("emulator-5554", "emulator-5556", "emulator-5558")
        }), 3)
        self.assertNotEqual(
            run_directory(self.root, "ios", "11111111-AAAA-4BBB-8CCC-222222222222", "run"),
            run_directory(self.root, "ios", DEFAULT_IOS, "run"),
        )
        for platform, first, other in (
            ("android", "serial a", "serial/a"),
            ("ios", "11111111-2222-3333-4444-555555555555", "11111111-2222-3333-4444-666666666666"),
        ):
            with self.subTest(platform=platform):
                a = run_directory(self.root, platform, first, "first")
                b = run_directory(self.root, platform, other, "first")
                self.assertNotEqual(a.parent, b.parent)
                self.assertNotEqual(a, run_directory(self.root, platform, first, "second"))
        with self.assertRaisesRegex(ValueError, "Invalid run ID"):
            run_directory(self.root, "android", DEFAULT_ANDROID, "../other-run")

    def test_run_id_is_unique_except_when_prescribed_by_parent(self):
        self.assertNotEqual(new_run_id({}), new_run_id({}))
        self.assertEqual(new_run_id({"MATRIX_RUN_ID": "fixed"}), "fixed")

    def test_run_exports_can_preserve_device_filenames_without_overwriting(self):
        for run_id in ("abc", "def"):
            target = create_run_directory(self.root, "android", DEFAULT_ANDROID, run_id)
            name = device_file(run_id, "window.xml")
            self.assertEqual(str(name), f"/sdcard/odd-realities-{run_id}-window.xml")
            (target / name.name).write_text(run_id, encoding="utf-8")

        with self.assertRaises(FileExistsError):
            create_run_directory(self.root, "android", DEFAULT_ANDROID, "abc")
        self.assertEqual(
            (self.root / "android/abc/odd-realities-abc-window.xml").read_text(encoding="utf-8"), "abc",
        )

    def test_device_override_and_defaults_match_recorded_platform(self):
        self.assertEqual(device_for("android", {"ANDROID_SERIAL": "emulator-5556"}), "emulator-5556")
        self.assertEqual(device_for("ios", {}), DEFAULT_IOS)
        self.assertIsNone(device_for("node", {}))


    def use_native_inputs(self):
        inputs = read_json(ROOT / "tools/parity/android-release-inputs.json")
        android_inputs = [
            "android/app/src/main", "android/build.gradle.kts", "Cargo.toml", "Cargo.lock",
            "rust-toolchain.toml", "tools/bindings.py", "crates/even-sdk/src",
            "crates/even-protocol/src", "crates/even-lc3/cpp",
        ]
        self.manifest = {"inputs": android_inputs, "settings": inputs["settings"]}
        for name in android_inputs:
            self.assertIn(name, inputs["inputs"])
            real = ROOT / name
            if real.is_dir():
                real = next(path for path in sorted(real.rglob("*")) if path.is_file())
            relative = real.relative_to(ROOT)
            self.write(str(relative), real.read_text(encoding="utf-8"))

    def test_real_platform_manifests_fingerprint_current_checkout(self):
        for platform in ("android", "ios"):
            with self.subTest(platform=platform):
                manifest = read_json(ROOT / f"tools/parity/{platform}-release-inputs.json")
                self.assertRegex(fingerprint(ROOT, manifest), r"^[a-f0-9]{64}$")

    def test_new_source_and_edits_to_each_linked_workspace_dependency_invalidate(self):
        self.use_native_inputs()
        self.saved()
        self.write("android/app/src/main/kotlin/New.kt", "val newFeature = true")
        self.assertIsNone(reusable_build(self.record, self.current()))
        for name in ("crates/even-sdk/src", "crates/even-protocol/src", "crates/even-lc3/cpp"):
            with self.subTest(name=name):
                self.saved()
                source = next(p for p in (self.root / name).rglob("*") if p.is_file())
                with source.open("a", encoding="utf-8") as output:
                    output.write("\n// Edited source\n")
                self.assertIsNone(reusable_build(self.record, self.current()))

    def test_build_configuration_and_command_inputs_invalidate(self):
        self.use_native_inputs()
        for name in ("android/build.gradle.kts", "Cargo.toml", "Cargo.lock",
                     "rust-toolchain.toml", "tools/bindings.py"):
            with self.subTest(name=name):
                self.saved()
                path = self.root / name
                with path.open("a", encoding="utf-8") as output:
                    output.write("\n")
                self.assertIsNone(reusable_build(self.record, self.current()))
        self.saved()
        self.manifest["settings"]["commands"][-1][-1] = ":app:assembleDebug"
        self.assertIsNone(reusable_build(self.record, self.current()))

    def test_non_build_inputs_and_real_git_index_are_preserved(self):
        self.use_native_inputs()
        def git(*args):
            return subprocess.check_output(["git", *args], cwd=self.root, timeout=5)

        git("init", "--quiet")
        git("add", "Cargo.toml")
        before = (self.root / ".git/index").read_bytes()
        self.saved()
        for name in ("android/app/src/test/ExampleTest.kt", "android/app/build/outputs/run.txt",
                     "android/app/README.md", "crates/even-sdk/tests/example.rs",
                     "crates/even-emulator-core/src/engine.rs", "docs/migration/parity/actions.json"):
            self.write(name, "outside build inputs")
        self.assertIsNotNone(reusable_build(self.record, self.current()))
        self.write("android/app/src/main/kotlin/New.kt", "val newFeature = true")
        self.assertIsNone(reusable_build(self.record, self.current()))
        self.assertEqual((self.root / ".git/index").read_bytes(), before)
        self.assertIn(b"New.kt", git("ls-files", "--others"))

    def test_ensure_build_reuses_current_output_and_rebuilds_a_stale_record(self):
        output = self.root / "build"
        self.use_native_inputs()
        source = self.root / "Cargo.toml"

        def build(staging):
            with ZipFile(staging / "app.zip", "w") as app:
                app.write(source, "Cargo.toml")
            return "app.zip"

        first = ensure_build(self.root, self.manifest, output, build)
        self.assertEqual(ensure_build(self.root, self.manifest, output, build), first)
        updated = source.read_text(encoding="utf-8") + "\n# changed workspace\n"
        source.write_text(updated, encoding="utf-8")
        second = ensure_build(self.root, self.manifest, output, build)
        self.assertNotEqual(second["app"], first["app"])
        self.assertEqual(read_json(output / "matrix-build.json"), second)
        with ZipFile(output / second["app"]) as app:
            self.assertEqual(app.read("Cargo.toml"), updated.encode())
        self.assertTrue((output / first["app"]).is_file())

        def change_during_build(staging):
            name = build(staging)
            source.write_text(updated + "\n# changed mid-build\n", encoding="utf-8")
            return name

        source.write_text(updated + "\n# needs another build\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "changed during the build"):
            ensure_build(self.root, self.manifest, output, change_during_build)
        self.assertEqual(read_json(output / "matrix-build.json"), second)
        self.assertEqual(len(list(output.glob("artifact-*"))), 2)

    def test_ensure_build_rebuilds_when_native_ndk_override_changes(self):
        self.use_native_inputs()
        manifest = read_json(ROOT / "tools/parity/android-release-inputs.json")
        self.manifest["environment"] = manifest["environment"]
        output = self.root / "build"
        ndks = [self.root / "ndk" / version for version in ("29.0.14206865", "27.1.12297006")]
        for ndk in ndks:
            self.write(str(ndk.relative_to(self.root) / "source.properties"), f"Pkg.Revision={ndk.name}")

        def build(staging):
            source = Path(os.environ["ANDROID_NDK_HOME"]) / "source.properties"
            with ZipFile(staging / "app.zip", "w") as app:
                app.write(source, "ndk-source.properties")
            return "app.zip"

        records = []
        for ndk in ndks:
            with patch.dict(os.environ, {"ANDROID_NDK_HOME": str(ndk)}):
                saved = ensure_build(self.root, self.manifest, output, build)
                with ZipFile(output / saved["app"]) as app:
                    self.assertEqual(app.read("ndk-source.properties"), f"Pkg.Revision={ndk.name}".encode())
                records.append(saved)
        self.assertNotEqual(*records)


if __name__ == "__main__":
    unittest.main()
