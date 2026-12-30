"""Exercise the native app on a virtual device against private Renode firmware.

Every expectation about bridge commands, wire frames, firmware logs and firmware state comes
unchanged from the original plan. Only the controls to use and the words to look for are native:
`docs/migration/parity/native-ui.json` holds those, for both platforms.
"""

import argparse
import base64
from concurrent.futures import TimeoutError as FutureTimeout
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import secrets
import selectors
import subprocess
import sys
import time
from urllib.parse import urlsplit

from catalog import PARITY, Catalog, plan_for, read_json, require
from channel import DriverChannel
from evidence import Window, _matches
from gpui import workbench
from matrix_runner import filter_actions
from mounted import control, process
from report import OUTCOMES, Report

ROOT = Path(__file__).resolve().parents[2]
APP = "dev.h82.evenrealities.example"
NATIVE_UI = PARITY / "native-ui.json"
DEFAULT_S, LINK_S, FIRMWARE_S, SETTLE_S = 8, 30, 45, 1
# The SDK ends every request by its own limit, which follows the clock of the emulated firmware.
# On a computer that runs several matrices that clock can be more than 20 times slower than this one.
ANSWER_S = 900
RAW_WIRE = ("g2", "r1", "raw", "state", "drew", "restarted")
LINKS = {"g2": ("G2_RIGHT", "g2"), "g2-left": ("G2_LEFT", "g2-left"), "ring": ("R1", "ring")}
UI_KEYS = {"screen", "prerequisites", "steps", "tap", "then", "ui", "android", "ios", "note"}
UPDATES = {f"action-glassapps-{name}" for name in ("r1-firmware-update-latest", "g2-firmware-update-latest", "clear-ota-state")}


def renamed(value, names):
    """Swap the shared name of a control for the platform's own, wherever a plan names one."""
    if isinstance(value, dict):
        return {k: renamed(v, names) for k, v in value.items()}
    if isinstance(value, list):
        return [renamed(v, names) for v in value]
    return names.get(value, value) if isinstance(value, str) else value


def native_plan(entry, action, native, platform):
    """Replace only how the original plan operates and reads the screen."""
    plan = plan_for(entry, platform, True)
    names = native.get("controls", {}).get(platform, {})
    own = native["actions"].get(entry["action"], {})
    own = renamed({**own, **own.get(platform, {})}, names)
    require(own.keys() <= UI_KEYS, f"{entry['action']} has unknown native plan keys")
    wanted_ui = [e for e in plan["expect"] if "ui" in e]
    raw = [e for e in plan["expect"] if "ui" not in e]
    ui = own.get("ui", [{"ui": "action-status", "contains": native["accepted"]}])
    require(ui or not wanted_ui, f"{entry['action']} needs a native UI expectation")
    require(all("ui" in e for e in ui), f"{entry['action']} may only replace UI expectations")
    tap = own.get("tap", entry["action"] if plan["tap"] else False)
    require(bool(tap) or not plan["tap"], f"{entry['action']} must operate its control")
    return {**plan, "expect": raw + ui, "screen": own.get("screen", action["screen"]), "tap": tap,
            "prerequisites": own.get("prerequisites", [s for s in plan.get("prerequisites", []) if "ensure" in s]),
            "steps": own.get("steps", [s for s in plan.get("steps", []) if "ensure" in s]),
            "then": own.get("then", [])}


class Evidence:
    """An append-only copy of the firmware host's events and bridge commands."""

    def __init__(self, startup, heartbeats):
        self.startup = startup
        self.heartbeats = heartbeats
        self.events, self.commands = [], []

    def refresh(self):
        while True:
            since = self.events[-1]["seq"] if self.events else 0
            batch = control(self.startup, "events", {"since": since, "limit": 20000})
            self.events += batch
            if len(batch) < 20000:
                break
        known = self.commands[-1]["index"] if self.commands else -1
        self.commands += [c for c in control(self.startup, "bridge_commands") if c["index"] > known]

    def clock(self):
        """The glasses' own time in milliseconds, as of their last event."""
        self.refresh()
        return next((e["time_ms"] for e in reversed(self.events) if e.get("device") == "g2"), 0)

    def snapshot(self):
        return control(self.startup, "snapshot")

    def marker(self, frame=False):
        self.refresh()
        result = {"seq": self.events[-1]["seq"] if self.events else 0,
                  "commandIndex": self.commands[-1]["index"] if self.commands else -1}
        if frame:
            result["frame"] = self.snapshot().get("g2", {}).get("frame_seq")
        return result

    def window(self, marker, ui, snapshot):
        start = marker["seq"]
        capture = {"marker": marker, "events": [e for e in self.events if e["seq"] > start],
                   "commands": self.commands, "snapshot": snapshot, "ui": ui}
        return capture, Window(capture, self.heartbeats)


class App:
    """The app as a person uses it: find by tag or words, touch, type and read."""

    home = "tab-/"

    def __init__(self, channel, alive, log):
        self.channel, self.alive, self.log = channel, alive, log
        self.screen = None
        self.ready = False

    def send(self, op, target=None, *, check=True, **arguments):
        payload = {"op": op, **({"target": target} if target else {}), **arguments}
        future = self.channel.send(payload)
        deadline = time.monotonic() + (120 if self.ready else 180)
        while True:
            try:
                result = future.result(timeout=0.2)
                break
            except FutureTimeout:
                require(self.alive() and time.monotonic() < deadline, f"The driver stopped at {op} {target}")
        self.ready = True
        if op != "read":
            shown = {k: v for k, v in payload.items() if k != "text"}
            self.log.write(json.dumps({**shown, "ok": result["ok"], "error": result.get("error")}) + "\n")
        if check:
            require(result["ok"] is True, f"{op} {target}: {result.get('error')}")
        return result

    def tap(self, target):
        self.use("tap", target)

    def use(self, op, target, **arguments):
        """A control may need a moment to become usable after the last input."""
        until(3, lambda _: self.send(op, target, screen=self.screen, check=False, **arguments)["ok"] or None) \
            or self.send(op, target, screen=self.screen, **arguments)

    def read(self, target, scroll=True):
        return self.send("read", target, **({"screen": self.screen} if scroll and self.screen else {}))

    def open(self, path):
        tabs = {"ai": "/ai", "apps": "/apps", "more": "/more"}
        parts = path.strip("/").split("/")
        tab = "tab-" + tabs[parts[0]]
        # A failed action can leave a menu or dialog over the tabs.
        for _ in range(2):
            if self.send("read", tab, check=False).get("text") is not None:
                break
            self.send("back", check=False)
        self.send("tap", tab, screen=None)
        self.screen = tabs[parts[0]]
        for depth, slug in enumerate(parts[1:], 1):
            parent = "/" + "/".join(parts[:depth])
            self.tap({"/more": f"tab-{slug}", "/more/settings": f"settings-{slug}-toggle",
                      "/more/tools": f"tools-{slug}-card-toggle",
                      "/apps": f"apps-section-tab-{slug}"}[parent])
            self.screen = "/" + "/".join(parts[:depth + 1])

    def connect(self, address, token):
        self.send("tap", "open-/connection", screen="/")
        self.screen = "/connection"
        require(until(30, lambda _: self.read("bridge-url")["text"]), "No connection form")
        self.send("type", "bridge-url", screen="/connection", text=address)
        self.send("type", "bridge-token", screen="/connection", text=token)
        self.tap("use-emulator")
        refusal = "connection-probe-status"

        def poll(_):
            # A page is a container. Whether it has words of its own depends on the platform.
            if "enabled" in self.read("screen-/more/devices", scroll=False):
                return "open"
            said = self.read(refusal)["text"]
            if said and "for this session only" in said:
                # A device without secure storage still connects, but leaves its owner on the form.
                self.send("tap", "navigate-up")
                return None
            return said

        require(until(30, poll) == "open", f"The app did not open the emulator connection: {self.read(refusal)['text']}")
        self.screen = "/more/devices"


def until(seconds, poll):
    deadline = time.monotonic() + seconds
    while True:
        last = time.monotonic() >= deadline
        value = poll(last)
        if value is not None or last:
            return value
        time.sleep(0.15)


def is_ready(phase):
    return phase is not None and phase.upper() == "READY"


class Runner:
    def __init__(self, app, evidence, startup, photo):
        self.app, self.evidence, self.startup, self.photo = app, evidence, startup, photo
        self.marker = None

    def holds(self, expect):
        """A check of the screen or the firmware state for conditional steps."""
        if "state" in expect:
            return self.evidence.window(self.evidence.marker(), {}, self.evidence.snapshot())[1].check(expect) is not None
        observed = self.app.read(expect["ui"])
        text = observed["text"]
        if expect.get("absent"):
            return text is None
        if expect.get("disabled"):
            return text is not None and observed.get("enabled") is False
        return text is not None and _matches(text, expect["contains"])

    def patient(self, seconds, poll, done):
        """Go on past the limit while the glasses, whose clock is slower, have not had that long, or still owe the app an answer."""
        limit, start, wait = time.monotonic() + ANSWER_S, self.evidence.clock(), seconds
        while True:
            # Asked before the look, so an answer that arrives in between is still seen.
            waiting = "waiting for the device" in (self.app.read("action-status", scroll=False)["text"] or "")
            waiting = waiting or self.evidence.clock() - start < seconds * 1000
            value = until(wait, poll)
            if done(value) or not waiting or time.monotonic() >= limit:
                return value
            wait = 2

    def wait_ui(self, expect, seconds):
        shown = self.patient(seconds, lambda last: self.holds(expect) or (
            self.app.read(expect["ui"])["text"] or "" if last else None), lambda value: value is True)
        require(shown is True, f"{expect} was not shown, but {shown!r}")

    def ensure(self, name):
        """Connect a link that is down, and always both lenses.

        A lens without a phone resets its controller after a while, which ends the link of both.
        """
        if name == "g2":
            self.connect("g2-left")
        self.connect(name)

    def connect(self, name):
        role, suffix = LINKS[name]
        app, phase = self.app, f"phase-{role}"
        connect = f"action-devices-connect-{suffix}"
        app.open("/more/devices")

        def found(_):
            # The app may be connecting on its own, or the page may still be opening.
            if is_ready(app.read(phase)["text"]):
                return "ready"
            if app.read(connect)["text"]:
                return "listed"
            if app.read("action-devices-start-scan").get("enabled"):
                app.send("tap", "action-devices-start-scan", screen=app.screen, check=False)
            return None

        state = until(LINK_S, found)
        require(state, f"{name} was not found")
        if state == "ready":
            return
        before = self.evidence.marker()["commandIndex"]
        app.tap(connect)
        phases, again = [], time.monotonic() + LINK_S / 3

        def ready(_):
            nonlocal again
            phases.append(app.read(phase)["text"])
            if again and time.monotonic() > again:
                # A page that is just being redrawn can swallow a touch. Without a request a person touches again.
                self.evidence.refresh()
                if not any(c["type"] == "connect" and c["index"] > before for c in self.evidence.commands) and app.read(connect)["text"]:
                    app.tap(connect)
                again = None
            return is_ready(phases[-1]) or None

        require(until(LINK_S, ready), f"{name} did not connect: {', '.join(map(str, dict.fromkeys(phases)))}")

    def hey_even(self):
        app, status = self.app, "ai-session-status"
        if app.read("action-ai-g2-even-ai-exit").get("enabled"):
            app.tap("action-ai-g2-even-ai-exit")
            require(until(FIRMWARE_S, lambda _: app.read("action-ai-g2-even-ai-exit").get("enabled") is False or None),
                    "The previous session did not end")
        for _ in range(3):
            # Glasses that are still closing the last session ignore the call.
            control(self.startup, "inject", {"device": "g2", "kind": "hey_even", "payload": {}})
            if until(DEFAULT_S, lambda _: app.read("action-ai-g2-even-ai-exit").get("enabled") or None):
                return
        raise ValueError(f"No listening session: {app.read(status)['text']}")

    def wait_expect(self, expects, seconds):
        def poll(_):
            self.evidence.refresh()
            snapshot = self.evidence.snapshot() if any("state" in e for e in expects) else {}
            window = self.evidence.window(self.marker, {}, snapshot)[1]
            return all(window.check(e) for e in expects) or None
        require(until(seconds, poll), f"Missing {expects}")

    def step(self, step):
        app = self.app
        seconds = step.get("timeoutMs", DEFAULT_S * 1000) / 1000
        if "unless" in step and self.holds(step["unless"]):
            return
        if "ensure" in step:
            here = app.screen
            self.ensure(step["ensure"])
            app.open(here)
        elif "tap" in step:
            app.tap(step["tap"])
            for following in step.get("then", []):
                self.step(following)
        elif "type" in step:
            app.use("type", step["type"][0], text=step["type"][1])
        elif "slide" in step:
            app.use("slide", step["slide"][0], value=step["slide"][1])
        elif "open" in step:
            app.open(step["open"])
        elif "waitUi" in step:
            self.wait_ui({"ui": step["waitUi"], "contains": step["contains"]}, seconds)
        elif "waitEnabled" in step:
            require(until(seconds, lambda _: app.read(step["waitEnabled"]).get("enabled") or None),
                    f"{step['waitEnabled']} was not enabled")
        elif "heyEven" in step:
            self.hey_even()
        elif "waitExpect" in step:
            self.wait_expect(step["waitExpect"], seconds)
        elif "sleepMs" in step:
            time.sleep(step["sleepMs"] / 1000)
        elif "pickPhoto" in step:
            self.photo(app)
        else:
            raise ValueError(f"Unknown step {step}")

    def steps(self, steps):
        for step in steps:
            self.step(step)

    def run(self, plan):
        self.marker = self.evidence.marker()
        marker = self.marker
        try:
            # The device answers one request at a time, so the last action has to end first.
            self.patient(0, lambda _: True, lambda _: "waiting for the device" not in (
                self.app.read("action-status", scroll=False)["text"] or ""))
            self.app.open(plan["screen"])
            self.steps(plan["prerequisites"])
            self.marker = self.evidence.marker()
            self.steps(plan["steps"])
        except ValueError as error:
            return {"error": f"precondition: {error}", "markerSeq": self.marker["seq"], "evidence": []}, None
        marker = self.marker = self.evidence.marker(any("drew" in e for e in plan["expect"]))
        try:
            if plan["tap"]:
                self.app.tap(plan["tap"])
            for step in plan["then"]:
                if "tap" in step:
                    # What an action opens, such as the file dialog, can take a while. Looking for it by scrolling would move the page behind it.
                    until(120, lambda _: self.app.read(step["tap"], scroll=False)["text"])
                self.step(step)
        except ValueError as error:
            return {"error": str(error), "markerSeq": marker["seq"], "evidence": []}, None
        return self.judge(plan, marker)

    def judge(self, plan, marker):
        expects = plan["expect"]
        seconds = plan["timeoutMs"] / 1000
        if any(e.keys() & set(RAW_WIRE) for e in expects):
            seconds = max(seconds, FIRMWARE_S)
        # Silence and a stopped scan can only break, so they wait out the window.
        wait_out = any(e.get("quiet") or e.get("scanStopped") for e in expects)
        needs_snapshot = any(e.keys() & {"state", "drew"} for e in expects)
        shown, latest, state = {}, {}, {"settled": False}

        def look():
            for expect in expects:
                name = expect.get("ui")
                if name is None:
                    continue
                observed = latest[name] = self.app.read(name)
                proof = Window({"marker": {"seq": 0, "commandIndex": -1}, "events": [], "commands": [],
                                "snapshot": {}, "ui": {name: observed}}, [])
                rest = {k: v for k, v in expect.items() if k != "matchesAiReply"}
                # Words that have been on screen since the tap count even after others replace them.
                if name not in shown or expect.get("absent") or expect.get("matchesAiReply") \
                        or proof.check(rest) is not None:
                    shown[name] = observed

        def poll(last):
            look()
            self.evidence.refresh()
            snapshot = self.evidence.snapshot() if needs_snapshot else {}
            capture, window = self.evidence.window(marker, shown, snapshot)
            result = window.evaluate(plan)
            if not result["missing"] and not state["settled"]:
                state["settled"] = True
                time.sleep(SETTLE_S)
                self.evidence.refresh()
                capture, window = self.evidence.window(marker, shown, snapshot)
                result = window.evaluate(plan)
            done = not result["errors"] and not wait_out
            return (result, capture) if done or last else None

        result, capture = self.patient(seconds, poll, lambda value: not value[0]["errors"])
        outcome = {"evidence": result["evidence"], "markerSeq": marker["seq"]}
        if result["firmware_rejects"]:
            outcome["firmwareRejects"] = result["firmware_rejects"]
        if result["errors"]:
            seen = {e["ui"]: latest.get(e["ui"], {}).get("text") for e in expects if "ui" in e}
            outcome["error"] = f"{'; '.join(result['errors'])}: {json.dumps(result['missing'])} shown {json.dumps(seen, ensure_ascii=False)}"
        return outcome, capture


class PhoneApp(App):
    """The iPhone app keeps each tab's own stack, so a tab can open on a page that was pushed before."""

    home = "tab=Home"
    tabs = {"ai": "tab=Talk", "apps": "tab=Library", "more": "tab=Gear"}
    links = {"/more": "tab-{}", "/more/settings": "settings-{}-toggle", "/more/tools": "tools-{}-card-toggle",
             "/apps": "apps-section-tab-{}"}

    def shown(self, path, seconds=5):
        return until(seconds, lambda _: "enabled" in self.read(f"screen-{path}", scroll=False) or None)

    def open(self, path):
        parts = path.strip("/").split("/")
        self.screen = None
        # A failed action can leave a sheet over the tabs.
        if self.read(self.tabs[parts[0]])["text"] is None:
            self.send("back", check=False)
        self.send("tap", self.tabs[parts[0]])
        if not self.shown(f"/{parts[0]}", 1):
            self.send("tap", self.tabs[parts[0]])
        for depth in range(len(parts)):
            here = "/" + "/".join(parts[:depth + 1])
            if depth:
                self.tap(self.links[self.screen].format(parts[depth]))
            require(self.shown(here), f"The app did not open {here}")
            self.screen = here

    def connect(self, address, token):
        self.send("tap", self.home)
        self.screen = "/"
        self.tap("home-connection")
        require(self.shown("/more/devices"), "No connection form")
        self.screen = "/more/devices"
        self.send("type", "bridge-url", screen=self.screen, text=address)
        self.send("type", "bridge-token", screen=self.screen, text=token)
        self.tap("use-emulator")

        def poll(_):
            if "Firmware emulator" in (self.read("connection-kind")["text"] or ""):
                return "open"
            return self.read("connection-probe-status")["text"]

        said = until(30, poll)
        require(said == "open", f"The app did not open the emulator connection: {said}")


class Android:
    """One leased emulator, reached through its pool's own command."""

    platform = "android"
    app = App

    def __init__(self, serial, adb):
        require(re.fullmatch(r"emulator-[0-9]+", serial), "Only an Android emulator can be driven")
        self.serial = serial
        self.command = [*adb.split(), "-s", serial]

    def adb(self, *args, **kwargs):
        return subprocess.run([*self.command, *args], check=True, capture_output=True, text=True, timeout=300, **kwargs)

    def install(self, android):
        build = android / "app/build/outputs/apk"
        for package in (APP, APP + ".test"):
            subprocess.run([*self.command, "uninstall", package], capture_output=True, timeout=120)
        self.adb("install", "-r", str(build / "debug/app-debug.apk"))
        self.adb("install", "-r", "-t", str(build / "androidTest/debug/app-debug-androidTest.apk"))

    def reach(self, url):
        """The emulator's alias for this computer's loopback."""
        target = urlsplit(url)
        require(target.hostname == "127.0.0.1" and target.port, "Expected a loopback endpoint")
        return target._replace(netloc=f"10.0.2.2:{target.port}").geturl()

    @contextmanager
    def driver(self, channel, log):
        shell = ["shell", "am", "instrument", "-w", "-e", "class", f"{APP}.MatrixDriverTest",
                 "-e", "matrixDriver", self.reach(channel.url), f"{APP}.test/androidx.test.runner.AndroidJUnitRunner"]
        with process([*self.command, *shell], stdout=log, stderr=subprocess.STDOUT) as child:
            yield child

    def pick_photo(self, app):
        """Choose the pushed picture in the system's own file picker."""
        app.tap("text=Choose image")
        # The picker shows a grid, where the name is only spoken, or a list.
        names = ("desc=matrix-photo.png", "text=matrix-photo.png")
        picture = until(20, lambda _: next((n for n in names if app.read(n, scroll=False)["text"]), None))
        require(picture, "The picture was not listed")
        app.send("tap", picture)

    def push_photo(self, path):
        self.adb("push", str(path), "/sdcard/Download/matrix-photo.png")
        self.adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
                 "-d", "file:///sdcard/Download/matrix-photo.png")


class IPhone:
    """One booted simulator, named by its own identifier. A physical phone is not one."""

    platform = "ios"
    app = PhoneApp
    built = ROOT / "target/ios-derived"

    def __init__(self, udid):
        require(re.fullmatch(r"[0-9A-F]{8}(-[0-9A-F]{4}){3}-[0-9A-F]{12}", udid), "Expected the UDID of a simulator")
        listed = json.loads(self.simctl("list", "devices", "booted", "--json"))["devices"]
        require(any(d["udid"] == udid for runtime in listed.values() for d in runtime), "That simulator is not booted")
        self.serial = udid

    @staticmethod
    def simctl(*args):
        return subprocess.run(["xcrun", "simctl", *args], check=True, capture_output=True, text=True, timeout=300).stdout

    def install(self, _android):
        app = self.built / "Build/Products/Debug-iphonesimulator/EvenRealitiesExample.app"
        require(app.is_dir(), "Build the app first with xcodebuild build-for-testing")
        self.simctl("uninstall", self.serial, APP)
        # The saved connection and ring keys outlive the app there.
        self.simctl("keychain", self.serial, "reset")
        self.simctl("install", self.serial, str(app))
        self.simctl("privacy", self.serial, "grant", "microphone", APP)

    def reach(self, url):
        """A simulator shares this computer's loopback."""
        target = urlsplit(url)
        require(target.hostname == "127.0.0.1" and target.port, "Expected a loopback endpoint")
        return url

    @contextmanager
    def driver(self, channel, log):
        test = "EvenRealitiesExampleUITests/MatrixDriverTests/testRunsUntilDone"
        command = ["xcodebuild", "test-without-building", "-project",
                   str(ROOT / "apple/Example/EvenRealitiesExample.xcodeproj"), "-scheme", "EvenRealitiesExample",
                   "-destination", f"id={self.serial}", "-derivedDataPath", str(self.built),
                   "-parallel-testing-enabled", "NO", "-collect-test-diagnostics", "never", f"-only-testing:{test}"]
        with process(command, env={**os.environ, "TEST_RUNNER_EVEN_MATRIX_DRIVER": self.reach(channel.url)},
                     stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT) as child:
            yield child

    def pick_photo(self, app):
        app.tap("image-hub-choose")
        app.send("pick")

    def push_photo(self, path):
        self.simctl("addmedia", self.serial, str(path))


class Desktop:
    """The debug app in a desktop JVM. It checks the tools and the shared code, not an Android device."""

    platform = "android"
    app = App
    serial = "desktop-jvm"

    def __init__(self, android):
        self.android = android

    def install(self, _android):
        pass

    def push_photo(self, _path):
        raise ValueError("The desktop JVM has no picture picker")

    pick_photo = push_photo

    def reach(self, url):
        return url

    @contextmanager
    def driver(self, channel, log):
        gradle = ["./gradlew", "--max-workers=4", ":app:testDebugUnitTest", "--tests",
                  f"{APP}.MountedDriverTest", "--rerun"]
        env = {k: v for k, v in os.environ.items() if k not in ("EVEN_EMULATOR_WS_URL", "EVEN_EMULATOR_TOKEN")}
        with process(gradle, cwd=self.android, env={**env, "EVEN_MATRIX_DRIVER": channel.url},
                     stdout=log, stderr=subprocess.STDOUT) as child:
            yield child


@contextmanager
def firmware_host(binary, output, log):
    # Without the reboot model, the glasses offer no update service.
    with process([binary.resolve(), "--evidence-file", output / "host-evidence.json"],
                 stdout=subprocess.PIPE, stderr=log, env={**os.environ, "EVEN_G2_OTA_REBOOT": "1"}) as host:
        with selectors.DefaultSelector() as selector:
            selector.register(host.stdout, selectors.EVENT_READ)
            require(selector.select(timeout=150), "Firmware startup timed out")
        yield json.loads(host.stdout.readline())


def tally(report):
    """Count what ran, so an early stop never reads as a pass."""
    outcomes = [s["outcome"] for s in report["steps"]]
    counts = ", ".join(f"{outcomes.count(o)} {o}" for o in OUTCOMES if o in outcomes)
    return f"{report['verdict']}: {counts} of {len(outcomes)}"


def run(options):
    catalog = Catalog()
    native = read_json(options.native)
    require(native["actions"].keys() <= catalog.entries.keys(), "The native plan names an unknown action")
    entries = [catalog.entries[name] for name in catalog.entries]
    if options.only is not None:
        entries = filter_actions(options.only, entries)
    require(entries, "No action matches")
    # An interrupted update leaves the ring in its bootloader, where nothing else can reach it.
    entries.sort(key=lambda e: e["action"] in UPDATES)
    device = Desktop(ROOT / "android") if options.jvm else IPhone(options.udid) if options.udid \
        else Android(options.serial, options.adb)
    plans = {e["action"]: native_plan(e, catalog.native[catalog.test_ids[e["action"]]["id"]], native, device.platform)
             for e in entries}
    output = options.output.resolve()
    output.mkdir(parents=True, exist_ok=False, mode=0o700)
    (output / "device").mkdir(mode=0o700)
    run_id = secrets.token_hex(8)
    with (output / "driver.log").open("xb") as driver_log, (output / "host.log").open("xb") as host_log, \
            (output / "interactions.jsonl").open("x", encoding="utf-8", buffering=1) as interactions:
        if not options.reuse_install:
            device.install(ROOT / "android")
        if options.photo:
            device.push_photo(options.photo)
        with (workbench(options.workbench, output, host_log) if options.workbench
              else firmware_host(options.host, output, host_log)) as startup, DriverChannel() as channel, \
                device.driver(channel, driver_log) as child:
            status = control(startup, "status")
            require(status["backend"] == "renode" and status["executes_firmware"] is True, "Missing real firmware")
            report = Report(output / "report.json",
                            scenario={"id": "action-matrix", "name": f"Native action matrix ({device.platform})"},
                            steps=[{"id": n, "op": "tap" if p["tap"] else "expect"} for n, p in plans.items()],
                            repro="python3 tools/parity/live.py " + " ".join(sys.argv[1:]),
                            matrix={"platform": device.platform, "run_id": run_id, "device": device.serial,
                                    "only": options.only})
            app = device.app(channel, lambda: child.poll() is None, interactions)
            app.send("read", app.home)
            app.connect(device.reach(startup["url"].rstrip("/") + "/"), startup["pairingCode"])
            evidence = Evidence(startup, catalog.heartbeats)
            runner = Runner(app, evidence, startup, device.pick_photo)
            for name, plan in plans.items():
                interactions.write(json.dumps({"action": name}) + "\n")
                began = time.monotonic()
                try:
                    outcome, capture = runner.run(plan)
                except (ValueError, OSError) as error:
                    outcome, capture = {"error": f"{type(error).__name__}: {error}", "evidence": [],
                                        "markerSeq": (runner.marker or {"seq": 0})["seq"]}, None
                if child.poll() is not None:
                    report.record(name, "failed", outcome.get("error", "The driver stopped"), {"plan": plan["outcome"], **outcome})
                    break
                error = outcome.pop("error", None)
                shot = f"device/{'fail-' if error else ''}{name}.png"
                (output / shot).write_bytes(base64.b64decode(app.send("screenshot")["png"], validate=True))
                outcome["attachment"] = shot
                if "capture" in startup:
                    outcome["workbench"] = startup["capture"](f"device/{name}-gpui.png")
                if capture is not None:
                    (output / f"{name}.json").write_text(json.dumps(capture))
                limited = {"reason": plan["reason"]} if plan["outcome"] != "pass" else {}
                detail = error or (f"{plan['outcome']}: {plan['reason']}" if limited else None)
                report.record(name, "failed" if error else "passed", detail,
                              {"plan": plan["outcome"], **limited, **outcome})
                print(f"{name}: {'failed ' + error if error else 'passed'} ({time.monotonic() - began:.0f} s)", flush=True)
                if app.read("text=Cancel", scroll=False)["text"] and error:
                    app.send("back")
            if child.poll() is None:
                app.send("done")
                child.wait(timeout=60)
            result = report.finish()
    print(tally(result))
    return result["exit_code"]


def arguments():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--output", type=Path, required=True, help="new private directory for this run")
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument("--serial", help="Android emulator serial, for example emulator-5554")
    target.add_argument("--udid", help="iOS simulator UDID; build the app into target/ios-derived first")
    target.add_argument("--jvm", action="store_true", help="run the debug app in a desktop JVM, without a device")
    parser.add_argument("--adb", default="adb", help='command that reaches it, for example "simlock adb"')
    parser.add_argument("--host", type=Path, default=ROOT / "target/debug/even-test-host")
    parser.add_argument("--workbench", type=Path, metavar="EVEN_EMU_GPUI",
                        help="use this driver build of the GPUI workbench as the firmware host")
    parser.add_argument("--native", type=Path, default=NATIVE_UI, help="native controls and words")
    parser.add_argument("--only", help="regular expression over action test IDs")
    parser.add_argument("--photo", type=Path, help="PNG to choose in the picture picker")
    parser.add_argument("--reuse-install", action="store_true", help="keep the installed app and its data")
    return parser


if __name__ == "__main__":
    sys.exit(run(arguments().parse_args()))
