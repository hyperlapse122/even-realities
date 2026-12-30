#!/usr/bin/env python3
"""Collect, inspect and install locally built SDK packages without Cargo or a checkout."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import plistlib
import shutil
import subprocess
import tempfile
import zipfile
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "target/dist/packages"
MAVEN = ROOT / "android/sdk/build/repo/dev/h82/evenrealities"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}


def require(condition, explanation):
    if not condition:
        raise ValueError(explanation)


def mobile_receipt(folder):
    records = []
    for platform in ("android", "apple"):
        filename = folder / f"{platform}.json"
        require(filename.is_file(), f"missing {platform} build receipt, run tools/bindings.py mobile")
        record = json.loads(filename.read_text())
        require(record.get("profile") == "release", f"{platform} is not a release build")
        digest = record.get("sourceSha256", "")
        require(isinstance(digest, str) and len(digest) == 64
                and all(c in "0123456789abcdef" for c in digest), f"invalid {platform} source digest")
        records.append(record)
    require(records[0]["sourceSha256"] == records[1]["sourceSha256"],
            "Android and Apple were built from different SDK sources, run tools/bindings.py mobile")
    return records[0]


def verify_maven_inputs(folder, version):
    # Gradle may strip symbols. Compare executable code, independent of its symbol table.
    inputs = ROOT / "target/dist/android"
    binding = "dev/h82/evenrealities/bindings/even_sdk.kt"
    with zipfile.ZipFile(folder / f"evenrealities-{version}-sources.jar") as sources:
        require(sources.read(binding) == (inputs / "kotlin" / binding).read_bytes(),
                "Maven contains stale Kotlin bindings, rerun :sdk:publish")
    ndk = os.getenv("ANDROID_NDK_HOME") or Path(os.environ["ANDROID_HOME"]) / "ndk/29.0.14206865"
    objcopy = next((Path(ndk) / "toolchains/llvm/prebuilt").glob("*/bin/llvm-objcopy"))
    with zipfile.ZipFile(folder / f"evenrealities-{version}.aar") as archive, \
            tempfile.TemporaryDirectory() as tmp:
        temp = Path(tmp)

        def code(binary):
            section = temp / "code"
            section.unlink(missing_ok=True)
            subprocess.run([objcopy, "--dump-section", f".text={section}", binary,
                            temp / "copy.so"], check=True)
            result = section.read_bytes()
            require(result, f"empty machine code in {binary}")
            return result

        for abi in sorted(ABIS):
            binary = temp / "packaged.so"
            binary.write_bytes(archive.read(f"jni/{abi}/libeven_sdk.so"))
            require(code(binary) == code(inputs / "jniLibs" / abi / "libeven_sdk.so"),
                    f"stale Maven native code for {abi}, rerun :sdk:publish")


def verify_host_inputs(folder, version, receipt):
    base = f"evenrealitieshosttesting-{version}"
    artifacts = receipt["artifacts"]
    with zipfile.ZipFile(folder / f"{base}.jar") as jar:
        for arch in ("darwin-aarch64", "darwin-x86-64"):
            native = jar.read(f"{arch}/libeven_testing.dylib")
            require(hashlib.sha256(native).hexdigest() == artifacts["host/libeven_testing.dylib"],
                    f"stale host native library for {arch}, rerun :host-testing:publish")
    with zipfile.ZipFile(folder / f"{base}-sources.jar") as sources:
        for path, digest in artifacts.items():
            if path.startswith("host/kotlin/"):
                source = sources.read(path.removeprefix("host/kotlin/"))
                require(hashlib.sha256(source).hexdigest() == digest,
                        f"stale host binding {path}, rerun :host-testing:publish")


def inspect_archive(path):
    with zipfile.ZipFile(path) as archive:
        entries = set(archive.namelist())
        require(archive.testzip() is None, f"corrupt archive {path.name}")
        for name in entries:
            require(not name.startswith("/") and ".." not in Path(name).parts, name)
            require(not name.endswith((".bin", ".dat", ".apk", ".ipa", ".env", ".xapk")), name)
        if path.suffix == ".aar":
            native = {n for n in entries if n.endswith(".so")}
            expected = set() if "testing-" in path.name else {f"jni/{a}/libeven_sdk.so" for a in ABIS}
            require(native == expected, f"{path.name}: native library mismatch {native}")
            require("classes.jar" in entries and "AndroidManifest.xml" in entries, "invalid AAR")
            for entry in native:
                require(archive.read(entry)[:4] == b"\x7fELF", f"missing ELF signature: {entry}")
        else:
            for arch in ("darwin-aarch64", "darwin-x86-64"):
                require(f"{arch}/libeven_testing.dylib" in entries, f"missing {arch} fixture")
    return path.stat().st_size


def inspect_framework(framework, host):
    manifest = plistlib.loads((framework / "Info.plist").read_bytes())
    found = {}
    for lib in manifest["AvailableLibraries"]:
        variant = (lib["SupportedPlatform"], lib.get("SupportedPlatformVariant"))
        folder = framework / lib["LibraryIdentifier"]
        binary = folder / lib["LibraryPath"]
        includes = folder / lib["HeadersPath"]
        module = includes / framework.stem
        require(binary.is_file() and (module / "module.modulemap").is_file()
                and (module / (framework.stem + ".h")).is_file()
                and not (includes / "module.modulemap").exists(),
                f"incomplete or colliding module headers in {folder}")
        archs = set(subprocess.check_output(["xcrun", "lipo", "-archs", binary], text=True).split())
        require(archs == set(lib["SupportedArchitectures"]), f"invalid slice {binary}")
        found[variant] = archs
    if host:
        require(found == {("macos", None): {"x86_64", "arm64"}}, f"invalid host slices {found}")
    else:
        require(found.get(("ios", None)) == {"arm64"}, "missing iOS device slice")
        require(found.get(("ios", "simulator")) == {"arm64", "x86_64"}, "missing iOS simulator slice")


def stage(output, version):
    if __package__:
        from . import binding_inputs
    else:
        import binding_inputs
    host = binding_inputs.validate_host_receipt(
        ROOT / "target/binding-receipts/host.json", ROOT / "target/dist/host",
        ROOT / "apple/Generated", profile="release", source_root=ROOT)
    verify_host_inputs(MAVEN / "evenrealitieshosttesting" / version, version, host)
    receipt = mobile_receipt(ROOT / "target/binding-receipts")
    verify_maven_inputs(MAVEN / "evenrealities" / version, version)
    output.mkdir(parents=True, exist_ok=True)
    (output / "mobile-build.json").write_text(json.dumps(receipt, indent=2) + "\n")
    (output / "host-build.json").write_text(json.dumps(host, indent=2) + "\n")
    for name in ("evenrealities", "evenrealitiestesting", "evenrealitieshosttesting"):
        ext = "jar" if name.endswith("hosttesting") else "aar"
        folder = MAVEN / name / version
        archive = folder / f"{name}-{version}.{ext}"
        require(archive.with_suffix(".pom").is_file(), f"missing metadata for {name}")
        pom = ElementTree.parse(archive.with_suffix(".pom")).getroot()
        identity = tuple(pom.findtext("{*}" + field) for field in ("groupId", "artifactId", "version"))
        require(identity == ("dev.h82.evenrealities", name, version), f"invalid Maven coordinates {identity}")
        print(name, inspect_archive(archive), "bytes", flush=True)
        shutil.copytree(folder, output / "maven/dev/h82/evenrealities" / name / version)
    apple = output / "apple"
    for sub in ("", "HostTesting"):
        source = ROOT / "apple" / sub
        dest = apple / sub
        for tree in ("Sources", "Tests"):
            shutil.copytree(source / tree, dest / tree)
        shutil.copyfile(source / "Package.swift", dest / "Package.swift")
    for name in ("EvenRealitiesCore", "EvenTesting"):
        for suffix in ("", "FFI.xcframework"):
            folder = ROOT / "apple/Generated" / (name + suffix)
            if suffix:
                inspect_framework(folder, name == "EvenTesting")
            shutil.copytree(folder, apple / "Generated" / folder.name)
    (apple / "HostTesting/Generated").symlink_to("../Generated", target_is_directory=True)
    for name in ("LICENSE", "LICENSE-DOCS", "NOTICE", "THIRD_PARTY_NOTICES.md"):
        shutil.copyfile(ROOT / name, output / name)
    for notice in ("crates/even-lc3/NOTICE.md", "docs/emulator/NOTICE.md",
                   "knowledge/docs/analysis/provenance.md"):
        (output / notice).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / notice, output / notice)
    for folder in ("assets/renode/licenses", "crates/even-emulator-core/fonts"):
        shutil.copytree(ROOT / folder, output / folder, ignore=shutil.ignore_patterns("*.gz"))
    files = {str(p.relative_to(output)): hashlib.sha256(p.read_bytes()).hexdigest()
             for p in sorted(output.rglob("*")) if p.is_file()}
    (output / "sha256.json").write_text(json.dumps(files, indent=2) + "\n")


def verify(output, version):
    with tempfile.TemporaryDirectory(prefix="even-consumers-") as folder:
        tmp = Path(folder)
        shutil.copytree(output / "apple", tmp / "apple", symlinks=True)
        ignore = shutil.ignore_patterns("build", ".build", ".gradle", ".swiftpm", ".kotlin", "local.properties")
        shutil.copytree(ROOT / "apple/Consumer", tmp / "Consumer", ignore=ignore)
        package = tmp / "Consumer/Package.swift"
        package.write_text(package.read_text().replace('.package(path: "..")', '.package(path: "../apple")'))
        env = {key: value for key, value in os.environ.items() if not key.startswith(("CARGO_", "RUST"))}
        renode = env.get("EVEN_RENODE") or env.get("RENODE") or shutil.which("renode")
        if renode:
            env["EVEN_RENODE"] = str(Path(renode).absolute())
        paths = ["/usr/bin", "/bin", "/usr/sbin", "/sbin"]
        if env.get("JAVA_HOME"):
            paths.insert(0, str(Path(env["JAVA_HOME"]) / "bin"))
        env["PATH"] = os.pathsep.join(paths)
        for tool in ("rustc", "cargo", "even-bindgen", "uniffi-bindgen", "node", "bun", "expo"):
            require(not shutil.which(tool, path=env["PATH"]), f"unexpected consumer tool {tool}")
        print("Standalone consumers have no Rust, Node.js, Expo or binding tools on PATH.", flush=True)
        subprocess.run(["xcrun", "swift", "run", "--package-path", tmp / "Consumer"], env=env, check=True)
        subprocess.run(["xcrun", "swift", "test", "--package-path", tmp / "apple/HostTesting"], env=env, check=True)
        for project, tasks in [("consumer", ["assembleDebug", "assembleDebugAndroidTest"]), ("host-consumer", ["test"])]:
            shutil.copytree(ROOT / "android" / project, tmp / "gradle" / project, ignore=ignore)
            subprocess.run([ROOT / "android/gradlew", "--no-daemon", "-p", tmp / "gradle" / project, *tasks,
                            f"-PevenRepository={output / 'maven'}", f"-PevenVersion={version}"],
                           cwd=tmp, env=env, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--version", default="0.2.0")
    args = parser.parse_args()
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT.parent) as tmp:
        staged = Path(tmp) / "packages"
        stage(staged, args.version)
        if args.verify:
            verify(staged, args.version)
        if OUT.exists():
            shutil.rmtree(OUT)
        shutil.move(staged, OUT)
    print(f"Staged {OUT}")
