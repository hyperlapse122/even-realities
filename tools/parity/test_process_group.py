import os
import signal
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from threading import Event
from time import monotonic
from unittest.mock import patch

from process_group import ProcessGroup
from process_identity import identity


APPROVED = {"python3": sys.executable, "bash": shutil.which("bash")}
HELPER = """
import os, signal, sys
from pathlib import Path

signal.alarm(10)
if sys.argv[2] == "ignore":
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
Path(sys.argv[1]).write_text(str(os.getpid()))
signal.pause()
"""
RUNNER = """
import signal, subprocess, sys

signal.alarm(10)
mode, helper, ready = sys.argv[1:]
subprocess_options = {"start_new_session": mode == "detached"}
with_child = subprocess.Popen(
    [sys.executable, "-I", helper, ready, "ignore" if mode == "detached" else "term"],
    **subprocess_options,
)
if mode != "exit":
    with_child.wait()
"""


class ProcessGroupTest(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="matrix test ' $ ")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.ready = self.root / "ready"
        self.runner = self.root / "runner.py"
        self.helper = self.root / "helper.py"
        self.runner.write_text(RUNNER)
        self.helper.write_text(HELPER)

    def until(self, condition):
        deadline = monotonic() + 3
        tick = Event()
        while monotonic() < deadline:
            value = condition()
            if value:
                return value
            tick.wait(0.01)
        self.fail("Fixture did not reach its readiness condition in three seconds")

    def start(self, group, mode):
        group.start(APPROVED, "python3", ["-I", str(self.runner), mode, str(self.helper), str(self.ready)])

        def ready():
            try:
                return int(self.ready.read_text())
            except (FileNotFoundError, ValueError):
                return None

        return self.until(ready)

    def test_rejects_overrides_and_malformed_arguments_before_launch(self):
        with ProcessGroup() as child:
            for runner, args in [("/bin/bash", []), ("python3", "literal"), ("python3", [1]),
                                 ("python3", ["nul\0"]), (False, [])]:
                with self.subTest(runner=runner, args=args):
                    with self.assertRaises(ValueError):
                        child.start(APPROVED, runner, args)
                    self.assertIsNone(child.pid)
            with self.assertRaisesRegex(ValueError, "absolute"):
                child.start({"python3": "python3"}, "python3")
            with self.assertRaises(ValueError):
                child.start(APPROVED, "python3", input_data="not bytes")
            self.assertIsNone(child.pid)

    def test_pinned_executables_ignore_the_child_path(self):
        shell = self.root / "test.sh"
        shell.write_text("printf '%s' \"$1\"")
        commands = {
            "python3": ["-I", "-c", "import sys; print(sys.argv[1], end='')"],
            "bash": [str(shell)],
        }
        for runner, args in commands.items():
            with self.subTest(runner=runner), ProcessGroup() as child:
                literal = "a; $(no execution) *"
                child.start(APPROVED, runner, [*args, literal], env={"PATH": ""})
                result = child.wait(3)
                self.assertEqual((result.returncode, result.stdout), (0, literal.encode()))

    def test_signal_reaches_descendant_of_blocked_runner(self):
        with ProcessGroup() as child:
            child.start(APPROVED, "python3", [
                "-I", str(self.runner), "blocking", str(self.helper), str(self.ready),
            ])

            def ready_pid():
                try:
                    return int(self.ready.read_text())
                except (FileNotFoundError, ValueError):
                    return None

            helper = self.until(ready_pid)
            beginning = monotonic()
            child.send_signal()
            child.wait(3)
            self.assertLess(monotonic() - beginning, 3)
            self.until(lambda: identity(helper) is None)

    def test_signal_reaches_group_after_runner_exits_while_pipes_remain_open(self):
        with ProcessGroup() as child:
            helper = self.start(child, "exit")
            self.until(lambda: child.leader_exited)
            self.assertIsNotNone(identity(helper))
            child.send_signal()
            self.assertEqual(child.wait(3).returncode, 0)
            self.until(lambda: identity(helper) is None)

    def test_kills_noted_detached_helper_and_preserves_unrelated_process(self):
        with ProcessGroup() as other, ProcessGroup() as child:
            other.start(APPROVED, "python3", ["-I", "-c", "import signal; signal.alarm(10); signal.pause()"])
            helper = self.start(child, "detached")
            self.assertEqual(os.getpgid(helper), helper)
            child.kill_helpers()
            self.assertIsNotNone(identity(helper))
            child.send_signal()
            self.until(lambda: child.leader_exited)
            self.assertIsNotNone(identity(helper))
            child.kill_helpers()
            self.assertEqual(child.wait(3).returncode, -signal.SIGTERM)
            self.until(lambda: identity(helper) is None)
            self.assertFalse(other.leader_exited)

    def test_closed_child_does_not_send_signals(self):
        with ProcessGroup() as child:
            child.start(APPROVED, "python3", ["-I", "-c", "pass"])
            self.assertEqual(child.wait(3).returncode, 0)
            with patch("process_group.os.killpg", side_effect=AssertionError("closed group signalled")):
                child.send_signal()
                child.stop()

    def test_failed_spawn_has_no_group_to_signal(self):
        with ProcessGroup() as child:
            child.send_signal()
            with self.assertRaises(FileNotFoundError):
                child.start(APPROVED, "python3", cwd=self.root / "absent")
            with patch("process_group.os.killpg", side_effect=AssertionError("missing group signalled")):
                child.send_signal()
                child.stop()

    def test_timeout_reaps_runner_and_preserves_captured_failure(self):
        with ProcessGroup() as child:
            helper = self.start(child, "detached")
            beginning = monotonic()
            with self.assertRaises(subprocess.TimeoutExpired):
                child.wait(0.03)
            self.assertLess(monotonic() - beginning, 2)
            self.assertEqual(child.wait(0).returncode, -signal.SIGTERM)
            self.until(lambda: identity(helper) is None)

        with ProcessGroup() as child:
            child.start(APPROVED, "python3", ["-I", "-c",
                        "import sys; print('output'); sys.exit('failure')"])
            result = child.wait(3)
            self.assertEqual((result.returncode, result.stdout, result.stderr),
                             (1, b"output\n", b"failure\n"))

    def test_cancellation_forces_a_stubborn_group_to_stop(self):
        with ProcessGroup() as child:
            child.start(APPROVED, "python3", ["-I", str(self.helper), str(self.ready), "ignore"])
            self.until(self.ready.is_file)
            cancelled = Event()
            cancelled.set()
            with self.assertRaisesRegex(InterruptedError, "cancelled"):
                child.wait(3, cancelled=cancelled)
            self.assertEqual(child.wait(0).returncode, -signal.SIGKILL)

    def test_sigterm_runs_exit_cleanup_before_releasing_runner_lock(self):
        holder = self.root / "holder.py"
        holder.write_text("""
import atexit, signal, sys
from pathlib import Path

sys.path.insert(0, sys.argv[1])
from locks import acquire_lock
from process_group import runner_signals

directory = Path(sys.argv[2])
with runner_signals():
    lock = acquire_lock(directory, "device")
    atexit.register(lambda: print("cleanup saw lock", lock.path.exists(), flush=True))
    (directory / "ready").touch()
    signal.alarm(10)
    signal.pause()
""")
        with ProcessGroup() as child:
            child.start(APPROVED, "python3", [
                "-I", str(holder), str(Path(__file__).resolve().parent), str(self.root),
            ])
            self.until(self.ready.is_file)
            child.send_signal()
            result = child.wait(3)
            self.assertEqual(result.returncode, 143)
            self.assertEqual(result.stdout, b"cleanup saw lock True\n")
            self.assertFalse((self.root / "device.lock").exists())

    def test_invalid_duration_does_not_consume_runner(self):
        with ProcessGroup() as child:
            child.start(APPROVED, "python3", ["-I", "-c", "pass"])
            for duration in (-1, True, float("inf"), float("nan"), "1"):
                with self.subTest(duration=duration), self.assertRaises(ValueError):
                    child.wait(duration)
            self.assertEqual(child.wait(3).returncode, 0)
