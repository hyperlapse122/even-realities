"""Exclusive locks for cooperating processes on a local POSIX filesystem."""

import atexit
import fcntl
import json
import math
import os
import re
import sys
import tempfile
import time
from pathlib import Path
from threading import Event

from catalog import read_json, require


class LockHeldError(RuntimeError):
    pass


class ResourceLock:
    def __init__(self, guard, path):
        self._guard = guard
        self._pid = os.getpid()
        self.path = path
        atexit.register(self.release)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.release()

    def release(self):
        if self._guard.closed:
            return
        atexit.unregister(self.release)
        try:
            if os.getpid() == self._pid:
                self.path.unlink(missing_ok=True)
        finally:
            self._guard.close()


def _holder(path):
    try:
        owner = read_json(path)
        return f"held by pid {owner['pid']} ({owner['command']})"
    except (OSError, ValueError, KeyError, TypeError):
        return "held by another process"


def acquire_lock(directory, name, *, timeout=0, log=None):
    """Acquire a named resource, optionally waiting up to timeout seconds."""
    require(re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", name), f"Invalid resource name {name!r}")
    require(math.isfinite(timeout) and timeout >= 0, "Lock timeout must be finite and nonnegative")
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{name}.lock"
    # Keep the guard inode stable. Removing it could split concurrent contenders.
    guard = (directory / f"{name}.guard").open("ab")
    deadline = time.monotonic() + timeout
    notified = False
    try:
        while True:
            try:
                fcntl.flock(guard, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                holder = _holder(path)
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise LockHeldError(f"{name}: {holder}") from None
                if log is not None and not notified:
                    log(f"waiting for {name}: {holder}")
                    notified = True
                Event().wait(min(0.02, remaining))

        pending = tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=directory, delete=False)
        try:
            with pending:
                json.dump({"pid": os.getpid(), "command": Path(sys.argv[0]).name}, pending)
                pending.write("\n")
            os.replace(pending.name, path)
        finally:
            Path(pending.name).unlink(missing_ok=True)
        return ResourceLock(guard, path)
    except BaseException:
        guard.close()
        raise
