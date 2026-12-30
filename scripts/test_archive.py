"""Reject accidental publication of extra binaries, private data and incomplete packages."""
from pathlib import Path
import hashlib
import runpy
import tempfile
import unittest
import zipfile

tools = runpy.run_path(str(Path(__file__).resolve().parents[1] / "tools/packages.py"))


class PackageTests(unittest.TestCase):
    def test_host_publication_requires_both_native_resources_and_current_binding(self):
        name = "evenrealitieshosttesting-0.2.0"
        def digest(data):
            return hashlib.sha256(data).hexdigest()

        receipt = {"artifacts": {
            "host/libeven_testing.dylib": digest(b"library"),
            "host/kotlin/public.kt": digest(b"bindings"),
        }}
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            for stale in ("arm", "intel", "binding", None):
                with self.subTest(stale=stale):
                    with zipfile.ZipFile(folder / f"{name}.jar", "w") as jar:
                        for arch, tag in (("darwin-aarch64", "arm"), ("darwin-x86-64", "intel")):
                            jar.writestr(f"{arch}/libeven_testing.dylib",
                                         b"old" if stale == tag else b"library")
                    with zipfile.ZipFile(folder / f"{name}-sources.jar", "w") as jar:
                        jar.writestr("public.kt", b"old" if stale == "binding" else b"bindings")
                    if stale is None:
                        tools["verify_host_inputs"](folder, "0.2.0", receipt)
                    else:
                        with self.assertRaisesRegex(ValueError, "stale host"):
                            tools["verify_host_inputs"](folder, "0.2.0", receipt)

    def test_reject_unexpected_and_missing_slices(self):
        cases = [
            ("evenrealities-0.2.0.aar", "jni/arm64-v8a/libeven_sdk.so"),
            ("evenrealitiestesting-0.2.0.aar", "jni/arm64-v8a/libeven_testing.so"),
            ("evenrealitiestesting-0.2.0.aar", "../config"),
            ("evenrealitiestesting-0.2.0.aar", "assets/bundle.bin"),
            ("evenrealitieshosttesting-0.2.0.jar", "darwin-aarch64/libeven_testing.dylib"),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            for package, name in cases:
                with self.subTest(package=package, entry=name):
                    path = Path(tmp) / package
                    with zipfile.ZipFile(path, "w") as zipped:
                        for entry in ("classes.jar", "AndroidManifest.xml", name):
                            zipped.writestr(entry, b"invalid")
                    with self.assertRaises(ValueError):
                        tools["inspect_archive"](path)
