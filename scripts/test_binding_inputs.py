"""Check host receipt behavior offline with synthetic inputs and artifacts."""

import hashlib
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

if not __package__:
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from tools import binding_inputs


class HostReceiptTests(unittest.TestCase):
    def setUp(self):
        work = self.enterContext(TemporaryDirectory())
        self.root = Path(work) / "checkout"
        self.output = Path(work) / "stage"
        self.host = self.output / "host"
        self.apple = self.output / "apple"
        self.receipt = self.output / "host.json"
        self.source = "crates/even-emulator-bridge/src/lib.rs"
        self.board = "assets/renode/r1/board.repl"
        self.scenario = "scenarios/full_pairing.json"
        for name in (
            "Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "tools/bindings.py",
            "tools/binding_inputs.py", "crates/bindgen/Cargo.toml",
            "crates/even-testing/Cargo.toml", "crates/even-emulator-core/Cargo.toml",
            "crates/even-emulator-bridge/Cargo.toml", "crates/even-protocol/Cargo.toml",
            "crates/even-emulator-core/fonts/lens-cjk.gz", self.source, self.board, self.scenario,
        ):
            self.write(self.root / name, name)
        self.kotlin = self.host / "kotlin/dev/h82/evenrealities/testing/bindings/even_testing.kt"
        self.write(self.kotlin, "Kotlin wrapper")
        self.write(self.host / "libeven_testing.dylib", "universal dynamic library")
        self.swift = self.apple / "EvenTesting/EvenTesting.swift"
        self.write(self.swift, "Swift wrapper")
        framework = self.apple / "EvenTestingFFI.xcframework"
        self.archive = framework / "macos-arm64_x86_64/libeven_testing.a"
        self.write(self.archive, "universal static library")
        self.write(framework / "Info.plist", "slice metadata")
        headers = self.archive.parent / "Headers/EvenTestingFFI"
        self.write(headers / "EvenTestingFFI.h", "C header")
        self.write(headers / "module.modulemap", "module map")

    def write(self, path, contents):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents, encoding="utf-8")

    def record(self, profile="release", platform="darwin"):
        inputs = binding_inputs.host_inputs(self.root)
        record = binding_inputs.host_receipt(profile, inputs, self.host, self.apple, platform)
        self.write(self.receipt, json.dumps(record))
        return record

    def validate(self, *, source=True, profile="release", platform="darwin"):
        return binding_inputs.validate_host_receipt(
            self.receipt, self.host, self.apple, profile=profile, platform=platform,
            source_root=self.root if source else None,
        )

    def test_checks_without_a_checkout_and_records_relative_paths(self):
        record = self.record()
        self.assertEqual(record["inputs"][self.source],
                         hashlib.sha256(self.source.encode()).hexdigest())
        self.root.rename(self.root.with_name("original-checkout"))
        self.assertEqual(self.validate(source=False), record)
        self.assertNotIn(str(self.root.parent), self.receipt.read_text())

    def test_rejects_changed_added_and_removed_host_inputs(self):
        for name, change in (
            (self.source, lambda p: self.write(p, "edited")),
            (self.board, lambda p: p.unlink()),
            ("scenarios/added.json", lambda p: self.write(p, "{}")),
            ("crates/even-testing/uniffi.toml", lambda p: self.write(p, "name = 'edited'")),
        ):
            with self.subTest(name=name):
                self.record()
                change(self.root / name)
                with self.assertRaisesRegex(ValueError, f"Host inputs changed.*\n  {name}"):
                    self.validate()

    def test_ignores_mobile_only_changes_and_file_times(self):
        record = self.record()
        (self.root / self.source).touch()
        for name in ("crates/even-sdk/src/lib.rs", "crates/even-lc3/build.rs",
                     "android/sdk/build.gradle.kts", "apple/Sources/EvenRealities/Sdk.swift",
                     "crates/even-testing/tests/host.rs"):
            self.write(self.root / name, "edited")
        self.assertEqual(self.validate(), record)
        self.assertEqual(self.record(), record)

    def test_rejects_missing_changed_and_extra_artifacts(self):
        for artifact in (self.kotlin, self.swift, self.archive, self.host / "libeven_testing.dylib"):
            with self.subTest(artifact=artifact):
                contents = artifact.read_text()
                self.record()
                artifact.unlink()
                with self.assertRaisesRegex(ValueError, "Missing host binding artifact"):
                    self.validate(source=False)
                self.write(artifact, "old generation")
                with self.assertRaisesRegex(ValueError, f"Host artifacts changed.*\n  .*{artifact.name}"):
                    self.validate(source=False)
                self.write(artifact, contents)
        self.record()
        self.write(self.kotlin.with_name("leftover.kt"), "old generation")
        with self.assertRaisesRegex(ValueError, "Host artifacts changed.*\n  .*leftover.kt"):
            self.validate(source=False)

    def test_rejects_missing_invalid_and_wrong_profile_receipts(self):
        with self.assertRaisesRegex(ValueError, "Missing host build receipt"):
            self.validate()
        self.write(self.receipt, "{")
        with self.assertRaisesRegex(ValueError, "Invalid host build receipt"):
            self.validate()
        self.record(profile="debug")
        with self.assertRaisesRegex(ValueError, "profile is debug, expected release"):
            self.validate()
        self.validate(profile="debug")
        record = self.record()
        record["sourceSha256"] = "0" * 64
        self.write(self.receipt, json.dumps(record))
        with self.assertRaisesRegex(ValueError, "Invalid host build receipt"):
            self.validate()

    def test_linux_checks_kotlin_and_shared_library_without_swift(self):
        self.apple.rename(self.output / "absent")
        self.write(self.host / "libeven_testing.so", "Linux shared library")
        record = self.record(platform="linux")
        self.assertEqual(self.validate(platform="linux"), record)
        with self.assertRaisesRegex(ValueError, "platform is linux, expected darwin"):
            self.validate()


if __name__ == "__main__":
    unittest.main()
