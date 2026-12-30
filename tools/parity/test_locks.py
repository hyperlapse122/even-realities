import os
import selectors
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from catalog import read_json
from locks import LockHeldError, acquire_lock


HOLDER = """
import sys
from pathlib import Path
from locks import acquire_lock

lock = acquire_lock(Path(sys.argv[1]), "device")
print("ready", flush=True)
if sys.argv[2] == "hold":
    sys.stdin.readline()
"""


class LocksTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="locks ' $ ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.receipt = self.root / "device.lock"

    def holder(self, mode):
        child = subprocess.Popen(
            [sys.executable, "-B", "-c", HOLDER, str(self.root), mode],
            cwd=Path(__file__).parent, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
        )

        def cleanup():
            if child.poll() is None:
                child.kill()
            child.communicate(timeout=5)

        self.addCleanup(cleanup)
        with selectors.DefaultSelector() as ready:
            ready.register(child.stdout, selectors.EVENT_READ)
            self.assertTrue(ready.select(timeout=5), "lock holder did not become ready")
            self.assertEqual(child.stdout.readline(), "ready\n")
        return child

    def test_live_process_blocks_at_once_and_reports_holder(self):
        child = self.holder("hold")
        with self.assertRaisesRegex(LockHeldError, rf"device: held by pid {child.pid}\b"):
            acquire_lock(self.root, "device")
        self.assertEqual(read_json(self.receipt)["pid"], child.pid)

    def test_reacquire_and_release_twice_does_not_remove_new_owner(self):
        lock = acquire_lock(self.root, "device")
        lock.release()
        self.assertFalse(self.receipt.exists())
        with acquire_lock(self.root, "device"):
            lock.release()
            self.assertEqual(read_json(self.receipt)["pid"], os.getpid())
        self.assertFalse(self.receipt.exists())

    def test_distinct_resources_do_not_block(self):
        with acquire_lock(self.root, "device") as device, acquire_lock(self.root, "build") as build:
            self.assertNotEqual(device.path, build.path)
            self.assertTrue(device.path.is_file() and build.path.is_file())

    def test_normal_exit_releases_without_a_manual_release(self):
        child = self.holder("exit")
        self.assertEqual(child.wait(timeout=5), 0)
        self.assertFalse(self.receipt.exists())
        with acquire_lock(self.root, "device"):
            self.assertEqual(read_json(self.receipt)["pid"], os.getpid())

    def test_killed_holder_can_be_replaced(self):
        child = self.holder("hold")
        child.kill()
        child.wait(timeout=5)
        self.assertEqual(read_json(self.receipt)["pid"], child.pid)
        with acquire_lock(self.root, "device"):
            self.assertEqual(read_json(self.receipt)["pid"], os.getpid())

    def test_stale_receipt_from_a_dead_pid_is_replaced(self):
        process = subprocess.Popen([sys.executable, "-B", "-c", "pass"])
        self.assertEqual(process.wait(timeout=5), 0)
        self.receipt.write_text(f'{{"pid": {process.pid}, "command": "old"}}', encoding="utf-8")
        with acquire_lock(self.root, "device"):
            self.assertEqual(read_json(self.receipt)["pid"], os.getpid())

    def test_stale_receipt_with_a_reused_pid_or_malformed_contents_is_replaced(self):
        for old in (f'{{"pid": {os.getpid()}, "startedAt": "2001-01-01", "command": "old"}}', "{"):
            with self.subTest(old=old):
                self.receipt.write_text(old, encoding="utf-8")
                with acquire_lock(self.root, "device"):
                    holder = read_json(self.receipt)
                    self.assertEqual(holder["pid"], os.getpid())
                    self.assertNotEqual(holder["command"], "old")
                self.assertFalse(self.receipt.exists())

    def test_wait_reports_holder_then_acquires_after_release(self):
        child = self.holder("hold")
        notices = []

        def notified(message):
            notices.append(message)
            child.stdin.write("\n")
            child.stdin.flush()

        with acquire_lock(self.root, "device", timeout=5, log=notified):
            self.assertEqual(read_json(self.receipt)["pid"], os.getpid())
        self.assertEqual(child.wait(timeout=5), 0)
        self.assertEqual(len(notices), 1)
        self.assertIn(f"waiting for device: held by pid {child.pid}", notices[0])

    def test_bounded_wait_fails_with_live_owner_intact(self):
        child = self.holder("hold")
        with self.assertRaisesRegex(LockHeldError, rf"held by pid {child.pid}\b"):
            acquire_lock(self.root, "device", timeout=0.04)
        self.assertEqual(read_json(self.receipt)["pid"], child.pid)
