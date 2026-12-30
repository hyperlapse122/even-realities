"""Read and verify host binding receipts with the Python standard library."""

import hashlib
import json
from pathlib import Path
import sys

HOST_CRATES = ("bindgen", "even-testing", "even-emulator-core",
               "even-emulator-bridge", "even-protocol")
KOTLIN = "kotlin/dev/h82/evenrealities/testing/bindings/even_testing.kt"
SCHEMA = 1


def file_digest(path):
    with path.open("rb") as stream:
        digest = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
        return digest.hexdigest()


def digest_files(files):
    return {name: file_digest(path) for name, path in sorted(files.items())}


def host_inputs(root):
    paths = {root / name for name in (
        "Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "tools/bindings.py",
        "tools/binding_inputs.py", "crates/even-emulator-core/fonts/lens-cjk.gz",
    )}
    paths.update(p for p in (root / ".cargo").glob("config*")
                 if p.name in ("config", "config.toml"))
    # These crates are the local build dependencies of even-testing and even-bindgen.
    # even-sdk is a dev dependency of even-testing and does not enter the host library.
    for name in HOST_CRATES:
        crate = root / "crates" / name
        paths.add(crate / "Cargo.toml")
        paths.update(path for path in (crate / "src").rglob("*") if path.is_file())
        paths.update(crate / filename for filename in ("build.rs", "uniffi.toml")
                     if (crate / filename).is_file())
    paths.update((root / "scenarios").glob("*.json"))
    # Keep the extensions in sync with crates/even-testing/build.rs.
    paths.update(path for path in (root / "assets/renode").rglob("*")
                 if path.suffix in (".cs", ".resc", ".json", ".repl", ".md", ".txt")
                 and path.is_file())
    return digest_files({path.relative_to(root).as_posix(): path for path in paths})


def source_digest(inputs):
    manifest = json.dumps(inputs, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(manifest.encode("utf-8")).hexdigest()


def require_match(label, recorded, current):
    changed = sorted(name for name in recorded.keys() | current.keys()
                     if recorded.get(name) != current.get(name))
    if changed:
        raise ValueError(f"{label} changed since the host build:\n  " + "\n  ".join(changed))


def host_library(platform):
    return "libeven_testing.dylib" if platform == "darwin" else "libeven_testing.so"


def host_artifacts(host, apple, platform):
    library = host_library(platform)
    files = {f"host/{library}": host / library}
    files.update({f"host/{p.relative_to(host).as_posix()}": p
                  for p in (host / "kotlin").rglob("*") if p.is_file()})
    required = {f"host/{library}", f"host/{KOTLIN}"}
    if platform == "darwin":
        framework = "EvenTestingFFI.xcframework"
        files.update({f"apple/{p.relative_to(apple).as_posix()}": p
                      for folder in ("EvenTesting", framework)
                      for p in (apple / folder).rglob("*") if p.is_file()})
        required.update({"apple/EvenTesting/EvenTesting.swift", f"apple/{framework}/Info.plist"})
        for name in ("libeven_testing.a", "EvenTestingFFI.h", "module.modulemap"):
            if not any(key.startswith(f"apple/{framework}/") and Path(key).name == name
                       for key in files):
                raise ValueError(f"Missing host binding artifact {name} in {framework}")
    for name in sorted(required):
        if name not in files or not files[name].is_file():
            raise ValueError(f"Missing host binding artifact {name}")
    return digest_files(files)


def host_receipt(profile, inputs, host, apple, platform=sys.platform):
    return {
        "schema": SCHEMA,
        "platform": platform,
        "profile": profile,
        "sourceSha256": source_digest(inputs),
        "inputs": inputs,
        "artifacts": host_artifacts(host, apple, platform),
    }


def digest_map(value):
    return isinstance(value, dict) and bool(value) and all(
        isinstance(digest, str) and len(digest) == 64
        and all(c in "0123456789abcdef" for c in digest)
        for digest in value.values()
    )


def validate_host_receipt(receipt_path, host, apple, *, profile, source_root=None,
                          platform=sys.platform):
    """Return the verified receipt. Pass a source root for checkout freshness."""
    try:
        receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    except FileNotFoundError as error:
        raise ValueError(f"Missing host build receipt at {receipt_path}") from error
    except (UnicodeError, json.JSONDecodeError) as error:
        raise ValueError(f"Invalid host build receipt at {receipt_path}") from error
    if (not isinstance(receipt, dict) or receipt.get("schema") != SCHEMA
            or not digest_map(receipt.get("inputs")) or not digest_map(receipt.get("artifacts"))
            or receipt.get("sourceSha256") != source_digest(receipt["inputs"])):
        raise ValueError(f"Invalid host build receipt at {receipt_path}")
    if receipt.get("platform") != platform:
        raise ValueError(f"Host build platform is {receipt.get('platform')}, expected {platform}")
    if receipt.get("profile") != profile:
        raise ValueError(f"Host build profile is {receipt.get('profile')}, expected {profile}")
    if source_root is not None:
        require_match("Host inputs", receipt["inputs"], host_inputs(source_root))
    require_match("Host artifacts", receipt["artifacts"], host_artifacts(host, apple, platform))
    return receipt
