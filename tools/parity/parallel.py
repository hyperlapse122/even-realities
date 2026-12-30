"""Run the action matrix on several Android emulators or iOS simulators at once and combine the results.

Every device runs the whole selection, because its actions rely on links that earlier ones made.
Each run has its own process group, firmware host and output folder. The exit code is the worst of
the runs'. Leased devices are used as they are. Created ones are deleted at the end.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import secrets
import subprocess
import sys
from threading import Event
import time

from catalog import read_json, require
from devices import Emulators, Simulators, device_name
from matrix_runner import plan_jobs
from process_group import ProcessGroup, RunnerInterrupted, runner_signals
from report import aggregate, summarize

LIVE = Path(__file__).with_name("live.py")
LIMIT_S = 4 * 3600


def log(message):
    print(f"[parallel] {message}", file=sys.stderr, flush=True)


def live_command(job, root, adb, extra=()):
    """One `live.py` run. It starts its own firmware host on a free port."""
    device = job["device"]
    target = ["--udid", device["id"]] if job["platform"] == "ios" else ["--serial", device["id"], "--adb", adb]
    only = job["args"][job["args"].index("--only"):] if "--only" in job["args"] else []
    return [str(LIVE), "--output", str(root / device["name"]), *target, *only, *extra]


def run_job(job, root, command, cancelled):
    """Wait for one run. A stop reaches everything the run started."""
    name = job["device"]["name"]
    started = time.monotonic()
    with ProcessGroup() as group:
        group.start({"python3": sys.executable}, "python3", command)
        try:
            result = group.wait(LIMIT_S, cancelled=cancelled)
        except (InterruptedError, subprocess.TimeoutExpired):
            result = group.stop()
    (root / f"{name}.log").write_bytes(result.stdout + result.stderr)
    try:
        report = read_json(root / name / "report.json")
    except (OSError, ValueError):
        report = None
    outcome = {**job["device"], "seconds": round(time.monotonic() - started), "log": f"{name}.log",
               "report": f"{name}/report.json" if report else None, **summarize(report, result.returncode)}
    log(f"{name}: {outcome['verdict'] or 'no finished report'} {outcome['counts']}, exit {outcome['exit_code']}")
    return outcome


def run_all(jobs, root, command):
    """Run every job at the same time. Interrupting the caller stops them all."""
    cancelled = Event()
    with ThreadPoolExecutor(len(jobs)) as pool:
        running = [pool.submit(run_job, job, root, command(job), cancelled) for job in jobs]
        try:
            outcomes = [future.result() for future in running]
        except BaseException:
            cancelled.set()
            raise
    summary = {"exit_code": aggregate([o["exit_code"] for o in outcomes]), "devices": outcomes}
    (root / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    return summary


def create_all(manager, names, template, track):
    """Boot the devices together. The caller deletes what was tracked, also after a failure here."""
    with ThreadPoolExecutor(len(names)) as pool:
        return [f.result() for f in [pool.submit(manager.create, name, template, track) for name in names]]


def run(options, manager, command):
    require(options.create or options.leased, "Name leased devices with --serial or --udid, or create some with --create")
    require(len(set(options.leased)) == len(options.leased), "A device can run only one matrix")
    root = options.output.resolve()
    root.mkdir(parents=True, exist_ok=False, mode=0o700)
    leased = [manager.leased(identifier) for identifier in options.leased]
    created = []
    try:
        names = [device_name(secrets.token_hex(3), manager.platform, n + 1) for n in range(options.create)]
        fresh = create_all(manager, names, options.template, created.append) if names else []
        jobs = plan_jobs(leased + fresh, options.only)
        log(f"{len(jobs)} devices, output {root}")
        return run_all(jobs, root, lambda job: command(job, root))
    finally:
        for device in [] if options.keep_devices else created:
            try:
                manager.delete(device["name"])
            except (OSError, ValueError) as error:
                log(f"could not delete {device['name']}: {error}")


def main(argv=None):
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog='Example: python3 tools/parity/parallel.py --output target/matrix/run-1 --adb "simlock adb" '
               "--serial emulator-5586 --serial emulator-5588\nOptions after -- go to live.py.")
    parser.add_argument("--output", type=Path, required=True, help="new private directory for this run")
    parser.add_argument("--ios", action="store_true", help="use iOS simulators, which need macOS")
    parser.add_argument("--serial", dest="leased", action="append", default=[], help="leased emulator, once for each device")
    parser.add_argument("--udid", dest="leased", action="append", help="booted simulator for --ios, once for each device")
    parser.add_argument("--create", type=int, choices=range(9), default=0, help="throwaway devices to add")
    parser.add_argument("--template", help="existing AVD or simulator to copy for --create")
    parser.add_argument("--keep-devices", action="store_true", help="do not delete the created devices")
    parser.add_argument("--adb", default="adb", help='command that reaches Android devices, for example "simlock adb"')
    parser.add_argument("--only", help="regular expression over action test IDs")
    parser.add_argument("live", nargs="*", metavar="-- LIVE_OPTION", help="further live.py options")
    options = parser.parse_args(argv)
    with runner_signals():
        summary = run(options, Simulators() if options.ios else Emulators(options.adb),
                      lambda job, root: live_command(job, root, options.adb, options.live))
    print(json.dumps(summary, indent=2))
    return summary["exit_code"]


if __name__ == "__main__":
    try:
        sys.exit(main())
    except RunnerInterrupted:
        raise
    except (OSError, ValueError) as error:
        print(f"[parallel] {error}", file=sys.stderr)
        sys.exit(2)
