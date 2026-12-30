"""Validate mobile source freezing and rollback even on hosts without Xcode."""
from pathlib import Path
from tempfile import TemporaryDirectory
import json
import unittest
from unittest.mock import patch

from tools import bindings, packages


class BindingStageTests(unittest.TestCase):
    def test_exception_messages_hold_only_the_text(self):
        generated = 'override val message\n    get() = "detail=${ `detail` }"\n'
        other = 'get() = "larger=${ `larger` }, detail=${ `detail` }"\n'
        self.assertEqual(bindings.plain_messages(generated + other), 'override val message\n    get() = `detail`\n' + other)

    def test_jvm_snapshot_survives_a_concurrent_cargo_rebuild(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "ndk/toolchains/llvm/prebuilt/test/bin").mkdir(parents=True)
            (root / "libeven_sdk.dylib").write_bytes(b"matching-host")
            (root / "libeven_sdk.so").write_bytes(b"abi")

            def generate(source, language, destination):
                self.assertEqual(language, "kotlin")
                self.assertEqual(source, root / "dist/android/jvm/libeven_sdk.dylib")
                self.assertEqual(source.read_bytes(), b"matching-host")
                (root / "libeven_sdk.dylib").write_bytes(b"next-build")
                destination.mkdir()

            with (patch.object(bindings, "DIST", root / "dist"),
                  patch.object(bindings, "build", return_value=root),
                  patch.object(bindings, "generate", side_effect=generate),
                  patch.object(bindings.sys, "platform", "darwin"),
                  patch.dict(bindings.os.environ, {"ANDROID_NDK_HOME": str(root / "ndk")})):
                bindings.android()
            self.assertEqual((root / "dist/android/jvm/libeven_sdk.dylib").read_bytes(), b"matching-host")

    def test_mixed_missing_and_debug_packages_are_rejected(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            expected = {"profile": "release", "sourceSha256": "a" * 64}
            (root / "android.json").write_text(json.dumps(expected))
            with self.assertRaisesRegex(ValueError, "missing apple"):
                packages.mobile_receipt(root)
            for override in ({"profile": "debug"}, {"sourceSha256": "b" * 64},
                             {"sourceSha256": ""}):
                (root / "apple.json").write_text(json.dumps({**expected, **override}))
                with self.assertRaises(ValueError):
                    packages.mobile_receipt(root)
            (root / "apple.json").write_text(json.dumps(expected))
            self.assertEqual(packages.mobile_receipt(root), expected)

    def test_source_is_stable_during_multi_abi_build(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            for name in ("Cargo.toml", "Cargo.lock", "rust-toolchain.toml"):
                (root / name).write_text("original")
            for name in ("crates", ".cargo", "scenarios"):
                (root / name).mkdir()
            source = root / "crates/even-sdk/src/sample.rs"
            source.parent.mkdir(parents=True)
            source.write_text("before")
            with patch.object(bindings, "ROOT", root):
                initial = bindings.freeze_sources(root / "first")
                (root / "crates/even-sdk/test-mapping.tsv").write_text("new test")
                (root / "scenarios/unrelated").write_text("host only")
                self.assertEqual(initial, bindings.freeze_sources(root / "second"))
                source.write_text("after")
                self.assertNotEqual(initial, bindings.freeze_sources(root / "third"))
            self.assertEqual((root / "first/crates/even-sdk/src/sample.rs").read_text(), "before")

    def test_missing_slice_rolls_back_prior_artifacts(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            new = root / "staged"
            new.mkdir()
            (new / "manifest").write_text("new")
            previous = root / "old"
            previous.mkdir()
            (previous / "manifest").write_text("old")
            with self.assertRaises(FileNotFoundError):
                bindings.publish([(new, previous), (root / "missing", root / "next")], root / "backup")
            self.assertEqual((previous / "manifest").read_text(), "old")
            self.assertEqual((new / "manifest").read_text(), "new")
            bindings.publish([(new, previous)], root / "backup2")
            self.assertEqual((previous / "manifest").read_text(), "new")
