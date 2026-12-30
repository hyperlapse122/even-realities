"""Use the GPUI workbench as the firmware host of an action run.

The workbench's driver build answers one request file at a time from the session its window shows,
and takes clicks on stdin. `live.py --workbench` runs the app against it and saves its window
after each action.
"""

from contextlib import contextmanager
import json
import os
from pathlib import Path
import selectors
import signal
import subprocess
import sys
import tempfile
import time

from catalog import decode_json, require

ROOT = Path(__file__).resolve().parents[2]
PNG = b"\x89PNG\r\n\x1a\n"
# Nothing but a hang takes this long, so it never decides whether an action passes.
STALL_S = 300
PAGE = 2000


class Session:
    """Requests to the workbench's session. Each answer carries its request's ID."""

    def __init__(self, directory, alive=lambda: True, stall=STALL_S):
        self.directory, self.alive, self.stall = directory, alive, stall
        self.last = 0

    def ask(self, op, **params):
        self.last += 1
        answer = self.directory / f"response-{self.last}"
        outgoing = self.directory / "outgoing"
        outgoing.write_text(json.dumps({**params, "op": op, "id": self.last}), encoding="utf-8")
        outgoing.replace(self.directory / "request")
        deadline = time.monotonic() + self.stall
        while not answer.exists():
            require(self.alive(), "The workbench stopped")
            require(time.monotonic() < deadline, f"The workbench did not answer {op}")
            time.sleep(0.005)
        data = answer.read_bytes()
        answer.unlink()
        if op == "lens" and data.startswith(PNG):
            return data
        result = decode_json(data.decode("utf-8"), "workbench answer")
        if isinstance(result, dict) and "matrixError" in result:
            raise ValueError(f"The workbench refused {op}: {result['matrixError']}")
        return result

    def events(self, since=0, limit=PAGE):
        """The workbench answers at most one page at a time."""
        events = []
        while len(events) < limit:
            page = self.ask("events", since=events[-1]["seq"] if events else since)
            events += page
            if len(page) < PAGE:
                break
        return events[:limit]


class Workbench:
    def __init__(self, session, child, output):
        self.session, self.child, self.output = session, child, output

    def drive(self, command):
        self.child.stdin.write(command.encode() + b"\n")
        self.child.stdin.flush()
        with selectors.DefaultSelector() as selector:
            selector.register(self.child.stdout, selectors.EVENT_READ)
            require(selector.select(STALL_S), f"The workbench did not finish {command}")
        line = self.child.stdout.readline()
        require(line, "The workbench stopped. See host.log")
        reply = decode_json(line.decode("utf-8"), "workbench driver reply")
        require(reply.get("ok") is True, f"{command}: {line.decode().strip()}")
        return reply

    def control(self, method, params):
        """The controls of `even-test-host` that an action run uses."""
        if method == "inject":
            kind = params["kind"]
            require(params["device"] == "g2" and kind in ("battery", "hey_even"), f"Cannot inject {params}")
            if kind == "hey_even":
                return self.drive("click id:hey-even")
            return self.session.ask("battery", payload=params["payload"])
        if method == "events":
            return self.session.events(**params)
        return self.session.ask({"bridge_commands": "commands"}.get(method, method), **params)

    def capture(self, name):
        """The real window, with the ring's readings in view."""
        path = self.output / name
        self.drive("wait 1100")
        readings = self.drive("find id:ring-readings")
        require(readings["count"] == 1 and readings["elements"][0]["visible"], "The ring readings are not visible")
        if sys.platform == "linux":
            directory = self.session.directory
            env = {**os.environ, "DISPLAY": ":" + (directory / "display").read_text().strip(),
                   "PATH": (directory / "path").read_text().strip()}
            find = ["xdotool", "search", "--onlyvisible", "--limit", "1", "--name", "^Even G2$"]
            window = subprocess.run(find, env=env, capture_output=True, text=True, timeout=STALL_S).stdout.strip()
            require(window, "The workbench window is missing")
            subprocess.run(["import", "-window", window, str(path)], env=env, check=True, timeout=STALL_S)
        else:
            self.drive(f"screenshot {path}")
        data = path.read_bytes()
        require(len(data) > 1000 and data.startswith(PNG), "The workbench capture is not a picture")
        return name


@contextmanager
def workbench(binary, output, log):
    """Start the workbench with its own display and session."""
    with tempfile.TemporaryDirectory(prefix="matrix-gpui-") as temporary:
        env = {**os.environ, "EVEN_G2_DUAL_FIRMWARE": "1", "EVEN_G2_OTA_REBOOT": "1",
               "GPUI_MATRIX_DIR": temporary}
        # Its own process group, because a shell and an X server stand between us and the window.
        child = subprocess.Popen(
            ["bash", ROOT / "scripts/emulator/gpui-display.sh", Path(binary).resolve(), "--seed", "7",
             "--bridge", "loopback", "--bridge-port", "0"],
            cwd=ROOT, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log, bufsize=0,
            start_new_session=True)
        try:
            host = Workbench(Session(Path(temporary), lambda: child.poll() is None), child, output)
            deadline = time.monotonic() + STALL_S
            while True:
                ready = host.drive("find id:touch-double")
                if ready["count"] == 1 and not ready["elements"][0]["disabled"]:
                    break
                require(time.monotonic() < deadline, "The workbench controls are not ready")
                host.drive("wait 500")
            yield {**host.session.ask("startup"), "control": host.control, "capture": host.capture}
        finally:
            for sig in (signal.SIGTERM, signal.SIGKILL):
                try:
                    os.killpg(child.pid, sig)
                except ProcessLookupError:
                    pass
                try:
                    child.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    continue
            child.stdin.close()
            child.stdout.close()
