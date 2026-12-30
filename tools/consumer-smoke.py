#!/usr/bin/env python3
"""Check a staged native distribution without firmware or a mobile device."""
import argparse
import mmap
import os
from pathlib import Path
import plistlib
import shutil
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
BOARD = ROOT / "assets/renode/r1/r1_nrf52840.repl"
GROUP = Path("maven/dev/h82/evenrealities")
HOST_ARTIFACT = "evenrealitieshosttesting"
MANIFEST = """// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "ConsumerSmoke",
    platforms: [.macOS(.v13)],
    dependencies: [.package(path: "../apple"), .package(path: "../apple/HostTesting")],
    targets: [.executableTarget(name: "ConsumerSmoke", dependencies: [
        .product(name: "EvenRealities", package: "apple"),
        .product(name: "EvenRealitiesHostTesting", package: "HostTesting"),
    ])]
)
"""


def check_packaged_board(packages, version):
    board = BOARD.read_bytes()
    framework = packages / "apple/Generated/EvenTestingFFI.xcframework"
    with (framework / "Info.plist").open("rb") as stream:
        libraries = plistlib.load(stream)["AvailableLibraries"]
    if not libraries:
        raise ValueError("the host testing XCFramework has no slices")
    for library in libraries:
        binary = framework / library["LibraryIdentifier"] / library["LibraryPath"]
        with binary.open("rb") as stream, mmap.mmap(stream.fileno(), 0, access=mmap.ACCESS_READ) as archive:
            if archive.find(board) < 0:
                raise ValueError(f"{binary} lacks the repository's R1 board definition")

    jar = packages / GROUP / HOST_ARTIFACT / version / f"{HOST_ARTIFACT}-{version}.jar"
    with zipfile.ZipFile(jar) as archive:
        for architecture in ("darwin-aarch64", "darwin-x86-64"):
            member = f"{architecture}/libeven_testing.dylib"
            if board not in archive.read(member):
                raise ValueError(f"{jar.name} member {member} lacks the repository's R1 board definition")


def check_swift_consumer(packages, temporary, firmware):
    staged = packages / "apple"
    if (staged / "HostTesting/Generated").resolve() != (staged / "Generated").resolve():
        raise ValueError("HostTesting/Generated must resolve to apple/Generated in the distribution")
    ignore = shutil.ignore_patterns(".build", ".swiftpm")
    shutil.copytree(staged, temporary / "apple", symlinks=True, ignore=ignore)
    consumer = temporary / "ConsumerSmoke"
    source = consumer / "Sources/ConsumerSmoke"
    source.mkdir(parents=True)
    (consumer / "Package.swift").write_text(MANIFEST)
    shutil.copyfile(ROOT / "tools/consumer-smoke.swift", source / "main.swift")
    for folder in ("firmware", "home", "tmp"):
        (temporary / folder).mkdir()
    env = {
        "PATH": "/usr/bin:/bin:/usr/sbin:/sbin",
        "HOME": str(temporary / "home"),
        "TMPDIR": str(temporary / "tmp"),
        "LANG": "en_US.UTF-8",
    }
    if developer_dir := os.environ.get("DEVELOPER_DIR"):
        env["DEVELOPER_DIR"] = developer_dir
    subprocess.run(
        ["xcrun", "swift", "run", "--package-path", consumer, "--jobs", "2",
         "ConsumerSmoke", temporary / "firmware", *firmware],
        cwd=temporary, env=env, check=True,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--packages", type=Path, required=True, help="staged distribution directory")
    parser.add_argument("--version", default="0.2.0", help="Maven artifact version")
    parser.add_argument("--r1-app", type=Path, help="R1 application.bin for live firmware smoke")
    parser.add_argument("--r1-dat", type=Path, help="matching R1 application.dat")
    parser.add_argument("--renode", type=Path, help="Renode executable for live firmware smoke")
    args = parser.parse_args()
    firmware = [path.resolve() for path in (args.r1_app, args.r1_dat, args.renode) if path]
    if firmware and len(firmware) != 3:
        parser.error("pass --r1-app, --r1-dat and --renode together")
    for path in firmware:
        if not path.is_file() or not os.access(path, os.R_OK):
            parser.error(f"cannot read {path}")
    if firmware and not os.access(firmware[-1], os.X_OK):
        parser.error(f"Renode is not executable ({firmware[-1]})")
    packages = args.packages.resolve()
    try:
        check_packaged_board(packages, args.version)
        print("Staged Swift and JVM host artifacts contain the R1 board definition.", flush=True)
        with tempfile.TemporaryDirectory(prefix="even-consumer-smoke-") as directory:
            check_swift_consumer(packages, Path(directory), firmware)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Consumer smoke failed. {error}\n")


if __name__ == "__main__":
    main()
