"""Create and check the shared harness report format."""

import json
import os
import re
import tempfile
import time
from collections import Counter
from copy import deepcopy
from pathlib import Path

from catalog import PLATFORMS, check_pointers, decode_json, index_by, plan_for, require


OUTCOMES = ("not_run", "passed", "failed", "unconfirmed", "skipped")
INTERRUPTS = {2: "SIGINT", 15: "SIGTERM"}
FAULT_LIMITS = {
    "drop-every": (1, 2**53 - 1),
    "delay-ms": (0, 10000),
    "disconnect-after": (1, 2**53 - 1),
    "battery": (0, 100),
    "soak": (1, 10000),
}


def judge(steps, stop=None):
    if stop and "couldNotRun" in stop:
        return dict(verdict="could_not_run", exit_code=2, reason=stop["couldNotRun"])
    signal = stop.get("interrupted") if stop else None
    first_open = next((s for s in steps if s["outcome"] in ("failed", "skipped", "unconfirmed")), None)
    reason = None
    if signal is not None:
        reason = f"interrupted by {INTERRUPTS[signal]}"
    elif first_open is not None:
        name = first_open["id"]
        detail = first_open["detail"]
        reason = (f"step {name} was skipped" if first_open["outcome"] == "skipped"
                  else f"step {name}: {'null' if detail is None else detail}")
    outcomes = {s["outcome"] for s in steps}
    if "failed" in outcomes:
        return dict(verdict="failed", exit_code=1, reason=reason)
    if signal is not None:
        return dict(verdict="interrupted", exit_code=128 + signal, reason=reason)
    if outcomes == {"passed"}:
        return dict(verdict="passed", exit_code=0, reason=None)
    return dict(verdict="incomplete", exit_code=3, reason=reason)


def aggregate(codes):
    def rank(code):
        return 4 if code >= 128 else {0: 0, 3: 1, 2: 2}.get(code, 3)

    return max(reversed(codes), key=rank, default=2)


def process_exit_code(codes, planned, signal):
    if signal is None or (planned == 1 and len(codes) == 1):
        return aggregate(codes)
    return aggregate([*codes, 128 + signal])


class Report:
    """Persist progress atomically inside a fresh, caller-owned run directory."""

    def __init__(self, path, *, scenario, steps, repro, matrix, clock=time.monotonic):
        index_by(steps, "id", "report steps")
        self.path = path
        self.clock = clock
        self.started = clock()
        report = {
            "schema_version": 1, "scenario": scenario, "mode": "unattended",
            "verdict": "unfinished", "exit_code": None, "reason": None,
            "steps": [dict(id=s["id"], op=s["op"], outcome="not_run", detail=None) for s in steps],
            "firmware": {"g2": None, "r1": None}, "repro": repro, "matrix": {**matrix, "entries": {}},
        }
        self._save(report, initial=True)

    def _save(self, report, *, initial=False):
        report = deepcopy(report)
        report["elapsed_ms"] = int((self.clock() - self.started) * 1000)
        pending = tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=self.path.parent, delete=False)
        temporary = Path(pending.name)
        try:
            with pending:
                json.dump(report, pending, indent=2, ensure_ascii=False, allow_nan=False)
                pending.write("\n")
            if initial:
                # Claim the final name without replacing another writer's report.
                os.link(temporary, self.path)
            else:
                temporary.replace(self.path)
        finally:
            temporary.unlink(missing_ok=True)
        self._report = report

    def describe_firmware(self, firmware):
        if self._report["verdict"] == "unfinished":
            self._save({**self._report, "firmware": firmware})

    def record(self, step_id, outcome, detail, entry):
        if self._report["verdict"] != "unfinished":
            return
        require(outcome in OUTCOMES and outcome != "not_run", f"Invalid result for {step_id}: {outcome!r}")
        report = deepcopy(self._report)
        step = next((s for s in report["steps"] if s["id"] == step_id), None)
        require(step is not None, f"Unknown step {step_id}")
        step.update(outcome=outcome, detail=detail)
        report["matrix"]["entries"][step_id] = entry
        self._save(report)

    def finish(self, stop=None):
        if self._report["verdict"] == "unfinished":
            self._save({**self._report, **judge(self._report["steps"], stop)})
        return deepcopy(self._report)


def firmware_of(paths, inspect):
    def info(path, version):
        if not path:
            return None
        inspected = inspect(path)
        return dict(version=version(inspected) or "unknown", sha256=inspected["sha256"], file=path)

    main = paths.get("g2_main")
    return {
        "g2": (info(main, lambda _: None) if main
               else info(paths.get("g2_bundle"), lambda image: image.get("bundle", {}).get("version"))),
        "r1": info(paths.get("r1_app"), lambda image: image.get("version")),
    }


def artifact(root, name, *, allow_empty=False):
    require(isinstance(name, str) and name and not re.search(r"[\\:\x00]", name),
            f"Invalid run asset path {name!r}")
    parts = name.split("/")
    require(all(part not in ("", ".", "..") for part in parts), f"Invalid run asset path {name!r}")
    root = root.resolve()
    path = root.joinpath(*parts)
    require(path.resolve() == path, f"Run asset {name!r} uses a symlink or escapes {root}")
    require(path.is_file(), f"Missing run asset {path}")
    require(allow_empty or path.stat().st_size > 0, f"Empty run asset {path}")
    return path


def screenshot(root, name):
    with artifact(root, name).open("rb") as image:
        require(image.read(8) == b"\x89PNG\r\n\x1a\n", f"Run screenshot {name!r} is not a PNG")


def mounted_interactions(path):
    """Extract successful interactions with the current action from a mounted log."""
    current = None
    interactions = {}
    with path.open(encoding="utf-8") as log:
        for number, line in enumerate(log, start=1):
            if not line.strip():
                continue
            try:
                event = json.loads(line)
                if event.get("action"):
                    current = event["action"]
                if current is None or event.get("target") != current or event.get("ok") is not True:
                    continue
                if event.get("op") == "touch" and event.get("receipt") == current:
                    interactions[current] = "touch"
                elif event.get("op") == "tap":
                    interactions.setdefault(current, "tap")
            except (ValueError, AttributeError, TypeError) as error:
                raise ValueError(f"Invalid interaction at {path}:{number}: {error}") from error
    return interactions


def validate_faults(faults):
    require(isinstance(faults, dict), "Report faults must be an object")
    for name, setting in faults.items():
        require(name in FAULT_LIMITS, f"Unknown fault setting {name!r}")
        lower, upper = FAULT_LIMITS[name]
        require(type(setting) is int and lower <= setting <= upper,
                f"Fault setting {name!r} needs an integer between {lower} and {upper}")


def validate_fault_log(path, faults):
    with path.open(encoding="utf-8") as log:
        first = decode_json(log.readline(), f"{path}:1")
        require(isinstance(first, dict) and first.get("kind") == "configuration",
                f"{path}:1 must record the fault configuration")
        options = first.get("options")
        validate_faults(options)
        require(options == faults, f"{path}:1 configuration differs from the report")
        previous = 0
        battery_seen = False
        for number, line in enumerate(log, 2):
            location = f"{path}:{number}"
            event = decode_json(line, location)
            require(isinstance(event, dict), f"{location} needs a fault event object")
            kind = event.get("kind")
            if kind == "battery":
                soc = event.get("soc")
                require(not battery_seen and not previous and type(soc) is int and soc == faults.get("battery"),
                        f"{location} has an unexpected battery record")
                battery_seen = True
                continue
            count = event.get("notification")
            require(type(count) is int and count > previous, f"{location} needs an increasing notification index")
            previous = count
            packet = event.get("packet")
            require(isinstance(packet, dict) and packet.get("type") == "notification",
                    f"{location} needs a notification packet")
            expected = None
            if count == faults.get("disconnect-after"):
                expected = "disconnect"
            elif "drop-every" in faults and count % faults["drop-every"] == 0:
                expected = "drop"
            elif faults.get("delay-ms", 0) > 0:
                expected = "delay"
            require(expected is not None and kind == expected, f"{location} disagrees with the fault configuration")
            if kind == "delay":
                delay = event.get("ms")
                require(type(delay) is int and delay == faults["delay-ms"], f"{location} has the wrong delay")


def _stop(report):
    verdict, reason = report["verdict"], report["reason"]
    if verdict == "could_not_run":
        require(isinstance(reason, str) and reason.strip(), "could_not_run needs a reason")
        return {"couldNotRun": reason}
    for signal, name in INTERRUPTS.items():
        if reason == f"interrupted by {name}":
            return {"interrupted": signal}
    return None


def _validate_shared(report, steps):
    require(type(report["schema_version"]) is int and report["schema_version"] == 1,
            "Expected report schema version 1")
    scenario = report["scenario"]
    require(isinstance(scenario, dict) and scenario.get("id") == "action-matrix",
            "Expected an action-matrix report")
    require(report["mode"] == "unattended", "Expected unattended report mode")
    require(isinstance(report["repro"], str) and report["repro"].strip(), "Report needs a repro string")
    elapsed = report["elapsed_ms"]
    require(type(elapsed) is int and elapsed >= 0, "Report elapsed_ms must be a nonnegative integer")
    firmware = report["firmware"]
    require(isinstance(firmware, dict) and set(firmware) == {"g2", "r1"}, "Invalid report firmware")
    for side, image in firmware.items():
        if image is None:
            continue
        require(isinstance(image, dict) and all(isinstance(image.get(k), str) and image[k].strip()
                                                for k in ("version", "sha256", "file"))
                and re.fullmatch(r"[0-9a-fA-F]{64}", image["sha256"]), f"Invalid {side} firmware metadata")
    reason = report["reason"]
    code = report["exit_code"]
    require(reason is None or isinstance(reason, str), "Report reason must be text or null")
    if report["verdict"] == "unfinished":
        require(code is None and reason is None, "Unfinished reports must have null exit_code and reason")
        return
    expected = judge(steps, _stop(report))
    require(type(code) is int and all(report[k] == v for k, v in expected.items()),
            f"Report verdict, exit code or reason disagrees with its steps (expected {expected})")


def validate_report(catalog, report, root, *, platform, run_id, device, actions=(),
                    process_code=None, require_screenshots=False, mounted_log=None, touch_only=False):
    """Check an archived report against an independently selected run and catalog scope."""
    require(platform in PLATFORMS, f"Unknown platform {platform!r}")
    require(isinstance(run_id, str) and run_id.strip(), "Expected run ID must be nonempty")
    require(device is None or isinstance(device, str) and device.strip(), "Invalid expected device ID")
    require(process_code is None or type(process_code) is int and 0 <= process_code <= 255,
            "Recorded process exit code must be an integer between 0 and 255 or null")
    matrix = report["matrix"]
    require(matrix.get("platform") == platform and matrix.get("run_id") == run_id
            and "device" in matrix and matrix["device"] == device,
            "Stale report or different platform, run ID, or device")
    require(not matrix.get("planted") and not matrix.get("record"),
            "Planted and record-only runs cannot serve as parity evidence")
    faults = matrix.get("faults", {})
    validate_faults(faults)
    log = root / "faults.jsonl"
    if log.exists() or log.is_symlink():
        validate_fault_log(artifact(root, log.name), faults)
    interactions = {}
    if mounted_log is not None:
        require(platform == "android" and "Native action matrix (rn)" in report["scenario"]["name"],
                "Mounted interactions require a mounted Android matrix report")
        interactions = mounted_interactions(artifact(root, mounted_log, allow_empty=True))
    filtered = matrix.get("only") is not None
    require(filtered == bool(actions), "Report selection differs from the requested scope")
    selected = catalog.selected(actions)
    steps = report["steps"]
    by_id = index_by(steps, "id", "report steps")
    require(list(by_id) == selected, "Report steps differ from the selected actions or their order")
    entries = matrix["entries"]
    require(isinstance(entries, dict), "Report entries must be an object")
    require(entries.keys() <= by_id.keys(), "Report has evidence for an unknown action")
    plan_counts = Counter()
    attachments = set()
    for test_id, step in by_id.items():
        outcome = step.get("outcome")
        require(outcome in OUTCOMES, f"{test_id} has unknown result {outcome!r}")
        detail = step["detail"]
        require(detail is None or isinstance(detail, str), f"{test_id} detail must be text or null")
        plan = plan_for(catalog.entries[test_id], platform, filtered)
        plan_counts[plan["outcome"]] += 1
        require(step.get("op") == ("tap" if plan["tap"] else "expect"), f"{test_id} has the wrong operation")
        if outcome == "not_run":
            require(test_id not in entries and detail is None, f"{test_id} has results before it ran")
            continue
        if outcome != "passed" and test_id not in entries:
            continue
        entry = entries.get(test_id)
        require(isinstance(entry, dict) and entry.get("plan") == plan["outcome"],
                f"{test_id} needs evidence for the selected plan ({plan['outcome']})")
        if outcome == "passed":
            pointers = entry.get("evidence")
            check_pointers(plan["outcome"], pointers, test_id)
            marker = entry.get("markerSeq")
            require(type(marker) is int and marker >= 0, f"{test_id} needs an evidence marker")
            for pointer in pointers:
                for wire_seq in re.findall(r"\bwire_(?:in|out) \S+#(\d+)\b", pointer):
                    require(int(wire_seq) > marker, f"{test_id} references traffic before its evidence marker")
            if plan["outcome"] != "pass":
                require(entry.get("reason") == plan["reason"], f"{test_id} needs the stated plan reason")
            if require_screenshots or mounted_log is not None:
                require("attachment" in entry, f"{test_id} is missing a screenshot attachment")
            if mounted_log is not None and plan["tap"]:
                interaction = interactions.get(test_id)
                require(interaction is not None, f"{test_id} needs a successful tap or touch receipt")
                require(not touch_only or interaction == "touch", f"{test_id} has a tap without a touch receipt")
                if interaction == "touch":
                    screenshot(root, f"device/before-{test_id}.png")
        if "attachment" in entry:
            name = entry["attachment"]
            screenshot(root, name)
            require(name not in attachments, f"{test_id} reuses a screenshot from another action")
            attachments.add(name)
    _validate_shared(report, steps)
    if process_code is not None and report["exit_code"] is not None:
        require(process_code == report["exit_code"], "Process exit code disagrees with its report")
    result = {**summarize(report, process_code), "plan_counts": dict(plan_counts)}
    if mounted_log is not None:
        result["interactions"] = interactions
    return result


def summarize(report, process_code):
    finished = report is not None and report["verdict"] != "unfinished"
    steps = report["steps"] if report else []
    valid_code = process_code in (0, 1, 2, 3, 130, 143)
    code = process_code if valid_code and (process_code != 0 or (finished and report["verdict"] == "passed")) else 1
    return {
        "exit_code": code,
        "verdict": report["verdict"] if finished else None,
        "reason": report["reason"] if report else None,
        "elapsed_ms": report["elapsed_ms"] if report else None,
        "actions": len(steps),
        "counts": dict(Counter(s["outcome"] for s in steps)),
        "not_passed": [s["id"] for s in steps if s["outcome"] != "passed"],
    }
