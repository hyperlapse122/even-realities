from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest

from release import (APP, CONTROL, PNG, SETTINGS, TREES, WRITES, arguments, collect_attachments, finish, inspect_apk,
                     ios_test_command, problems)

ADDRESS = "ws://10.0.2.2:41234/"
BADGING = (f"package: name='{APP}' versionCode='1'\n"
           "uses-permission: name='android.permission.BLUETOOTH_SCAN'\n"
           "uses-permission: name='android.permission.BLUETOOTH_CONNECT'\n")
MANIFEST = "A: android:usesCleartextTraffic(0x010104ec)=(type 0x12)0xffffffff"
NAMES = ["lib/arm64-v8a/libeven_sdk.so", "lib/x86_64/libeven_sdk.so", "classes.dex"]


class EvidenceTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def write(self, platform="android", error=None):
        (self.root / "device").mkdir(exist_ok=True)
        for name, fragments in TREES["ios" if platform == "ios" else "android"].items():
            (self.root / f"device/{name}.png").write_bytes(PNG + bytes(2000))
            (self.root / f"device/{name}.txt").write_text(" ".join(fragments))
        exchange = {"backend": "renode", "executesFirmware": True,
                    **dict.fromkeys(WRITES + ([] if platform == "ios" else SETTINGS), 1)}
        (self.root / "run.json").write_text(json.dumps(
            {"platform": platform, "error": error, "app": {"applicationId": APP}, "exchange": exchange}))
        (self.root / "host-evidence.json").write_text(json.dumps({"events": [
            {"kind": kind, "data": {"peer": peer}} for peer in ("g2_r", "g2_l", "r1") for kind in ("wire_in", "wire_out")]}))
        (self.root / "device.log").write_text("log")

    def test_complete_evidence_passes_on_each_platform(self):
        for platform in ("android", "ios", "jvm"):
            with self.subTest(platform=platform):
                self.write(platform)
                self.assertEqual(problems(self.root), [])

    def test_each_missing_artifact_is_named(self):
        def edit_run(change):
            path = self.root / "run.json"
            run = json.loads(path.read_text())
            change(run)
            path.write_text(json.dumps(run))
        cases = {
            "No screenshot of info": lambda: (self.root / "device/info.png").write_bytes(b"GIF"),
            "No accessibility tree of status": lambda: (self.root / "device/status.txt").unlink(),
            "The tree of ai does not mention screen-/ai": lambda: (self.root / "device/ai.txt").write_text("other"),
            "No device log": lambda: (self.root / "device.log").write_bytes(b""),
            "No inspected release app": lambda: edit_run(lambda r: r.pop("app")),
            "The wire has no g2BrightnessWrites": lambda: edit_run(lambda r: r["exchange"].update(g2BrightnessWrites=0)),
            "No verified exchange with real firmware": lambda: edit_run(lambda r: r["exchange"].update(backend="mock")),
            "The firmware host recorded no wire_out for r1": lambda: (self.root / "host-evidence.json").write_text(
                (self.root / "host-evidence.json").read_text().replace(
                    '{"kind": "wire_out", "data": {"peer": "r1"}}', '{"kind": "log", "data": {}}')),
        }
        for message, damage in cases.items():
            with self.subTest(message=message):
                self.write()
                damage()
                self.assertEqual(problems(self.root), [message])

    def test_a_planted_failure_is_told_apart_from_a_real_one_and_never_exits_zero(self):
        for error, words in ((CONTROL, "was reported"), ("lost the ring", "NOT reported alone"),
                             (None, "NOT reported alone")):
            with self.subTest(error=error):
                self.write(error=error)
                said = io.StringIO()
                with redirect_stderr(said), redirect_stdout(io.StringIO()):
                    self.assertEqual(finish(self.root, planted=True), 1)
                self.assertIn(words, said.getvalue())

    def test_exported_ios_attachments_get_the_shared_names(self):
        export, device = self.root / "export", self.root / "device"
        export.mkdir()
        device.mkdir()
        items = [("a.png", "screen-info_0_7D1A6A3E-0000-4000-8000-000000000000.png"),
                 ("b.txt", "screen-info-tree_0_7D1A6A3E-0000-4000-8000-000000000000.txt")]
        for source, _ in items:
            (export / source).write_text(source)
        (export / "manifest.json").write_text(json.dumps([{"attachments": [
            {"exportedFileName": source, "suggestedHumanReadableName": name} for source, name in items]}]))
        collect_attachments(export, device)
        self.assertEqual({p.name: p.read_text() for p in device.iterdir()},
                         {"screen-info.png": "a.png", "screen-info.txt": "b.txt"})


class AppTest(unittest.TestCase):
    def test_release_apk_requirements(self):
        good = {"badging": BADGING, "manifest": MANIFEST, "names": NAMES, "code": ADDRESS.encode(), "address": ADDRESS}
        self.assertEqual(inspect_apk(**good)["abis"], ["arm64-v8a", "x86_64"])
        for change in ({"badging": BADGING + "application-debuggable\n"}, {"badging": BADGING.replace(APP, "other")},
                       {"badging": BADGING.replace("BLUETOOTH_SCAN", "CAMERA")}, {"manifest": ""},
                       {"names": NAMES[1:]}, {"code": b"ws://10.0.2.2:47811/"}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                inspect_apk(**{**good, **change})

    def test_ios_command_names_the_simulator_and_passes_the_bridge(self):
        startup = {"url": "ws://127.0.0.1:1", "token": "t", "controlUrl": "http://127.0.0.1:2", "controlToken": "c"}
        command = ios_test_command("UDID-1", Path("/out"), startup)
        self.assertIn("platform=iOS Simulator,id=UDID-1", command)
        self.assertEqual(command[command.index("-configuration") + 1], "Release")
        self.assertIn("EVEN_UI_BRIDGE_URL=ws://127.0.0.1:1", command)
        self.assertFalse(any("PLANT_FAILURE" in part for part in command))
        # An unsigned app has no Keychain, so it forgets the chosen emulator.
        self.assertIn("CODE_SIGN_IDENTITY=-", command)
        self.assertFalse(any("SetLocation" in part for part in command))
        self.assertEqual([part for part in command if part.startswith("-only-testing")],
                         ["-only-testing:EvenRealitiesExampleUITests/NativeFlowsUITests",
                          "-only-testing:EvenRealitiesExampleUITests/DeviceFlowsUITests/testFirmwareDevicesAndObservedTraffic"])
        self.assertIn("-DVTSimulatorSetLocation=/sims", ios_test_command("U", Path("/out"), startup, device_set="/sims"))
        self.assertTrue(any("PLANT_FAILURE" in part for part in ios_test_command("U", Path("/out"), startup, True)))

    def test_a_device_has_to_be_named(self):
        for argv in (["android", "--output", "x"], ["ios", "--output", "x"], ["android", "--serial", "emulator-5554"],
                     ["all", "--output", "x"], []):
            with self.subTest(argv=argv), redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as stopped:
                arguments().parse_args(argv)
            self.assertEqual(stopped.exception.code, 2)


if __name__ == "__main__":
    unittest.main()
