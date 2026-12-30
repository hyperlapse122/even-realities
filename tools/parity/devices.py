"""Create, list and delete throwaway Android emulators and iOS simulators.

Each run gets its own devices, so runs never share one. Only devices named `even-par-*` are ever
created, listed or deleted, which keeps devices made by hand safe. A device leased from a pool is
used through the pool's own command and is never created or deleted here.
"""

import argparse
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import time

from catalog import decode_json, require
from locks import LockHeldError, acquire_lock

PREFIX = "even-par-"
BOOT_S = 360
PORTS = range(5556, 5681, 2)
STATE = Path(os.environ.get("XDG_CACHE_HOME") or Path.home() / ".cache") / "even-realities/devices"


def log(message):
    print(f"[devices] {message}", file=sys.stderr, flush=True)


def device_name(run_id, platform, index):
    return guard(f"{PREFIX}{run_id}-{platform}{index}")


def guard(name):
    require(isinstance(name, str) and re.fullmatch(re.escape(PREFIX) + r"[A-Za-z0-9_-]{1,80}", name),
            f"Refusing to touch {name!r}: only {PREFIX}* devices are managed here")
    return name


def run_tool(args, *, stdin="", timeout=120):
    """Any failure to answer, including a missing tool, is a failed command."""
    try:
        return subprocess.run(args, input=stdin, capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as error:
        return subprocess.CompletedProcess(args, -1, "", str(error))


def checked(run, args, **options):
    result = run(args, **options)
    require(result.returncode == 0,
            f"{' '.join(args)} failed with exit {result.returncode}\n{result.stdout}{result.stderr}".strip())
    return result.stdout


def wait(seconds, poll):
    deadline = time.monotonic() + seconds
    while not (done := poll()) and time.monotonic() < deadline:
        time.sleep(0.5)
    return done


class Simulators:
    platform = "ios"

    def __init__(self, simctl="xcrun simctl", run=run_tool):
        self.simctl, self.run = simctl.split(), run

    def _all(self):
        listed = decode_json(checked(self.run, [*self.simctl, "list", "-j", "devices"]), "simulator list")
        return [{**device, "runtime": runtime} for runtime, devices in listed["devices"].items() for device in devices]

    def list(self):
        return [{"platform": "ios", "id": d["udid"], "name": d["name"], "state": d["state"]}
                for d in self._all() if d["name"].startswith(PREFIX)]

    def create(self, name, template=None, track=lambda _: None):
        guard(name)
        candidates = [d for d in self._all() if not d["name"].startswith(PREFIX) and d.get("isAvailable", True)
                      and template in (None, d["udid"], d["name"])]
        require(candidates, "No template simulator. Install one or name it with --template")
        kind, runtime = candidates[0]["deviceTypeIdentifier"], candidates[0]["runtime"]
        udid = checked(self.run, [*self.simctl, "create", name, kind, runtime]).strip()
        device = {"platform": "ios", "id": udid, "name": name}
        track(device)
        try:
            log(f"{name}: created {udid}, booting")
            checked(self.run, [*self.simctl, "bootstatus", udid, "-b"], timeout=BOOT_S)
        except BaseException:
            self.delete(name)
            raise
        return device

    def delete(self, name):
        guard(name)
        for device in self.list():
            if device["name"] == name:
                self.run([*self.simctl, "shutdown", device["id"]])
                checked(self.run, [*self.simctl, "delete", device["id"]])
                log(f"{name}: deleted {device['id']}")

    def leased(self, udid):
        found = [d for d in self._all() if d["udid"] == udid]
        require(found and found[0]["state"] == "Booted", f"{udid} is not a booted simulator")
        return {"platform": "ios", "id": udid, "name": udid, "leased": True}


def port_free(port):
    with socket.socket() as probe:
        try:
            probe.bind(("127.0.0.1", port))
        except OSError:
            return False
    return True


def start_emulator(args, output):
    with output.open("wb") as log_file:
        return subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=log_file, stderr=subprocess.STDOUT,
                                start_new_session=True)


class Emulators:
    platform = "android"

    def __init__(self, adb=None, sdk=None, state=STATE, run=run_tool, spawn=start_emulator, free=port_free):
        self.sdk = Path(sdk or os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "")
        self.adb = adb.split() if adb else [str(self.sdk / "platform-tools/adb")]
        self.emulator = str(self.sdk / "emulator/emulator")
        self.state, self.run, self.spawn, self.free = Path(state), run, spawn, free

    def _avdmanager(self):
        def version(path):
            name = path.parts[-3]
            return (name == "latest", [int(part) for part in re.findall(r"\d+", name)])
        found = sorted(self.sdk.glob("cmdline-tools/*/bin/avdmanager"), key=version)
        require(found, f"No avdmanager under {self.sdk}/cmdline-tools. Set ANDROID_HOME to the Android SDK")
        return str(found[-1])

    def _avds(self):
        return [line.strip() for line in checked(self.run, [self.emulator, "-list-avds"]).splitlines()
                if re.fullmatch(r"[A-Za-z0-9._-]+", line.strip())]

    def _record(self, name):
        path = self.state / f"{name}.json"
        return decode_json(path.read_text(encoding="utf-8"), str(path)) if path.exists() else None

    def list(self):
        return [self._record(name) or {"platform": "android", "id": None, "name": name}
                for name in self._avds() if name.startswith(PREFIX)]

    def _template(self, name):
        """The system image and device profile of an existing AVD, which is only read."""
        name = name or next((avd for avd in self._avds() if not avd.startswith(PREFIX)), None)
        require(name, "No template AVD. Create one or name it with --template")
        home = os.environ.get("ANDROID_AVD_HOME") or Path(
            os.environ.get("ANDROID_USER_HOME") or Path.home() / ".android") / "avd"
        lines = (Path(home) / f"{name}.avd/config.ini").read_text(encoding="utf-8").splitlines()
        config = {key.strip(): value.strip() for key, _, value in (line.partition("=") for line in lines)}
        require(config.get("image.sysdir.1"), f"AVD {name} has no image.sysdir.1")
        return config["image.sysdir.1"].strip("/").replace("/", ";"), config.get("hw.device.name")

    def _reserve(self):
        """The lock keeps two runs that look at once from picking the same port."""
        known = re.findall(r"^emulator-(\d+)", checked(self.run, [*self.adb, "devices"]), re.MULTILINE)
        for port in PORTS:
            if str(port) in known:
                continue
            try:
                lock = acquire_lock(self.state, f"emulator-port-{port}")
            except LockHeldError:
                continue
            if self.free(port) and self.free(port + 1):
                return port, lock
            lock.release()
        raise ValueError(f"No free emulator port from {PORTS[0]} to {PORTS[-1]}")

    def _reports(self, serial, name):
        answer = self.run([*self.adb, "-s", serial, "emu", "avd", "name"], timeout=10)
        return answer.returncode == 0 and answer.stdout.splitlines()[:1] == [name]

    def _booted(self, serial):
        answer = self.run([*self.adb, "-s", serial, "shell", "getprop", "sys.boot_completed"], timeout=10)
        return answer.returncode == 0 and answer.stdout.strip() == "1"

    def _runs(self, pid, name):
        answer = self.run(["ps", "-ww", "-o", "command=", "-p", str(pid)])
        return answer.returncode == 0 and f"-avd {name} " in answer.stdout

    def create(self, name, template=None, track=lambda _: None):
        guard(name)
        require(name not in self._avds(), f"{name} already exists")
        image, profile = self._template(template)
        port, lock = self._reserve()
        with lock:
            track({"platform": "android", "id": None, "name": name})
            try:
                # avdmanager asks whether to create a custom hardware profile.
                checked(self.run, [self._avdmanager(), "create", "avd", "--name", name, "--package", image,
                                   *(["--device", profile] if profile else [])], stdin="no\n")
                child = self.spawn([self.emulator, "-avd", name, "-port", str(port), "-no-window", "-no-snapshot",
                                    "-no-audio", "-no-boot-anim", "-no-metrics", "-gpu", "auto"],
                                   self.state / f"{name}.log")
                serial = f"emulator-{port}"
                device = {"platform": "android", "id": serial, "name": name, "pid": child.pid}
                (self.state / f"{name}.json").write_text(json.dumps(device) + "\n", encoding="utf-8")
                log(f"{name}: emulator pid {child.pid} on {serial}, booting")

                def ready():
                    require(child.poll() is None, f"{name} stopped before it booted. See {self.state / name}.log")
                    # The serial is ours only while the emulator on it reports our AVD.
                    return self._booted(serial) and self._reports(serial, name)

                require(wait(BOOT_S, ready), f"{name} did not boot within {BOOT_S} s")
            except BaseException:
                self.delete(name, keep_log=True)
                raise
        return device

    def delete(self, name, keep_log=False):
        guard(name)
        started = self._record(name)
        if started is not None:
            # The port and the pid may have been reused since, so stop only what still runs this AVD.
            if self._reports(started["id"], name):
                self.run([*self.adb, "-s", started["id"], "emu", "kill"], timeout=20)
            if not wait(30, lambda: not self._runs(started["pid"], name)):
                self.run(["kill", "-KILL", str(started["pid"])])
        if name in self._avds():
            checked(self.run, [self._avdmanager(), "delete", "avd", "--name", name])
            log(f"{name}: deleted")
        (self.state / f"{name}.json").unlink(missing_ok=True)
        if not keep_log:
            (self.state / f"{name}.log").unlink(missing_ok=True)

    def leased(self, serial):
        require(re.fullmatch(r"emulator-[0-9]+", serial), "Only an Android emulator can be used, never a phone")
        require(self._booted(serial), f"{serial} is not a booted emulator")
        return {"platform": "android", "id": serial, "name": serial, "leased": True}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
                                     epilog="Example: python3 tools/parity/devices.py create android")
    parser.add_argument("--adb", help='command that reaches Android, for example "simlock adb"')
    parser.add_argument("--simctl", default="xcrun simctl", help='for example "simlock simctl"')
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("list", help="print one JSON line for each managed device")
    for command, text in (("create", "create and boot a device, then print its JSON line"),
                          ("delete", "stop and delete a managed device"),
                          ("use", "check a device leased from a pool, then print its JSON line")):
        sub = commands.add_parser(command, help=text)
        sub.add_argument("platform", choices=("android", "ios"))
        if command == "create":
            sub.add_argument("--name", help=f"starts with {PREFIX}")
            sub.add_argument("--template", help="existing AVD, simulator name or UDID to copy")
        else:
            sub.add_argument("name" if command == "delete" else "id")
    options = parser.parse_args(argv)
    kinds = {"android": lambda: Emulators(options.adb), "ios": lambda: Simulators(options.simctl)}
    if options.command == "list":
        for platform, manager in kinds.items():
            if platform == "android" or sys.platform == "darwin":
                for device in manager().list():
                    print(json.dumps(device))
        return
    manager = kinds[options.platform]()
    if options.command == "create":
        name = options.name or device_name(secrets.token_hex(3), options.platform, 1)
        print(json.dumps(manager.create(name, options.template)))
    elif options.command == "use":
        print(json.dumps(manager.leased(options.id)))
    else:
        require(options.name in [d["name"] for d in manager.list()] or not guard(options.name),
                f"No managed {options.platform} device named {options.name}")
        manager.delete(options.name)


if __name__ == "__main__":
    from process_group import runner_signals
    try:
        with runner_signals():
            main()
    except (OSError, ValueError) as error:
        sys.exit(f"[devices] {error}")
