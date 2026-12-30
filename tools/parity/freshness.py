"""Fingerprint declared build inputs and keep output names isolated."""

import hashlib
import json
import os
import re
import secrets
import shutil
import tempfile
from pathlib import Path, PurePosixPath

from catalog import PLATFORMS, read_json, require

DEFAULT_ANDROID = "emulator-5554"
DEFAULT_IOS = "98415AB3-603D-4E3D-82B1-5D5D2C8A3926"


def device_for(platform, env):
    if platform == "android":
        return env.get("ANDROID_SERIAL", DEFAULT_ANDROID)
    if platform == "ios":
        return env.get("IOS_SIM_UDID", DEFAULT_IOS)
    return None


def new_run_id(env):
    if "MATRIX_RUN_ID" in env:
        return env["MATRIX_RUN_ID"]
    return secrets.token_hex(4)


def _check_run_id(run_id):
    require(re.fullmatch(r"[A-Za-z0-9_-]{1,64}", run_id), f"Invalid run ID {run_id!r}")


def device_file(run_id, name, directory="/sdcard"):
    """Name a file in an exported Android run without contacting the device."""
    _check_run_id(run_id)
    require(re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", name) and name not in (".", ".."),
            f"Invalid device filename {name!r}")
    return PurePosixPath(directory) / f"odd-realities-{run_id}-{name}"


def run_directory(root, platform, device, run_id, *, planted=False):
    require(platform in PLATFORMS, f"Unknown platform {platform!r}")
    _check_run_id(run_id)
    require(device is None or isinstance(device, str) and device.strip(), f"Invalid device ID {device!r}")
    tag = platform
    if device is not None and device != device_for(platform, {}):
        slug = re.sub(r"[^a-z0-9]+", "-", device.lower()).strip("-")[:32] or "device"
        digest = hashlib.sha256(device.encode()).hexdigest()[:16]
        tag = f"{tag}-{slug}-{digest}"
    if planted:
        tag += "-planted"
    target = root / tag / run_id
    require(target.resolve().is_relative_to(root.resolve()), f"Run directory escapes {root}")
    return target


def create_run_directory(root, platform, device, run_id, *, planted=False):
    """Claim a fresh directory. A reused run ID cannot overwrite an earlier run."""
    target = run_directory(root, platform, device, run_id, planted=planted)
    require(target.resolve() == root.resolve() / target.parent.name / target.name,
            f"Run directory uses a symlink: {target}")
    target.mkdir(parents=True)
    return target


def _digest(path):
    sha = hashlib.sha256()
    with path.open("rb") as data:
        for chunk in iter(lambda: data.read(128 * 1024), b""):
            sha.update(chunk)
    return sha.hexdigest()


def fingerprint(root, manifest):
    """Hash file identities, bytes and explicit settings for the current working tree."""
    root = root.resolve()
    inputs = manifest["inputs"]
    settings = manifest["settings"]
    require(isinstance(inputs, list) and inputs, "Build manifest needs a nonempty inputs list")
    require(isinstance(settings, dict), "Build manifest settings must be an object")
    files = set()
    for name in inputs:
        require(isinstance(name, str) and name and not re.search(r"[\\:\x00]", name)
                and all(part not in ("", ".", "..") for part in name.split("/")),
                f"Invalid build input {name!r}")
        path = root / name
        require(path.resolve() == path, f"Build input must be inside the root without symlinks: {name!r}")
        require(path.is_file() or path.is_dir(), f"Missing build input {name!r}")
        candidates = path.rglob("*") if path.is_dir() else (path,)
        for candidate in candidates:
            require(not candidate.is_symlink(), f"Build input is a symlink: {candidate}")
            if not candidate.is_dir():
                require(candidate.is_file(), f"Build input is not a regular file: {candidate}")
                files.add(candidate)
    require(files, "Build inputs contain no files")
    content = {path.relative_to(root).as_posix(): _digest(path) for path in sorted(files)}
    payload = {"files": content, "settings": settings}
    names = manifest.get("environment", [])
    require(isinstance(names, list) and all(isinstance(name, str) and re.fullmatch(r"[A-Z_][A-Z0-9_]*", name)
                                          for name in names),
            "Build manifest environment must list environment variable names")
    if names:
        payload["environment"] = {name: os.environ.get(name) for name in names}
    serialized = json.dumps(payload, sort_keys=True, separators=(",", ":"), allow_nan=False)
    return hashlib.sha256(serialized.encode()).hexdigest()


def reusable_build(record_path, current):
    """Return a usable record, or None for an old, missing, or invalid one."""
    from report import artifact

    try:
        record = read_json(record_path)
        if record["sources"] != current:
            return None
        artifact(record_path.parent, record["app"])
    except (OSError, ValueError, KeyError, TypeError, RuntimeError):
        return None
    return record


def ensure_build(root, manifest, output, build, *, timeout=0):
    """Reuse a current record or publish the file produced by build(staging)."""
    from locks import acquire_lock
    from report import artifact

    output = output.resolve()
    record_path = output / "matrix-build.json"
    with acquire_lock(output, "build", timeout=timeout):
        sources = fingerprint(root, manifest)
        saved = reusable_build(record_path, sources)
        if saved is not None:
            return saved
        staging = Path(tempfile.mkdtemp(prefix="artifact-", dir=output))
        try:
            app = artifact(staging, build(staging))
            require(fingerprint(root, manifest) == sources, "Build inputs changed during the build")
            record = {"sources": sources, "app": app.relative_to(output).as_posix()}
            with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=output, delete=False) as pending:
                pending_path = Path(pending.name)
            try:
                pending_path.write_text(json.dumps(record) + "\n", encoding="utf-8")
                pending_path.replace(record_path)
            finally:
                pending_path.unlink(missing_ok=True)
        except BaseException:
            shutil.rmtree(staging)
            raise
        return record
