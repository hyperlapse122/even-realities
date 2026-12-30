"""Host-side matrix planning and the bounded action filter."""

import json
import subprocess
import sys

from catalog import require
from process_group import ProcessGroup


_FILTER = r"""
import json
import re
import sys

pattern, actions = json.load(sys.stdin)
try:
    # Accept the named capture and reference spellings used by JS callers.
    pattern = re.sub(r"(?<!\\)\(\?<([a-zA-Z_]\w*)>", r"(?P<\1>", pattern)
    pattern = re.sub(r"(?<!\\)\\k<([a-zA-Z_]\w*)>", r"(?P=\1)", pattern)
    search = re.compile(pattern, re.ASCII).search
except (re.error, RecursionError, OverflowError) as exc:
    sys.exit(f"Invalid regular expression: {exc}")
json.dump([search(action) is not None for action in actions], sys.stdout)
"""


def plan_jobs(devices, only=None):
    """Run the entire ordered plan on each device, forwarding any filter verbatim."""
    require(only is None or isinstance(only, str), "Matrix filter must be a string")
    jobs = []
    for device in devices:
        platform = device["platform"]
        require(platform in ("android", "ios"), "Invalid native matrix platform")
        args = [platform, "--reuse-build"]
        if only is not None:
            args.extend(("--only", only))
        jobs.append({"platform": platform, "device": device, "args": args})
    return jobs


def filter_actions(pattern, entries, *, timeout_ms=2000):
    """Apply a bounded regex to action IDs in an isolated runner."""
    require(isinstance(pattern, str), "Matrix filter must be a string")
    require(type(timeout_ms) is int and 0 < timeout_ms <= 86400000,
            "Regex timeout must be a positive number of milliseconds up to one day")
    entries = list(entries)
    actions = [entry["action"] for entry in entries]
    require(all(isinstance(action, str) for action in actions), "Action IDs must be strings")
    data = json.dumps([pattern, actions]).encode()
    try:
        with ProcessGroup() as child:
            child.start({"python3": sys.executable}, "python3", ["-I", "-S", "-c", _FILTER],
                        input_data=data, env={})
            result = child.wait(timeout_ms / 1000)
    except subprocess.TimeoutExpired as error:
        raise TimeoutError(f"--only regex exceeded {timeout_ms} ms") from error
    if result.returncode != 0:
        raise ValueError(f"--only regex worker failed: {result.stderr.decode(errors='replace').strip()}")
    matches = json.loads(result.stdout)
    require(isinstance(matches, list) and len(matches) == len(entries) and
            all(type(match) is bool for match in matches), "Invalid regex worker response")
    return [entry for entry, match in zip(entries, matches) if match]


def android_bridge_route(serial, environment):
    """Resolve only the app's initial URL. No tunnel or device is opened."""
    import re
    match = re.fullmatch(r"emulator-([0-9]+)", serial)
    if not match or environment.get("MATRIX_ANDROID_REVERSE") == "1":
        return {"direct": False, "port": 47811}
    custom = environment.get("MATRIX_BRIDGE_PORT", "")
    require(isinstance(custom, str) and re.fullmatch(r"[0-9]{0,5}", custom),
            "Use a numeric MATRIX_BRIDGE_PORT")
    port = int(custom or 0) or 47811 + int(match[1]) - 5554
    require(1 <= port <= 65535, "Android bridge port is outside 1..65535")
    return {"direct": True, "port": port}


def android_build_parameters(serial, environment):
    route = android_bridge_route(serial, environment)
    host = "10.0.2.2" if route["direct"] else "127.0.0.1"
    return {"EVEN_EMULATOR_WS_URL": f"ws://{host}:{route['port']}/"}


def ensure_android_build(root, manifest, output, serial, environment, build):
    """Pass the route to a native builder and invalidate artifacts on route changes."""
    from freshness import ensure_build
    params = android_build_parameters(serial, environment)
    inputs = {**manifest, "settings": {**manifest["settings"], **params}}
    record = ensure_build(root, inputs, output, lambda staging: build(staging, params))
    return {**record, **android_bridge_route(serial, environment)}
