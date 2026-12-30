"""Identify a runner's direct children by parent PID and kernel start time."""

import ctypes
import os
import sys
from pathlib import Path


if sys.platform == "darwin":
    class _BsdInfo(ctypes.Structure):
        # The leading fields are uint32_t, apart from two fixed-width names.
        _fields_ = [
            ("flags", ctypes.c_uint32), ("status", ctypes.c_uint32),
            ("exit_status", ctypes.c_uint32), ("pid", ctypes.c_uint32),
            ("parent", ctypes.c_uint32), ("credentials", ctypes.c_uint32 * 7),
            ("command", ctypes.c_char * 16), ("name", ctypes.c_char * 32),
            ("file_and_group_data", ctypes.c_uint32 * 6),
            ("start_sec", ctypes.c_uint64), ("start_usec", ctypes.c_uint64),
        ]

    _libproc = ctypes.CDLL("/usr/lib/libproc.dylib")
    _libproc.proc_pidinfo.argtypes = (
        ctypes.c_int, ctypes.c_int, ctypes.c_uint64, ctypes.c_void_p, ctypes.c_int,
    )
    _libproc.proc_listchildpids.argtypes = (ctypes.c_int, ctypes.c_void_p, ctypes.c_int)


def children(parent):
    if sys.platform == "darwin":
        # proc_listchildpids reports the required bytes when called without a buffer.
        size = _libproc.proc_listchildpids(parent, None, 0)
        if size <= 0:
            return set()
        pids = (ctypes.c_int * (size // ctypes.sizeof(ctypes.c_int) + 16))()
        count = _libproc.proc_listchildpids(parent, pids, ctypes.sizeof(pids))
        return {pid for pid in pids[:max(count, 0)] if pid > 0}

    pids = set()
    try:
        for task in Path(f"/proc/{parent}/task").iterdir():
            try:
                pids.update(int(pid) for pid in (task / "children").read_text().split())
            except OSError:
                continue
    except OSError:
        pass
    return pids


def identity(pid):
    """Return (parent, start time) for a live PID or None if its identity is unknown."""
    if sys.platform == "darwin":
        proc = _BsdInfo()
        size = ctypes.sizeof(proc)
        if (_libproc.proc_pidinfo(pid, 3, 0, ctypes.byref(proc), size) == size
                and proc.pid == pid and proc.status != 5):  # PROC_PIDTBSDINFO, SZOMB
            return proc.parent, (proc.start_sec, proc.start_usec)
        return None

    try:
        # comm can contain spaces and parentheses. Fields after it start at field 3.
        fields = Path(f"/proc/{pid}/stat").read_bytes().rsplit(b")", 1)[1].split()
        if fields[0] != b"Z":
            return int(fields[1]), int(fields[19])
    except (OSError, IndexError, ValueError):
        pass
    return None
