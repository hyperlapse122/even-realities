"""A fake SDK answers the commands, so these tests start no device."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

import devices
from devices import Emulators, Simulators

NAME = "even-par-run1-android1"


class FakeSdk:
    """AVDs and running emulators, changed only by the commands a real SDK accepts."""

    def __init__(self, root):
        self.root, self.calls, self.running, self.booted = root, [], {}, True
        self.avds = ["Pixel_By_Hand"]
        (root / "avd/Pixel_By_Hand.avd").mkdir(parents=True)
        (root / "avd/Pixel_By_Hand.avd/config.ini").write_text(
            "image.sysdir.1=system-images/android-36/google_apis/x86_64/\nhw.device.name=pixel_9\n")
        for version in ("9.0", "24.0"):
            (root / f"sdk/cmdline-tools/{version}/bin").mkdir(parents=True)
            (root / f"sdk/cmdline-tools/{version}/bin/avdmanager").touch()

    def spawn(self, args, _log):
        self.calls.append(args)
        self.running[f"emulator-{args[args.index('-port') + 1]}"] = args[args.index("-avd") + 1]
        return mock.Mock(pid=4242, poll=lambda: None)

    def run(self, args, *, stdin="", timeout=120):
        self.calls.append(args)
        code, out = 0, ""
        tool, rest = Path(args[0]).name, args[1:]
        if rest == ["-list-avds"]:
            out = "INFO | storing crashdata in /tmp\n" + "\n".join(self.avds)
        elif tool == "avdmanager" and rest[0] == "create":
            self.avds.append(rest[rest.index("--name") + 1])
        elif tool == "avdmanager":
            self.avds.remove(rest[-1])
        elif tool == "ps":
            out = "".join(f"qemu -avd {name} -port 1\n" for name in self.running.values())
        elif rest == ["devices"]:
            out = "List of devices attached\nemulator-5556\tdevice\nPHONE123\tdevice\n"
        elif rest[-3:] == ["emu", "avd", "name"]:
            out = self.running.get(rest[1], "Pixel_By_Hand") + "\nOK\n"
        elif rest[-2:] == ["emu", "kill"]:
            self.running.pop(rest[1])
        elif rest[-1] == "sys.boot_completed":
            out = "1\n" if self.booted else "\n"
        return subprocess.CompletedProcess(args, code, out, "")


class EmulatorTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.sdk = FakeSdk(self.root)
        patch = mock.patch.dict(os.environ, {"ANDROID_AVD_HOME": str(self.root / "avd")})
        patch.start()
        self.addCleanup(patch.stop)

    def manager(self, adb=None, free=lambda _: True):
        return Emulators(adb, self.root / "sdk", self.root / "state", self.sdk.run, self.sdk.spawn, free)

    def test_create_copies_the_template_and_delete_leaves_it(self):
        manager = self.manager()
        device = manager.create(NAME)
        # 5556 is in use, so the next even port is chosen.
        self.assertEqual((device["id"], manager.list()), ("emulator-5558", [device]))
        create = next(c for c in self.sdk.calls if c[1:3] == ["create", "avd"])
        self.assertIn("/24.0/", create[0])
        self.assertEqual(create[3:], ["--name", NAME, "--package", "system-images;android-36;google_apis;x86_64",
                                      "--device", "pixel_9"])
        manager.delete(NAME)
        manager.delete(NAME)
        self.assertEqual((self.sdk.avds, self.sdk.running, manager.list()), (["Pixel_By_Hand"], {}, []))

    def test_a_busy_port_and_its_adb_port_are_skipped(self):
        self.assertEqual(self.manager(free=lambda port: port != 5559).create(NAME)["id"], "emulator-5560")

    def test_a_failed_boot_removes_the_device(self):
        self.sdk.booted = False
        with mock.patch.object(devices, "BOOT_S", 0), self.assertRaisesRegex(ValueError, "did not boot"):
            self.manager().create(NAME)
        self.assertEqual((self.sdk.avds, self.sdk.running), (["Pixel_By_Hand"], {}))

    def test_a_reused_port_and_pid_are_left_alone(self):
        manager = self.manager()
        serial = manager.create(NAME)["id"]
        self.sdk.running = {serial: "someone-else"}
        manager.delete(NAME)
        self.assertEqual(self.sdk.running, {serial: "someone-else"})
        self.assertFalse(any(c[0] == "kill" for c in self.sdk.calls))
        self.assertEqual(self.sdk.avds, ["Pixel_By_Hand"])

    def test_devices_made_by_hand_are_refused_before_any_command(self):
        for name in ("Pixel_By_Hand", "even-par-", "even-par-../x", "odd-par-x", ""):
            for act in (self.manager().create, self.manager().delete, Simulators(run=self.sdk.run).delete):
                with self.subTest(name=name), self.assertRaisesRegex(ValueError, "Refusing"):
                    act(name)
        self.assertEqual(self.sdk.calls, [])

    def test_a_leased_emulator_is_checked_through_its_pool_and_never_deleted(self):
        manager = self.manager("simlock adb")
        device = manager.leased("emulator-5570")
        self.assertEqual(self.sdk.calls[-1][:4], ["simlock", "adb", "-s", "emulator-5570"])
        with self.assertRaisesRegex(ValueError, "Refusing"):
            manager.delete(device["name"])
        with self.assertRaisesRegex(ValueError, "never a phone"):
            manager.leased("PHONE123")


class SimulatorTest(unittest.TestCase):
    def setUp(self):
        self.devices = [{"udid": "HAND", "name": "iPhone", "state": "Booted", "deviceTypeIdentifier": "type-17"}]
        self.fail_boot = False

    def run_simctl(self, args, *, stdin="", timeout=120):
        self.assertEqual(args[:2], ["xcrun", "simctl"])
        out, code, (command, *rest) = "", 0, args[2:]
        if command == "list":
            out = json.dumps({"devices": {"ios-27": self.devices}})
        elif command == "create":
            self.assertEqual(rest[1:], ["type-17", "ios-27"])
            self.devices.append({**self.devices[0], "udid": "NEW", "name": rest[0]})
            out = "NEW\n"
        elif command == "bootstatus":
            code = int(self.fail_boot)
        elif command == "delete":
            self.devices = [d for d in self.devices if d["udid"] != rest[0]]
        return subprocess.CompletedProcess(args, code, out, "")

    def test_create_list_and_delete(self):
        manager = Simulators(run=self.run_simctl)
        device = manager.create("even-par-a-ios1")
        self.assertEqual([d["id"] for d in manager.list()], [device["id"]])
        self.assertTrue(manager.leased("HAND")["leased"])
        manager.delete(device["name"])
        self.assertEqual([d["udid"] for d in self.devices], ["HAND"])

    def test_a_failed_boot_removes_the_simulator(self):
        self.fail_boot = True
        with self.assertRaisesRegex(ValueError, "bootstatus"):
            Simulators(run=self.run_simctl).create("even-par-a-ios1")
        self.assertEqual([d["udid"] for d in self.devices], ["HAND"])


if __name__ == "__main__":
    unittest.main()
