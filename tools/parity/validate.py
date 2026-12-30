#!/usr/bin/env python3
"""Check the action inventory or inspect saved parity evidence."""

import argparse
import json
import os
import re
import shlex
import sys
from pathlib import Path

from catalog import Catalog, PARITY, PLATFORMS, plan_for, read_json, require
from evidence import Window
from freshness import fingerprint, reusable_build
from history import collect, write_tsv
from report import validate_report
from timing import check_window


def parser_for_cli():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--actions-json", type=Path, default=PARITY / "actions.json",
                        help="original action registry")
    parser.add_argument("--native-tsv", type=Path, default=PARITY / "native.tsv",
                        help="native action inventory")
    parser.add_argument("--expectations", type=Path, default=PARITY / "expectations.json",
                        help="original action plans in JSON")
    commands = parser.add_subparsers(dest="command")
    plan = commands.add_parser("plan", help="list native action plans and build routes without operating devices",
                               allow_abbrev=False)
    plan.add_argument("--android", action="append", default=[], metavar="SERIAL")
    plan.add_argument("--ios", action="append", default=[], metavar="UDID")
    plan.add_argument("--only", metavar="REGEX", help="filter original test IDs in source order")
    inventory = commands.add_parser("inventory", help="check the inventory and count action statuses",
                                    allow_abbrev=False)
    inventory.add_argument("--history", type=Path, default=PARITY,
                           help="directory containing android/full-matrix.tsv and ios/full-matrix.tsv")
    report = commands.add_parser("report", help="check a saved report against its expected run",
                                 allow_abbrev=False)
    report.add_argument("report_file", type=Path)
    report.add_argument("--platform", choices=PLATFORMS, required=True)
    report.add_argument("--run-id", required=True)
    report.add_argument("--device", help="recorded device identifier, omit for a null device")
    report.add_argument("--action", action="append", default=[],
                        help="selected original test ID, repeat for each action in a filtered run")
    report.add_argument("--process-code", type=int, required=True, help="recorded process exit code")
    report.add_argument("--require-screenshots", action="store_true",
                        help="require a screenshot attachment for every passed step")
    report.add_argument("--mounted-log", help="run-relative mounted Android interaction log")
    report.add_argument("--touch-only", action="store_true", help="require touch receipts with --mounted-log")
    replay = commands.add_parser("replay", help="evaluate one plan against a saved evidence window",
                                 allow_abbrev=False)
    replay.add_argument("capture", type=Path)
    replay.add_argument("--action", required=True, help="original test ID")
    replay.add_argument("--platform", choices=PLATFORMS, required=True)
    replay.add_argument("--run-id", required=True)
    replay.add_argument("--filtered", action="store_true", help="use the filtered plan overrides")
    history = commands.add_parser("mounted-history", help="combine mounted Android attempts in run order",
                                  allow_abbrev=False)
    history.add_argument("manifest", type=Path, help="JSON describing the saved runs, oldest first")
    history.add_argument("--touch-only", action="store_true", help="require a touch receipt for every passed tap")
    history.add_argument("--tsv", action="store_true", help="emit the latest result for each action as TSV")
    build = commands.add_parser("build-record", help="calculate or verify a saved build fingerprint",
                                allow_abbrev=False)
    build.add_argument("--root", type=Path, required=True, help="root of declared source inputs")
    build.add_argument("--manifest", type=Path, required=True, help="JSON listing inputs and settings")
    build.add_argument("--record", type=Path, help="saved build record to check for reuse")
    return parser


def run(args):
    if args.command == "build-record":
        current = fingerprint(args.root, read_json(args.manifest))
        if args.record is None:
            return 0, {"sources": current}
        reusable = reusable_build(args.record, current) is not None
        return (0 if reusable else 1), {"sources": current, "reusable": reusable}

    catalog = Catalog(args.actions_json, args.native_tsv, args.expectations)
    if args.command == "plan":
        from matrix_runner import android_build_parameters, filter_actions, plan_jobs
        devices = [{"platform": p, "id": identifier} for p in ("android", "ios")
                   for identifier in getattr(args, p)]
        require(devices and all(d["id"].strip() for d in devices), "Supply a native device identifier")
        require(len({(d["platform"], d["id"]) for d in devices}) == len(devices),
                "Use each device only once")
        entries = list(catalog.entries.values())
        if args.only is not None:
            entries = filter_actions(args.only, entries)
        require(entries, "The filter did not select any actions")
        jobs = plan_jobs(devices, args.only)
        for job in jobs:
            platform = job["platform"]
            if platform == "android":
                job["buildEnvironment"] = android_build_parameters(job["device"]["id"], os.environ)
            job["actions"] = [
                {"testID": entry["action"],
                 "expected": plan_for(entry, platform, args.only is not None)["outcome"]}
                for entry in entries
            ]
        return 0, {"jobs": jobs}
    if args.command == "inventory":
        historical = {p: catalog.historical(p, args.history / p / "full-matrix.tsv")
                      for p in ("android", "ios")}
        return 0, dict(actions=len(catalog.entries), inventory=catalog.counts(), historical=historical)

    if args.command == "mounted-history":
        result = collect(catalog, read_json(args.manifest), args.manifest.parent, touch_only=args.touch_only)
        return (0 if result["complete"] else 1), result

    if args.command == "report":
        require(not args.touch_only or args.mounted_log, "--touch-only requires --mounted-log")
        report = read_json(args.report_file)
        result = validate_report(
            catalog, report, args.report_file.parent, platform=args.platform, run_id=args.run_id,
            device=args.device, actions=args.action, process_code=args.process_code,
            require_screenshots=args.require_screenshots, mounted_log=args.mounted_log,
            touch_only=args.touch_only,
        )
        return result["exit_code"], result

    capture = read_json(args.capture)
    require(all(capture.get(key) == value for key, value in (
        ("action", args.action), ("platform", args.platform), ("run_id", args.run_id)
    )) and capture.get("filtered", False) is args.filtered,
            "Stale capture or different action, platform, run ID, or filter mode")
    catalog.selected([args.action])
    plan = plan_for(catalog.entries[args.action], args.platform, args.filtered)
    result = Window(capture, catalog.heartbeats).evaluate(plan)
    timing_error = check_window(plan, capture)
    if timing_error:
        result["errors"].append(timing_error)
    result["plan"] = plan["outcome"]
    command = [sys.executable, "-B", str(Path(__file__).resolve())]
    for flag, path in (("actions-json", args.actions_json), ("native-tsv", args.native_tsv),
                       ("expectations", args.expectations)):
        command.append(f"--{flag}={path.resolve()}")
    command.extend(("replay", str(args.capture.resolve()), f"--platform={args.platform}",
                    f"--run-id={args.run_id}", f"--action={args.action}"))
    if args.filtered:
        command.append("--filtered")
    result["repro"] = shlex.join(command)
    return (1 if result["errors"] else 0), result


def main(argv=None):
    parser = parser_for_cli()
    args = parser.parse_args(argv)
    if args.command is None:
        parser.print_help()
        return 2
    try:
        code, result = run(args)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError, re.error) as error:
        print(f"Cannot validate {args.command}: {error}", file=sys.stderr)
        return 2
    if args.command == "mounted-history" and args.tsv:
        write_tsv(result)
    else:
        print(json.dumps(result, indent=2, ensure_ascii=False))
    return code


if __name__ == "__main__":
    sys.exit(main())
