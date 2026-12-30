"""Exercise the Android Activity in a host JVM, optionally against private Renode firmware."""
import argparse
import base64
from collections import Counter
from concurrent.futures import TimeoutError as FutureTimeout
from contextlib import contextmanager
from hashlib import sha256
from http.client import HTTPConnection
import json
import os
from pathlib import Path
import re
import selectors
import subprocess
import time
from urllib.parse import urlsplit
import xml.etree.ElementTree as ET

from channel import DriverChannel
from catalog import require
from evidence import decode_wire, _fields, _g2_matches, _proto_at

ROOT = Path(__file__).resolve().parents[2]
DRIVER = "dev.h82.evenrealities.example.MountedDriverTest"
PEERS = {"G2_RIGHT": ("g2_r", "g2"), "G2_LEFT": ("g2_l", "g2-left"), "R1": ("r1", "ring")}


@contextmanager
def process(args, **kwargs):
    child = subprocess.Popen(args, **kwargs)
    try:
        yield child
    finally:
        if child.poll() is None:
            child.terminate()
            try:
                child.wait(timeout=60)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()
                raise


def control(startup, method, params=None):
    if "control" in startup:
        return startup["control"](method, params or {})
    target = urlsplit(startup["controlUrl"])
    require(target.scheme == "http" and target.hostname == "127.0.0.1" and target.port
            and target.username is None and not target.fragment and not target.query and target.path in ("", "/"),
            "Expected a private firmware host")
    sock = HTTPConnection(target.hostname, target.port, timeout=45)
    try:
        sock.request("POST", "/command", json.dumps({"method": method, "params": params or {}}),
                     {"Authorization": "Bearer " + startup["controlToken"], "Content-Type": "application/json"})
        response = sock.getresponse()
        if method == "verify_exchange" and response.status == 400:
            detail = json.load(response).get("error", "")
            incomplete = re.search(r"incomplete exchange: auth=(true|false), G2=\{[\d, ]*\}, R1=\{[\d, ]*\}", detail)
            if incomplete:
                raise IncompleteExchange(incomplete.group())
            if "missing applied setting" in detail:
                raise IncompleteExchange("Missing a firmware echo for one or more settings")
            for reason in ("clock mismatch", "incomplete exchange", "missing applied setting",
                           "missing G2 time", "missing R1 time", "invalid R1 authentication",
                           "wrong command lens", "invalid G2 authentication", "missing integer",
                           "missing protobuf field", "requires the Renode firmware backend",
                           "G2 authentication is absent"):
                if reason in detail:
                    raise ValueError(f"Firmware validation failed: {reason}")
        require(response.status == 200, f"Firmware host rejected {method}")
        return json.load(response)
    finally:
        sock.close()


class IncompleteExchange(ValueError):
    """A READY state can precede the last notification in the controller's event log."""


def verify_exchange(startup, since, epoch, settings=False):
    deadline = time.monotonic() + 20
    while True:
        try:
            return control(startup, "verify_exchange", {"since": since, "unixSec": epoch, "settings": settings})
        except IncompleteExchange:
            if time.monotonic() >= deadline:
                raise
            time.sleep(0.3)


def wait_for_signout(startup, timeout=15):
    # The SDK enters IDLE before the bridge handles the last disconnect.
    deadline = time.monotonic() + timeout
    while control(startup, "snapshot")["g2"]["auth"] is not False:
        if time.monotonic() >= deadline:
            raise TimeoutError("G2 retained authentication after disconnect")
        time.sleep(0.15)


def error_category(command, tag="session-error"):
    # Only retain stable categories. Platform messages can include user input.
    text = command("read", tag).get("text")
    if not text:
        return None
    for phrase, category in (("g2_frame_parse", "malformed-frame"), ("another request is pending", "busy"),
                             ("timed out", "timeout"), ("not ready", "not-ready")):
        if phrase in text:
            return category
    return "other"


def page_ack(request, replies, updates=False):
    """The firmware's acceptance of a page's create request, or of the text written into a mounted page.

    Without a mounted page the text is refused before the create request is answered, so a refused
    text is no answer yet. The caller fails when neither is accepted in time.
    """
    command, field, code = (6, 10, 8) if updates else (1, 4, 0)
    key = _proto_at(request["payload"], [2])
    require(key is not None and key[0] == 0, "Missing EvenHub request ID")
    for reply in replies:
        if reply.get("seq", 0) <= request["seq"] or not _g2_matches(
            reply, {"g2": 224, "path": [2], "equals": key[1]}
        ):
            continue
        require(_g2_matches(reply, {"g2": 224, "command": command}), "Wrong EvenHub acknowledgement command")
        body = _proto_at(reply["payload"], [field])
        require(body is not None and body[0] == 2, "Missing EvenHub page acknowledgement")
        accepted = _fields(body[1]).get(1, (0, 0)) == (0, code)
        if updates and not accepted:
            return None
        require(accepted, "EvenHub page was rejected")
        return reply["seq"]
    return None


def check_application_writes(startup, command):
    """Associate each action with new ingress on the right lens, never an old session's writes."""
    observations = []

    def mark():
        return max((e["seq"] for e in control(startup, "events", {"limit": 100000})), default=0)

    def press(screen, target, service=None, fields=(), raw=None, page_text=None):
        cursor = mark()
        command("tap", target, screen=screen)
        deadline = time.monotonic() + 20
        while True:
            events = control(startup, "events", {"since": cursor, "limit": 100000})
            for frame in decode_wire(events):
                if frame.get("peer") != "g2_r" or frame.get("characteristic") != "5401":
                    continue
                if raw is not None:
                    if bytes.fromhex(frame.get("hex", "")) != raw:
                        continue
                elif not _g2_matches(frame, {"g2": service}) or not all(
                    _g2_matches(frame, {"g2": service, "path": path, "equals": value}) for path, value in fields
                ):
                    continue
                ack = None
                if page_text:
                    # The firmware drops a create request while the previous text page is mounted.
                    updates = _g2_matches(frame, {"g2": 224, "command": 5, "field": 9})
                    if not updates and not _g2_matches(frame, {"g2": 224, "command": 0, "field": 3}):
                        continue
                    if page_text.encode("utf-8") not in frame["payload"]:
                        continue
                    ack = page_ack(frame, decode_wire(events, "wire_out"), updates)
                    if ack is None:
                        continue
                observations.append({"action": target, "sequence": frame["seq"], "pageAck": ack,
                                     "visibleSessionError": error_category(command),
                                     "service": service, "verifiedFields": len(fields),
                                     "exactBytes": len(raw) if raw is not None else None})
                return
            if time.monotonic() >= deadline:
                services = [f.get("service", f["kind"]) for f in decode_wire(events)]
                raise TimeoutError(f"No matching G2 write after {target}, observed services {services}")
            # Advance the test looper while asynchronous SDK work is pending.
            command("read", target)
            time.sleep(0.2)

    command("tap", "navigate-up")
    command("tap", "settings-units-toggle", screen="/more/settings")
    units = "/more/settings/units"
    cursor = mark()
    for name, code in [("language", 8), ("dashboard-autoclose", 65365), ("unit", 1), ("distance", 1),
                       ("time", 1), ("date", 2), ("temperature", 2)]:
        command("tap", f"settings-{name}", screen=units)
        command("tap", f"settings-{name}-{code}")
    drafts = decode_wire(control(startup, "events", {"since": cursor, "limit": 100000}))
    require(not any(_g2_matches(frame, {"g2": 32}) or _g2_matches(
        frame, {"g2": 9, "path": [3, 9]}) for frame in drafts), "Editing a draft wrote to the glasses")
    press(units, "action-settings-g2-apply-language", 32, [([3, 1], 8)])
    press(units, "action-settings-g2-set-dashboard-auto-close", 32, [([4, 1], 65365)])
    press(units, "action-settings-g2-set-universe", 9, [([3, 9, k], v) for k, v in enumerate([1, 1, 1, 2, 2], 1)])
    command("tap", "tab-/ai")
    press("/ai", "action-ai-g2-even-ai-send-event", 7, [([1], 8), ([10, 1], 1)])
    require(command("read", "ai-request-status").get("text") == "Request queued; waiting for glasses events.",
            "AI request did not report successful submission")
    command("tap", "tab-/")
    command("tap", "home-send", screen="/")
    press("/more/tools/send-text", "action-tools-send-text-to-glasses", 224,
          page_text="Hello from the companion app.")
    command("tap", "tab-/more")
    command("tap", "tab-console", screen="/more")
    console = "/more/console"
    command("type", "console-page-text", text="Test page", screen=console)
    press(console, "action-console-g2-even-hub-show", 224, page_text="Test page")
    raw = bytes.fromhex("aa 21 01 0c 01 01 0a 03 08 b0 0b")
    command("type", "console-raw-hex-input", text=raw.hex(" "), screen=console)
    press(console, "action-console-g2-send-raw", raw=raw)
    command("tap", "tab-/apps")
    command("tap", "apps-section-tab-dashboard", screen="/apps")
    press("/apps/dashboard", "action-glassapps-g2-request-sync-info", 13)
    return observations


def run_driver(android, env, output, log, offline, startup=None):
    cli = ["./gradlew", "--max-workers=2"]
    if offline:
        cli.append("--offline")
    cli.extend([":app:testDebugUnitTest", "--tests", DRIVER, "--rerun"])
    actions = []
    with DriverChannel() as channel, process(
        cli, cwd=android, env=dict(env, EVEN_MATRIX_DRIVER=channel.url), stdout=log, stderr=subprocess.STDOUT
    ) as child:
        def command(op, target=None, *, expect=True, **arguments):
            payload = {"op": op, **arguments}
            if target is not None:
                payload["target"] = target
            future = channel.send(payload)
            deadline = time.monotonic() + (240 if not actions else 45)
            while True:
                try:
                    result = future.result(timeout=0.2)
                    break
                except FutureTimeout:
                    if child.poll() is not None or time.monotonic() >= deadline:
                        raise RuntimeError(f"Driver stopped or timed out at {op} {target}. Inspect the local Gradle log.")
            require(result.get("ok") is expect, f"{op} {target} returned {result.get('error', 'unexpected result')}")
            if op != "read":
                actions.append({"op": op, "target": target, "ok": expect})
            return result

        def wait_for(target, screen, value=None, timeout=120):
            deadline = time.monotonic() + timeout
            while True:
                reply = command("read", target, screen=screen)
                if value is None and reply.get("enabled") is True or value and reply.get("text") == value:
                    return
                if time.monotonic() >= deadline:
                    raise TimeoutError(f"Timed out at {target}, expected {value or 'enabled'}")
                time.sleep(0.15)

        require(command("read", "missing-element").get("text") is None, "Missing node was reported")
        command("tap", "missing-element", expect=False)
        command("tap", "open-/connection")
        command("screenshot", expect=False)
        if startup:
            wait_for("connection-locked", "/connection", "This build uses a fixed connection.")
            for target in ["bridge-url", "bridge-token", "use-emulator", "connection-use-hardware"]:
                require("enabled" not in command("read", target), "Locked build exposed a connection choice")
            command("tap", "connection-close")
            wait_for("connection-kind", "/more/devices", "Firmware emulator")
        else:
            wait_for("bridge-url", "/connection")
            address = "ws://127.0.0.1:47811/"
            command("type", "bridge-url", text=address)
            require(command("read", "bridge-url").get("text") == address, "Address edit did not take effect")
            command("tap", "use-emulator", expect=False)
            command("type", "bridge-token", text="private draft")
            require(command("read", "bridge-token").get("text") is None, "Password content exposed")
        command("tap", "tab-/")
        command("tap", "home-note", screen="/")
        command("tap", "note-save", screen="/apps/note", expect=False)
        command("type", "note-draft", text="Local draft", screen="/apps/note")
        require(command("read", "note-draft").get("text") == "Local draft", "Draft edit did not take effect")
        command("tap", "tab-/")
        if startup:
            screen = "/more/devices"
            command("tap", "home-devices", screen="/")
            wait_for("connection-kind", screen, "Firmware emulator")
            command("tap", "action-devices-start-scan", screen=screen)
            for _, suffix in PEERS.values():
                wait_for("action-devices-connect-" + suffix, screen)
            command("tap", "action-devices-stop-scan", screen=screen)

            def connect_all():
                # Use disjoint event windows. A previous connection must not satisfy a retry.
                previous = control(startup, "events", {"limit": 100000})
                since = max((event["seq"] for event in previous), default=0)
                epoch = command("read", "connection-kind", screen=screen)["unixSec"]
                for _, suffix in PEERS.values():
                    command("tap", "action-devices-connect-" + suffix, screen=screen)
                for role in PEERS:
                    wait_for("phase-" + role, screen, "READY")
                # The Activity releases its peers on teardown. Take this snapshot before done.
                exchange = verify_exchange(startup, since, epoch)
                report = summarize({"status": control(startup, "status"), "snapshot": control(startup, "snapshot"),
                                    "events": control(startup, "events", {"since": since, "limit": 100000})})
                report["exchange"] = exchange
                return report, since, epoch

            live, _, _ = connect_all()
            # Before silent mode is set: the firmware opens no page while it is on.
            command("tap", "tab-/")
            command("tap", "home-display", screen="/")
            live["appWrites"] = check_application_writes(startup, command)
            command("tap", "tab-/")
            command("tap", "home-devices", screen="/")
            for _, suffix in reversed(list(PEERS.values())):
                command("tap", "action-dashboard-disconnect-" + suffix, screen=screen)
            for role in PEERS:
                wait_for("phase-" + role, screen, "IDLE")
            wait_for_signout(startup)
            for _, suffix in PEERS.values():
                wait_for("action-devices-connect-" + suffix, screen)
            live["reconnect"], since, epoch = connect_all()
            command("tap", "tab-/")
            command("tap", "home-display", screen="/")
            command("tap", "action-settings-g2-set-brightness", screen="/more/settings/brightness")
            command("tap", "navigate-up")
            command("tap", "settings-wear-toggle", screen="/more/settings")
            for target in ["action-settings-g2-set-silent-mode", "action-settings-g2-set-wear-detection"]:
                command("tap", target, screen="/more/settings/wear")
            live["settings"] = verify_exchange(startup, since, epoch, settings=True)
            live["settingsError"] = error_category(command)
            command("tap", "tab-/")
            command("tap", "home-devices", screen="/")
            for role in PEERS:
                wait_for("phase-" + role, screen, "READY")
            live["finalErrors"] = {role: error_category(command, "link-error-" + role) for role in PEERS}
            live["finalErrors"]["session"] = error_category(command)
            outgoing = decode_wire(control(startup, "events", {"since": since, "limit": 100000}), "wire_out")
            live["invalidReplies"] = [{"seq": f.get("seq"), "peer": f["peer"],
                                       "reason": f["error"], "bytes": len(f.get("hex", "")) // 2}
                                      for f in outgoing if f["kind"] == "undecoded"]
        image = base64.b64decode(command("screenshot")["png"], validate=True)
        require(image.startswith(b"\x89PNG\r\n\x1a\n"), "Invalid capture")
        (output / "mounted.png").write_bytes(image)
        command("done")
        require(child.wait(timeout=120) == 0, "Gradle failed after the last command")
    report = android / "app/build/test-results/testDebugUnitTest" / f"TEST-{DRIVER}.xml"
    tests = ET.parse(report).getroot()
    require(all(tests.get(key) == str(n) for key, n in
                [("tests", 1), ("skipped", 0), ("failures", 0), ("errors", 0)]), "Driver test did not pass")
    report = {"commands": actions, "screenshotSha256": sha256(image).hexdigest()}
    if startup:
        report["firmware"] = live
    return report


def summarize(evidence):
    require(evidence["status"]["backend"] == "renode" and evidence["status"]["executes_firmware"] is True,
            "Missing real firmware backend")
    require(evidence["snapshot"]["g2"]["auth"] is True, "Missing authenticated firmware snapshot")
    counts = Counter()
    for event in evidence["events"]:
        kind = event["kind"]
        if kind not in ("wire_in", "wire_out"):
            continue
        data = event["data"]
        characteristic = {
            "g2_r": ("5401", "5402"),
            "g2_l": ("5401", "5402"),
            "r1": ("BAE80012", "BAE80013"),
        }.get(data["peer"])
        if not characteristic or data["characteristic"] != characteristic[kind == "wire_out"]:
            continue
        raw = bytes.fromhex(data["hex"])
        require(raw and len(raw) == data["length"], "Invalid frame size")
        counts[data["peer"], kind] += 1
    expected = [(peer, kind) for peer, _ in PEERS.values() for kind in ("wire_in", "wire_out")]
    require(all(counts[key] for key in expected), "Missing a peer or wire direction")
    return {"g2Authenticated": True, "ready": list(PEERS),
            "frames": {f"{peer}.{kind}": counts[peer, kind] for peer, kind in expected}}


def run(options):
    output = options.output.resolve()
    output.mkdir(parents=True, exist_ok=False, mode=0o700)
    env = {k: v for k, v in os.environ.items() if k not in ("EVEN_EMULATOR_WS_URL", "EVEN_EMULATOR_TOKEN")}
    with (output / "gradle.log").open("xb") as log:
        if options.host:
            # The private folder keeps what the glasses did when a step fails.
            capture = output / "events.json"
            with process([options.host.resolve(), "--stop-with-stdin", "--evidence-file", capture],
                         stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log) as host:
                with selectors.DefaultSelector() as selector:
                    selector.register(host.stdout, selectors.EVENT_READ)
                    require(selector.select(timeout=150), "Firmware startup timed out")
                startup = json.loads(host.stdout.readline())
                env.update(EVEN_EMULATOR_WS_URL=startup["url"].rstrip("/") + "/", EVEN_EMULATOR_TOKEN=startup["token"])
                report = run_driver(options.android, env, output, log, options.offline, startup)
            require(host.returncode == 0, "Host failed to close cleanly")
            report["afterTeardown"] = {"g2Authenticated": json.loads(capture.read_text())["snapshot"]["g2"]["auth"]}
            require(report["afterTeardown"]["g2Authenticated"] is False, "Activity did not release G2")
        else:
            report = run_driver(options.android, env, output, log, options.offline)
    report["environment"] = "Robolectric, Android API 34, desktop JVM"
    (output / "report.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="new private directory for this run")
    parser.add_argument("--android", type=Path, default=ROOT / "android")
    parser.add_argument("--host", type=Path, help="even-test-host binary for the firmware run")
    parser.add_argument("--offline", action="store_true", help="use Gradle offline")
    run(parser.parse_args())
