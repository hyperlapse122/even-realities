"""Fake runs write the real report format, so only the combination is under test."""
from argparse import Namespace
from contextlib import redirect_stderr
import io
import json
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import textwrap
import unittest

import live
from parallel import live_command, run

PARITY = Path(__file__).resolve().parent
FAKE = textwrap.dedent("""
    import sys, time
    from pathlib import Path
    sys.path.insert(0, sys.argv[1])
    from report import Report
    root, name, peers = Path(sys.argv[2]), sys.argv[3], int(sys.argv[4])
    (root / name).mkdir()
    # Every run waits for the others, so runs one after another would never finish.
    deadline = time.monotonic() + 20
    while len([p for p in root.iterdir() if p.is_dir()]) < peers:
        assert time.monotonic() < deadline, "The runs did not overlap"
        time.sleep(0.01)
    if name.endswith("crash"):
        sys.exit("lost the device")
    report = Report(root / name / "report.json", scenario={"id": "s", "name": "s"},
                    steps=[{"id": "a", "op": "tap"}], repro="fake", matrix={})
    if name.endswith("hang"):
        (root / "hanging").touch()
        time.sleep(60)
    report.record("a", "failed" if name.endswith("fail") else "passed", None, {})
    sys.exit(report.finish()["exit_code"])
""")


class FakeDevices:
    platform = "android"

    def __init__(self, broken=None):
        self.present, self.broken = set(), broken

    def leased(self, serial):
        return {"platform": "android", "id": serial, "name": serial}

    def create(self, name, _template, track):
        self.present.add(name)
        device = {"platform": "android", "id": "emulator-1", "name": name}
        track(device)
        if name.endswith(self.broken or "\0"):
            raise ValueError("did not boot")
        return device

    def delete(self, name):
        self.present.remove(name)


class ParallelTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve() / "run"

    def matrix(self, serials, create=0, manager=None, keep=False):
        options = Namespace(output=self.root, leased=serials, create=create, template=None, keep_devices=keep, only=None)
        peers = str(len(serials) + create)
        with redirect_stderr(io.StringIO()):
            return run(options, manager or FakeDevices(),
                       lambda job, root: ["-c", FAKE, str(PARITY), str(root), job["device"]["name"], peers])

    def test_runs_overlap_and_the_worst_exit_wins(self):
        summary = self.matrix(["one", "two-fail", "three-crash"])
        self.assertEqual(summary["exit_code"], 1)
        self.assertEqual([(d["verdict"], d["exit_code"], d["not_passed"]) for d in summary["devices"]],
                         [("passed", 0, []), ("failed", 1, ["a"]), (None, 1, [])])
        self.assertIn("lost the device", (self.root / "three-crash.log").read_text())
        self.assertEqual(json.loads((self.root / "summary.json").read_text()), summary)

    def test_created_devices_join_leased_ones_and_are_deleted(self):
        for keep in (False, True):
            with self.subTest(keep=keep):
                manager = FakeDevices()
                self.root = self.root.with_name(f"keep-{keep}")
                summary = self.matrix(["leased"], 2, manager, keep)
                self.assertEqual((summary["exit_code"], len(summary["devices"])), (0, 3))
                self.assertEqual(len(manager.present), 2 if keep else 0)

    def test_a_device_that_does_not_boot_leaves_none_behind(self):
        manager = FakeDevices(broken="android2")
        with self.assertRaisesRegex(ValueError, "did not boot"):
            self.matrix([], 2, manager)
        self.assertEqual(manager.present, set())

    def test_a_device_is_required_and_cannot_be_shared(self):
        for serials in ([], ["one", "one"]):
            with self.subTest(serials=serials), self.assertRaises(ValueError):
                self.matrix(serials)
        self.assertFalse(self.root.exists())

    def test_live_accepts_the_planned_command(self):
        device = {"platform": "android", "id": "emulator-5586", "name": "emulator-5586"}
        job = {"platform": "android", "device": device, "args": ["android", "--reuse-build", "--only", "^a"]}
        command = live_command(job, self.root, "simlock adb", ["--reuse-install"])
        options = live.arguments().parse_args(command[1:])
        self.assertEqual((options.output, options.serial, options.adb, options.only, options.reuse_install),
                         (self.root / "emulator-5586", "emulator-5586", "simlock adb", "^a", True))

        phone = "0F0F0F0F-1111-2222-3333-444444444444"
        job = {"platform": "ios", "device": {"platform": "ios", "id": phone, "name": phone}, "args": ["ios"]}
        options = live.arguments().parse_args(live_command(job, self.root, "adb")[1:])
        self.assertEqual((options.output, options.udid, options.serial), (self.root / phone, phone, None))

    def test_an_interrupt_stops_every_run_and_deletes_the_devices(self):
        script = textwrap.dedent(f"""
            import sys
            sys.path[:0] = [{str(PARITY)!r}]
            import test_parallel as t
            from argparse import Namespace
            from pathlib import Path
            from process_group import runner_signals
            class Devices(t.FakeDevices):
                def delete(self, name):
                    print("deleted", flush=True)
            with runner_signals():
                t.run(Namespace(output=Path({str(self.root)!r}), leased=["x-hang"], create=1, template=None,
                                keep_devices=False, only=None), Devices(),
                      lambda job, root: ["-c", t.FAKE, {str(PARITY)!r}, str(root), job["device"]["name"], "2"])
        """)
        with subprocess.Popen([sys.executable, "-c", script], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True) as child:
            self.assertTrue(live.until(20, lambda _: (self.root / "hanging").exists() or None))
            child.send_signal(signal.SIGTERM)
            out, _ = child.communicate(timeout=20)
        self.assertEqual((child.returncode, out), (143, "deleted\n"))


if __name__ == "__main__":
    unittest.main()
