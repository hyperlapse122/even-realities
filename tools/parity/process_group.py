"""Bounded supervision of approved local test runners on POSIX."""

import os
import selectors
import signal
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager, nullcontext
from errno import ENOSYS

from catalog import require
from process_identity import children, identity


def _seconds(value):
    require(type(value) in (int, float) and 0 <= value <= 86400,
            "Duration must be a number between 0 and 86400 seconds")
    return value


class RunnerInterrupted(SystemExit):
    def __init__(self, sig):
        super().__init__(128 + sig)
        self.signal = sig


@contextmanager
def runner_signals():
    """Let a main-thread entry point unwind its resources on SIGINT or SIGTERM."""
    def interrupt(sig, _frame):
        raise RunnerInterrupted(sig)

    handlers = {}
    try:
        for sig in (signal.SIGINT, signal.SIGTERM):
            handlers[sig] = signal.signal(sig, interrupt)
        yield
    finally:
        for sig, handler in handlers.items():
            signal.signal(sig, handler)


class ProcessGroup:
    """Own one runner. Drive it and its cancellation from the owning thread."""

    def __init__(self):
        self._child = None
        self._selector = None
        self._output = {}
        self._helpers = {}
        self._result = None

    def __enter__(self):
        return self

    def __exit__(self, _kind, error, _traceback):
        sig = error.signal if isinstance(error, RunnerInterrupted) else signal.SIGTERM
        self.stop(sig)

    def start(self, approved, runner, args=(), *, cwd=None, env=None, input_data=None):
        """Start a runner by name from a trusted name-to-absolute-path configuration."""
        if sys.platform not in ("darwin", "linux"):
            raise NotImplementedError("Matrix process groups require macOS or Linux")
        if not hasattr(os, "waitid") or not hasattr(os, "WNOWAIT"):
            raise RuntimeError("Use Python 3.11 or newer with waitid/WNOWAIT support")
        require(self._child is None, "Process group already started")
        require(isinstance(runner, str) and runner in approved, "Unsupported matrix executable")
        executable = os.fspath(approved[runner])
        require(isinstance(executable, str) and os.path.isabs(executable),
                "Approved executable must have an absolute path")
        require(isinstance(args, (list, tuple)) and
                all(isinstance(arg, str) and "\0" not in arg for arg in args),
                "Runner arguments must be a sequence of strings without NUL characters")
        require(input_data is None or isinstance(input_data, bytes), "Runner input must be bytes")

        self._selector = selectors.DefaultSelector()
        try:
            source_context = (nullcontext(subprocess.DEVNULL) if input_data is None
                              else tempfile.TemporaryFile())
            with source_context as source:
                if input_data is not None:
                    source.write(input_data)
                    source.seek(0)
                self._child = subprocess.Popen(
                    [executable, *args], cwd=cwd, env=env, start_new_session=True,
                    stdin=source, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                )
            for stream in (self._child.stdout, self._child.stderr):
                self._selector.register(stream, selectors.EVENT_READ)
                self._output[stream] = bytearray()
        except BaseException:
            if self._child is None:
                self._selector.close()
            else:
                self._signal_group(signal.SIGKILL)
                self._child.wait(timeout=1)
                self._close_streams()
                self._child = None
            self._output.clear()
            raise
        return self

    @property
    def pid(self):
        return None if self._child is None else self._child.pid

    @property
    def leader_exited(self):
        # Retain the wait status and reserve the ID until the streams reach EOF.
        return self._result is not None or (self.pid is not None and os.waitid(
            os.P_PID, self.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT,
        ) is not None)

    def _signal_group(self, sig):
        try:
            os.killpg(self.pid, sig)
        except ProcessLookupError:
            pass
        except PermissionError:
            # macOS can deny a signal when no remaining group member is signalable.
            pass

    def send_signal(self, sig=signal.SIGTERM):
        """Note the live runner's direct children, then signal its process group."""
        require(sig in (signal.SIGTERM, signal.SIGINT, signal.SIGKILL), "Invalid stop signal")
        if self._child is None or self._child.returncode is not None:
            return
        if not self.leader_exited:
            for pid in children(self.pid):
                noted = identity(pid)
                if noted is not None and noted[0] == self.pid:
                    self._helpers[pid] = noted[1]
        self._signal_group(sig)

    def kill_helpers(self):
        """Kill only noted helpers whose process identities still match."""
        for pid, started in self._helpers.items():
            fd = None
            try:
                if hasattr(os, "pidfd_open"):
                    try:
                        fd = os.pidfd_open(pid)
                    except OSError as error:
                        if error.errno != ENOSYS:
                            raise
                current = identity(pid)
                if current is None or current[1] != started:
                    continue
                if fd is not None:
                    signal.pidfd_send_signal(fd, signal.SIGKILL)
                else:
                    os.kill(pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            finally:
                if fd is not None:
                    os.close(fd)
        self._helpers.clear()

    def _drain(self, timeout, cancelled=None):
        deadline = time.monotonic() + timeout
        while not self.leader_exited or self._selector.get_map():
            if cancelled is not None and cancelled.is_set():
                raise InterruptedError("Matrix runner cancelled")
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise subprocess.TimeoutExpired(self._child.args, timeout)
            interval = min(remaining, 0.02)
            for key, _ in self._selector.select(interval):
                chunk = os.read(key.fd, 65536)
                if chunk:
                    self._output[key.fileobj].extend(chunk)
                else:
                    self._selector.unregister(key.fileobj)

    def _finish(self):
        child = self._child
        self._result = subprocess.CompletedProcess(
            child.args, child.wait(timeout=0), bytes(self._output[child.stdout]),
            bytes(self._output[child.stderr]),
        )
        self._close_streams()
        return self._result

    def _close_streams(self):
        self._selector.close()
        self._child.stdout.close()
        self._child.stderr.close()

    def wait(self, timeout, *, cancelled=None):
        """Collect the outcome. On timeout or cancellation stop and reap before raising."""
        timeout = _seconds(timeout)
        require(self._child is not None, "Process group has not started")
        if self._result is None:
            try:
                self._drain(timeout, cancelled)
            except (subprocess.TimeoutExpired, InterruptedError, KeyboardInterrupt):
                self.stop()
                raise
            self._finish()
        return self._result

    def stop(self, sig=signal.SIGTERM, *, grace=0.2):
        """Signal, allow a bounded grace period, force cleanup, and reap."""
        grace = _seconds(grace)
        if self._child is None or self._result is not None:
            self.kill_helpers()
            return self._result
        self.send_signal(sig)
        try:
            self._drain(grace)
        except subprocess.TimeoutExpired:
            pass
        finally:
            # The leader still reserves the group ID, even if it exited during grace.
            self._signal_group(signal.SIGKILL)
            self.kill_helpers()
        try:
            self._drain(1)
        except subprocess.TimeoutExpired:
            # An untracked detached process can still own a write end.
            if self.leader_exited:
                self._finish()
            raise
        return self._finish()
