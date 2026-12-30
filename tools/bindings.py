#!/usr/bin/env python3
"""Build local native SDK inputs from one locked Cargo workspace."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

if __package__:
    from . import binding_inputs
else:
    import binding_inputs

ROOT = Path(__file__).resolve().parent.parent
BUILD_ROOT = ROOT
TARGET = ROOT / "target"
DIST = TARGET / "dist"
APPLE = ROOT / "apple/Generated"
ABI = {
    "arm64-v8a": ("aarch64-linux-android", "aarch64-linux-android"),
    "x86_64": ("x86_64-linux-android", "x86_64-linux-android"),
    "armeabi-v7a": ("armv7-linux-androideabi", "armv7a-linux-androideabi"),
    "x86": ("i686-linux-android", "i686-linux-android"),
}


def run(*args, env=None):
    subprocess.run(args, check=True, cwd=BUILD_ROOT, env=env)


def build(crate, target=None, env=None):
    options = ["--release"] if profile == "release" else []
    if target:
        options.extend(["--target", target])
    run("cargo", "build", "--locked", "-p", crate, *options, env=env)
    return TARGET / (target or "") / profile


def plain_messages(kotlin):
    """UniFFI builds an exception's message from its field names. Apps show the message, so keep the text alone."""
    return kotlin.replace('get() = "detail=${ `detail` }"', "get() = `detail`")


def generate(source, language, destination):
    destination.mkdir(parents=True, exist_ok=True)
    if language == "kotlin":
        with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
            run(TARGET / "debug/even-bindgen", "generate", "--no-format",
                "--metadata-no-deps", "--language", language, "--out-dir", temp, source)
            expected = Path(temp) / "dev/h82/evenrealities"
            if not expected.is_dir() or not list(expected.rglob("*.kt")):
                raise ValueError("No Kotlin bindings under dev.h82.evenrealities")
            for path in expected.rglob("*.kt"):
                path.write_text(plain_messages(path.read_text(encoding="utf-8")), encoding="utf-8")
            shutil.rmtree(destination)
            shutil.move(temp, destination)
        return
    run(TARGET / "debug/even-bindgen", "generate", "--no-format",
        "--metadata-no-deps", "--language", language, "--out-dir", destination, source)


def xcframework(out, module, libraries):
    APPLE.mkdir(parents=True, exist_ok=True)
    swift = APPLE / module
    swift.mkdir(exist_ok=True)
    ffi = module + "FFI"
    headers = out / "headers"
    # SwiftPM copies all static XCFramework headers into one include tree.
    module_headers = headers / ffi
    module_headers.mkdir(parents=True)
    shutil.copy(out / (ffi + ".h"), module_headers)
    shutil.copy(out / (ffi + ".modulemap"), module_headers / "module.modulemap")
    flags = []
    for lib in libraries:
        flags.extend(["-library", lib, "-headers", headers])
    name = ffi + ".xcframework"
    run("xcodebuild", "-create-xcframework", *flags, "-output", out / name)
    if (APPLE / name).exists():
        shutil.rmtree(APPLE / name)
    shutil.move(out / name, APPLE / name)
    shutil.copy(out / (module + ".swift"), swift)


def host():
    native = build("even-testing")
    folder = DIST / "host"
    name = binding_inputs.host_library(sys.platform)
    folder.mkdir(parents=True)
    with tempfile.TemporaryDirectory(dir=TARGET) as tmp:
        out = Path(tmp)
        lib = out / name
        # Both generators read the same snapshot even if Cargo rebuilds the native target.
        shutil.copy2(native / name, lib)
        generate(lib, "kotlin", folder / "kotlin")
        if sys.platform != "darwin":
            shutil.copy2(lib, folder)
            return
        linker = subprocess.check_output(["xcrun", "--sdk", "macosx", "--find", "clang"], text=True).strip()
        for arch in ("X86_64", "AARCH64"):
            os.environ[f"CARGO_TARGET_{arch}_APPLE_DARWIN_LINKER"] = linker
        for triple in ("x86_64-apple-darwin", "aarch64-apple-darwin"):
            built = build("even-testing", triple)
            snapshot = out / triple
            snapshot.mkdir()
            for filename in (name, "libeven_testing.a"):
                shutil.copy2(built / filename, snapshot)
        intel = out / "x86_64-apple-darwin"
        arm = out / "aarch64-apple-darwin"
        run("xcrun", "lipo", "-create", intel / name, arm / name, "-output", folder / name)
        generate(lib, "swift", out)
        archive = out / "libeven_testing.a"
        run("xcrun", "lipo", "-create", intel / archive.name, arm / archive.name,
            "-output", archive)
        xcframework(out, "EvenTesting", [archive])


def ios():
    for target in ["aarch64_apple_ios", "aarch64_apple_ios_sim", "x86_64_apple_ios"]:
        sdk = "iphonesimulator" if target != "aarch64_apple_ios" else "iphoneos"
        for name, tool in [("CC", "clang"), ("AR", "ar")]:
            os.environ[f"{name}_{target}"] = subprocess.check_output(
                ["xcrun", "--sdk", sdk, "--find", tool], text=True).strip()
        os.environ[f"CARGO_TARGET_{target.upper()}_LINKER"] = os.environ[f"CC_{target}"]
    native = build("even-sdk")
    with tempfile.TemporaryDirectory(dir=TARGET) as tmp:
        out = Path(tmp)
        generate(native / "libeven_sdk.dylib", "swift", out)
        device = build("even-sdk", "aarch64-apple-ios")
        sims = [build("even-sdk", t) / "libeven_sdk.a"
                for t in ["aarch64-apple-ios-sim", "x86_64-apple-ios"]]
        run("xcrun", "lipo", "-create", *sims, "-output", out / "libeven_sdk.a")
        xcframework(out, "EvenRealitiesCore", [native / "libeven_sdk.a",
                    device / "libeven_sdk.a", out / "libeven_sdk.a"])


def android():
    folder = DIST / "android"
    native = build("even-sdk")
    ext = "dylib" if sys.platform == "darwin" else "so"
    # JVM unit tests must load this exact library even when a subsequent
    # build updates Cargo's shared release directory before it publishes.
    jvm = folder / "jvm"
    jvm.mkdir(parents=True)
    library = jvm / ("libeven_sdk." + ext)
    shutil.copy2(native / library.name, library)
    generate(library, "kotlin", folder / "kotlin")
    ndk = os.getenv("ANDROID_NDK_HOME") or Path(os.environ["ANDROID_HOME"]) / "ndk/29.0.14206865"
    tools = next((Path(ndk) / "toolchains/llvm/prebuilt").glob("*/bin"))
    for abi, (triple, prefix) in ABI.items():
        clang = str(tools / (prefix + "24-clang"))
        key = triple.replace("-", "_")
        env = {**os.environ, "CC_" + key: clang, "AR_" + key: str(tools / "llvm-ar"),
               "CARGO_TARGET_" + key.upper() + "_LINKER": clang}
        artifact = build("even-sdk", triple, env) / "libeven_sdk.so"
        dest = folder / "jniLibs" / abi
        dest.mkdir(parents=True, exist_ok=True)
        shutil.copy(artifact, dest)


def freeze_sources(destination):
    """Use the same locked source files for all mobile ABIs during an edit."""
    destination.mkdir()
    for name in ("Cargo.toml", "Cargo.lock", "rust-toolchain.toml"):
        shutil.copy2(ROOT / name, destination / name)
    for name in ("crates", ".cargo", "scenarios"):
        shutil.copytree(ROOT / name, destination / name,
                        ignore=shutil.ignore_patterns("target", ".DS_Store", "__pycache__"))
    digest = hashlib.sha256()
    def mobile_input(path):
        parts = path.relative_to(destination).parts
        if parts[0] == "scenarios":
            return False
        if parts[0] == "crates":
            return (parts[1] in ("even-sdk", "even-protocol", "even-lc3", "bindgen")
                    and parts[2] not in ("tests", "examples", "benches", "test-mapping.tsv")
                    and path.suffix != ".md")
        return True
    for file in sorted(x for x in destination.rglob("*") if x.is_file() and mobile_input(x)):
        digest.update(file.relative_to(destination).as_posix().encode() + b"\0")
        digest.update(hashlib.sha256(file.read_bytes()).digest())
    return digest.hexdigest()


def publish(staged, backup):
    """A failed compiler or ABI slice must leave existing consumers usable."""
    backup.mkdir()
    changes = []
    try:
        for index, (source, destination) in enumerate(staged):
            if not source.exists():
                raise FileNotFoundError(source)
            destination.parent.mkdir(parents=True, exist_ok=True)
            old = backup / str(index)
            if destination.exists():
                destination.rename(old)
            changes.append((source, destination, old))
            source.rename(destination)
    except BaseException:
        for source, destination, old in reversed(changes):
            if destination.exists():
                destination.rename(source)
            if old.exists():
                old.rename(destination)
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=["all", "mobile", "android", "apple", "host"], default="all", nargs="?")
    parser.add_argument("--debug", action="store_true")
    parser.add_argument("--check", action="store_true",
                        help="check host bindings against this checkout without building")
    args = parser.parse_args()
    profile = "debug" if args.debug else "release"
    if args.check:
        if args.platform != "host":
            parser.error("--check requires the host platform")
        try:
            binding_inputs.validate_host_receipt(TARGET / "binding-receipts/host.json",
                                                DIST / "host", APPLE,
                                                profile=profile, source_root=ROOT)
        except (OSError, ValueError) as error:
            rebuild = "python3 tools/bindings.py host" + (" --debug" if args.debug else "")
            sys.exit(f"{error}.\nRebuild with `{rebuild}`.")
        print(f"Host bindings match this checkout ({profile}).")
        sys.exit(0)
    os.environ["CARGO_TARGET_DIR"] = str(TARGET)
    os.environ.setdefault("IPHONEOS_DEPLOYMENT_TARGET", "16.0")
    os.environ.setdefault("MACOSX_DEPLOYMENT_TARGET", "13.0")
    TARGET.mkdir(exist_ok=True)
    destinations = DIST, APPLE
    with tempfile.TemporaryDirectory(dir=TARGET, prefix="binding-stage-") as tmp:
        stage = Path(tmp)
        DIST, APPLE = stage / "dist", stage / "Generated"
        build_host = args.platform in ("all", "host")
        if build_host:
            host_inputs = binding_inputs.host_inputs(ROOT)
        if args.platform != "host":
            fingerprint = freeze_sources(stage / "workspace")
            print("Frozen mobile input", fingerprint, flush=True)
        run("cargo", "build", "--locked", "-p", "even-bindgen")
        if build_host:
            # Host tools resolve Renode resources relative to their manifest.
            host()
        if args.platform != "host":
            BUILD_ROOT = stage / "workspace"
            for platform, build_platform in (("android", android), ("apple", ios)):
                if args.platform in ("all", "mobile", platform):
                    build_platform()
                    receipt = {"profile": profile, "sourceSha256": fingerprint}
                    (stage / f"{platform}.json").write_text(json.dumps(receipt, indent=2) + "\n")
        if build_host:
            receipt = binding_inputs.host_receipt(profile, host_inputs, DIST / "host", APPLE)
            try:
                binding_inputs.require_match("Host inputs", host_inputs,
                                             binding_inputs.host_inputs(ROOT))
            except (OSError, ValueError) as error:
                sys.exit(f"{error}.\nRerun the binding build with the updated inputs.")
            (stage / "host.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        output = [(src, dest / src.name) for folder, dest in zip((DIST, APPLE), destinations)
                  if folder.exists() for src in sorted(folder.iterdir())]
        output.extend((src, TARGET / "binding-receipts" / src.name) for src in stage.glob("*.json"))
        publish(output, stage / "previous")
