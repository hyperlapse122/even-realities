"""Build the release app, run its UI on one device against real firmware and check the evidence.

The run connects both lenses and the ring, applies three settings, visits the main screens and saves
a screenshot and an accessibility tree of each. The wire is judged by the firmware host, not the app.
`jvm` rehearses the same flow with the debug app in a desktop JVM and is not release evidence.
"""

import argparse
import base64
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from zipfile import ZipFile

from catalog import read_json, require
from channel import DriverChannel
from devices import STATE, Simulators
from live import APP, ROOT, Android, App, Desktop, Evidence, Runner, firmware_host
from locks import acquire_lock
from mounted import control, process, verify_exchange
from process_group import runner_signals

PNG = b"\x89PNG\r\n\x1a\n"
CONTROL = "PLANT_FAILURE control"
SCREENS = {"devices": "/more/devices", "status": "/more/status", "ai": "/ai", "apps": "/apps", "tools": "/more/tools",
           "settings": "/more/settings", "console": "/more/console", "info": "/more/info"}
LINKED = ["phase-G2_RIGHT", "phase-G2_LEFT", "phase-R1", "READY"]
# What each saved accessibility tree has to mention.
TREES = {"android": {**{name: [f"screen-{path}"] for name, path in SCREENS.items()}, "links-ready": LINKED,
                     "settings-applied": ["action-settings-g2-set-silent-mode"]},
         "ios": {**{f"screen-{name}": [title] for name, title in {
             "devices": "Devices", "status": "Status", "settings": "Settings", "tools": "Tools",
             "console": "Console", "info": "Info", "ai": "Talk", "apps": "Library"}.items()}, "firmware-devices-ready": ["ready"]}}
# The other iOS UI tests reset or drop the devices, which would end the exchange that this run records.
IOS_FLOWS = ["NativeFlowsUITests", "DeviceFlowsUITests/testFirmwareDevicesAndObservedTraffic"]
WRITES = ["g2AuthWrites", "g2PipeRoleWrites", "g2TimeSyncWrites", "r1PairAuthWrites", "r1TimeSyncWrites",
          "g2Replies", "r1Replies"]
SETTINGS = ["g2BrightnessWrites", "g2SilentModeWrites", "g2WearDetectionWrites", "g2SettingReplies"]
PERMISSIONS = ["BLUETOOTH_SCAN", "BLUETOOTH_CONNECT"]


def log(message):
    print(f"[release] {message}", file=sys.stderr, flush=True)


def problems(output):
    """Everything a finished run has to have left behind, checked from its files alone."""
    found = []

    def check(condition, message):
        if not condition:
            found.append(message)

    def data(name):
        path = output / name
        return path.read_bytes() if path.is_file() else b""

    run = read_json(output / "run.json")
    platform = run["platform"]
    check(run["error"] is None, f"The run failed: {run['error']}")
    for name, fragments in TREES["ios" if platform == "ios" else "android"].items():
        picture = data(f"device/{name}.png")
        check(picture.startswith(PNG) and len(picture) > 1000, f"No screenshot of {name}")
        tree = data(f"device/{name}.txt").decode("utf-8", "replace")
        check(tree, f"No accessibility tree of {name}")
        for fragment in fragments if tree else []:
            check(fragment in tree, f"The tree of {name} does not mention {fragment}")
    exchange = run.get("exchange") or {}
    check(exchange.get("backend") == "renode" and exchange.get("executesFirmware") is True,
          "No verified exchange with real firmware")
    for name in WRITES + ([] if platform == "ios" else SETTINGS):
        check(exchange.get(name, 0) >= 1, f"The wire has no {name}")
    host = json.loads(data("host-evidence.json") or b"{}")
    wires = {(e["data"].get("peer"), e["kind"]) for e in host.get("events", []) if e["kind"].startswith("wire_")}
    for peer in ("g2_r", "g2_l", "r1"):
        for kind in ("wire_in", "wire_out"):
            check((peer, kind) in wires, f"The firmware host recorded no {kind} for {peer}")
    if platform != "jvm":
        check(data("device.log"), "No device log")
        check(run.get("app"), "No inspected release app")
    return found


def inspect_apk(badging, manifest, names, code, address):
    """The release app is the one people would install, set to this run's emulator address."""
    require(f"package: name='{APP}'" in badging, "The APK has the wrong application ID")
    require("application-debuggable" not in badging, "The release APK is debuggable")
    for name in PERMISSIONS:
        require(f"'android.permission.{name}'" in badging, f"The APK does not ask for {name}")
    require(re.search(r"usesCleartextTraffic\(\S+\)=\(type 0x12\)0xffffffff", manifest),
            "The APK cannot reach a local emulator")
    abis = sorted(re.findall(r"^lib/([^/]+)/libeven_sdk\.so$", "\n".join(names), re.MULTILINE))
    require({"arm64-v8a", "x86_64"} <= set(abis), f"The APK lacks the native SDK, found {abis}")
    require(address.encode() in code, "The APK does not carry this run's emulator address")
    return {"applicationId": APP, "abis": abis, "address": address}


def tool(args, log_file, **options):
    log(" ".join(map(str, args[:6])))
    with log_file.open("ab") as out:
        result = subprocess.run(args, stdout=out, stderr=subprocess.STDOUT, **options)
    require(result.returncode == 0, f"{args[0]} failed with exit {result.returncode}. See {log_file}")


def build_android(output, address):
    """Build and sign both APKs with the local debug key, so that the test may drive the release app."""
    sdk = Path(os.environ.get("ANDROID_HOME", ""))
    tools = sdk / "build-tools/36.0.0"
    require((tools / "aapt").is_file(), "Set ANDROID_HOME to an SDK with build-tools 36.0.0")
    with acquire_lock(ROOT / "target", "android-release", timeout=1800, log=log):
        tool(["./gradlew", "--max-workers=4", ":app:assembleRelease", ":app:assembleDebugAndroidTest"],
             output / "build.log", cwd=ROOT / "android", env={**os.environ, "EVEN_EMULATOR_WS_URL": address})
        built = ROOT / "android/app/build/outputs/apk"
        apks = []
        for source, name in (("release/app-release-unsigned.apk", "app-release.apk"),
                             ("androidTest/debug/app-debug-androidTest.apk", "driver.apk")):
            tool([tools / "apksigner", "sign", "--ks", Path.home() / ".android/debug.keystore", "--ks-pass",
                  "pass:android", "--out", output / name, built / source], output / "build.log")
            apks.append(output / name)

    def aapt(*args):
        return subprocess.run([tools / "aapt", "dump", *args], check=True, capture_output=True, text=True).stdout

    with ZipFile(apks[0]) as archive:
        names = archive.namelist()
        code = b"".join(archive.read(n) for n in names if re.fullmatch(r"classes\d*\.dex", n))
    return apks, inspect_apk(aapt("badging", apks[0]), aapt("xmltree", apks[0], "AndroidManifest.xml"),
                             names, code, address)


class Flow:
    """The original release smoke test: connect, change settings, then look at every main screen."""

    def __init__(self, app, startup, output):
        self.app, self.startup, self.output = app, startup, output
        self.runner = Runner(app, Evidence(startup, []), startup, None)

    def save(self, name):
        (self.output / f"device/{name}.png").write_bytes(
            base64.b64decode(self.app.send("screenshot")["png"], validate=True))
        (self.output / f"device/{name}.txt").write_text(self.app.send("tree")["tree"], encoding="utf-8")
        log(f"saved {name}")

    def run(self):
        app = self.app
        self.runner.ensure("g2")
        # Both clocks are set within a minute of this moment.
        epoch = int(time.time())
        self.runner.ensure("ring")
        app.open("/more/devices")
        # Scroll all three links into view. The ring is the last.
        app.read("phase-R1")
        self.save("links-ready")
        verify_exchange(self.startup, 0, epoch)
        app.open("/more/settings/brightness")
        app.tap("action-settings-g2-set-brightness")
        app.open("/more/settings/wear")
        for target in ("action-settings-g2-set-silent-mode",
                       "action-settings-g2-set-wear-detection"):
            app.tap(target)
        exchange = verify_exchange(self.startup, 0, epoch, settings=True)
        self.save("settings-applied")
        for name, path in SCREENS.items():
            app.open(path)
            self.save(name)
        return exchange


class ReleaseAndroid(Android):
    def install(self, apks):
        for package in (APP, APP + ".test"):
            subprocess.run([*self.command, "uninstall", package], capture_output=True, timeout=120)
        for apk in apks:
            self.adb("install", "-r", "-t", str(apk))
        self.adb("logcat", "-c")


def drive(options, output, startup, record):
    """Android and its desktop rehearsal share one flow."""
    device = Desktop(ROOT / "android") if options.platform == "jvm" else ReleaseAndroid(options.serial, options.adb)
    address = device.reach(startup["url"].rstrip("/") + "/")
    if options.platform == "android":
        if not options.reuse_bindings:
            tool([sys.executable, "tools/bindings.py", "android"], output / "build.log", cwd=ROOT)
        apks, record["app"] = build_android(output, address)
        device.install(apks)
    with (output / "driver.log").open("xb") as driver_log, DriverChannel() as channel, \
            (output / "interactions.jsonl").open("x", encoding="utf-8", buffering=1) as interactions, \
            device.driver(channel, driver_log) as child:
        app = App(channel, lambda: child.poll() is None, interactions)
        app.send("read", "tab-/")
        try:
            app.connect(address, startup["pairingCode"])
            record["exchange"] = Flow(app, startup, output).run()
            if options.plant_failure:
                require(app.read(f"text={CONTROL}", scroll=False)["text"], CONTROL)
        finally:
            if child.poll() is None:
                app.send("done", check=False)
                child.wait(timeout=120)
            if options.platform == "android":
                (output / "device.log").write_text(device.adb("logcat", "-d").stdout, encoding="utf-8")


def ios_test_command(udid, output, startup, planted=False, device_set=None):
    """The scheme passes these values to the UI tests."""
    values = {"EVEN_UI_BRIDGE_URL": startup["url"], "EVEN_UI_BRIDGE_TOKEN": startup["token"],
              "EVEN_TEST_CONTROL_URL": startup["controlUrl"], "EVEN_TEST_CONTROL_TOKEN": startup["controlToken"],
              "CODE_SIGN_IDENTITY": "-", "ENABLE_TESTABILITY": "YES",
              **({"SWIFT_ACTIVE_COMPILATION_CONDITIONS": "$(inherited) PLANT_FAILURE"} if planted else {})}
    return ["xcodebuild", "test", "-project", str(ROOT / "apple/Example/EvenRealitiesExample.xcodeproj"),
            "-scheme", "EvenRealitiesExample", "-configuration", "Release",
            "-destination", f"platform=iOS Simulator,id={udid}",
            *([f"-DVTSimulatorSetLocation={device_set}"] if device_set else []),
            "-derivedDataPath", str(output / "DerivedData"),
            "-resultBundlePath", str(output / "results.xcresult"),
            *(f"-only-testing:EvenRealitiesExampleUITests/{name}" for name in IOS_FLOWS),
            *(f"{key}={value}" for key, value in values.items())]


def collect_attachments(folder, device):
    """Name the exported test attachments as the other platform's files."""
    for test in read_json(folder / "manifest.json"):
        for item in test.get("attachments", []):
            source = folder / item["exportedFileName"]
            name = re.sub(r"_\d+_[0-9A-Fa-f-]{36}(?=\.\w+$)", "", item["suggestedHumanReadableName"])
            tree = name.partition(".")[0].endswith("-tree")
            stem = name.partition(".")[0].removesuffix("-tree")
            require(re.fullmatch(r"[a-z0-9-]+", stem), f"Unexpected attachment {name!r}")
            shutil.copyfile(source, device / (stem + (".txt" if tree else ".png")))


def run_ios(options, output, startup, record):
    require(sys.platform == "darwin", "iOS release evidence needs macOS with Xcode")
    Simulators(options.simctl).leased(options.udid)
    if not options.reuse_bindings:
        tool([sys.executable, "tools/bindings.py", "apple"], output / "build.log", cwd=ROOT)
    with (output / "xcodebuild.log").open("xb") as out, \
            process(ios_test_command(options.udid, output, startup, options.plant_failure, options.simulator_set),
                    stdout=out, stderr=subprocess.STDOUT) as child:
        while child.poll() is None:
            # Read while the app is connected. The firmware forgets the login when the app closes.
            try:
                record["exchange"] = control(startup, "verify_exchange",
                                             {"since": 0, "unixSec": int(time.time()), "settings": False})
            except (ValueError, OSError):
                pass
            time.sleep(1)
    folder = output / "attachments"
    tool(["xcrun", "xcresulttool", "export", "attachments", "--path", output / "results.xcresult",
          "--output-path", folder], output / "build.log")
    collect_attachments(folder, output / "device")
    with (output / "device.log").open("wb") as out:
        subprocess.run([*options.simctl.split(), "spawn", options.udid, "log", "show", "--style", "compact", "--last",
                        "15m", "--predicate", 'process == "EvenRealitiesExample"'], stdout=out, timeout=300)
    built = output / "DerivedData/Build/Products/Release-iphonesimulator/EvenRealitiesExample.app"
    require((built / "EvenRealitiesExample").is_file(), "No Release app was built")
    record["app"] = {"bundle": built.name}
    planted = CONTROL if options.plant_failure and CONTROL.encode() in (output / "xcodebuild.log").read_bytes() else None
    require(child.returncode == 0, planted or f"The UI tests failed with exit {child.returncode}")


@contextmanager
def claim(platform, device):
    with acquire_lock(STATE, f"device-{platform}-{re.sub(r'[^A-Za-z0-9._-]+', '-', device)}"):
        yield


def run(options):
    output = options.output.resolve()
    require(options.host.is_file(), f"No firmware host at {options.host}. Build even-test-host or pass --host")
    device = {"android": lambda: options.serial, "ios": lambda: options.udid, "jvm": lambda: "desktop-jvm"}
    record = {"platform": options.platform, "device": device[options.platform](), "error": None}
    with claim(options.platform, record["device"]):
        output.mkdir(parents=True, exist_ok=False, mode=0o700)
        (output / "device").mkdir(mode=0o700)
        try:
            with (output / "host.log").open("xb") as host_log, \
                    firmware_host(options.host, output, host_log) as startup:
                (run_ios if options.platform == "ios" else drive)(options, output, startup, record)
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            record["error"] = str(error)
        (output / "run.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf-8")
    return finish(output, options.plant_failure)


def finish(output, planted=False):
    found = problems(output)
    if planted:
        only_control = found == [f"The run failed: {CONTROL}"]
        log("the planted failure was reported" if only_control else "the planted failure was NOT reported alone")
    for problem in found:
        print(problem)
    if not found:
        print(f"passed: complete evidence in {output}")
    return 1 if found or planted else 0


def arguments():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
                                     epilog='Example: python3 tools/parity/release.py android --serial emulator-5586 '
                                            '--adb "simlock adb" --output target/release-evidence/android')
    commands = parser.add_subparsers(dest="platform", required=True)
    for platform in ("android", "ios", "jvm"):
        sub = commands.add_parser(platform)
        sub.add_argument("--output", type=Path, required=True, help="new private directory for this run")
        sub.add_argument("--host", type=Path, default=ROOT / "target/debug/even-test-host")
        sub.add_argument("--plant-failure", action="store_true",
                         help="add a step that must fail, to prove that failures are reported. Exits 1")
        if platform == "android":
            sub.add_argument("--serial", required=True, help="Android emulator serial")
            sub.add_argument("--adb", default="adb", help='for example "simlock adb"')
        if platform == "ios":
            sub.add_argument("--udid", required=True, help="booted iOS simulator")
            sub.add_argument("--simctl", default="xcrun simctl", help='for example "simlock simctl"')
            sub.add_argument("--simulator-set", default=os.environ.get("SIMLOCK_IOS_DEVICE_SET"),
                             help="folder of the simulator set that has --udid, when it is not the default set")
        if platform != "jvm":
            sub.add_argument("--reuse-bindings", action="store_true", help="keep the native libraries already built")
    commands.add_parser("check", help="check the files of an earlier run").add_argument("output", type=Path)
    return parser


if __name__ == "__main__":
    chosen = arguments().parse_args()
    try:
        with runner_signals():
            sys.exit(finish(chosen.output) if chosen.platform == "check" else run(chosen))
    except (OSError, ValueError, RuntimeError) as failure:
        print(f"[release] {failure}", file=sys.stderr)
        sys.exit(2)
