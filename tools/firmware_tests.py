"""Run every test that the ordinary suites skip because it needs firmware, Renode or a private host.

The run fails when a selected test fails, is skipped, or does not report a result.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import re
import selectors
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


PACKAGES = ["even-sdk", "even-protocol", "even-testing", "even-emulator-bridge", "even-emulator-core",
            "even-emulator-cli", "even-emulator-gpui", "even-lc3"]
# Tests this command cannot decide. Each one stays in the printed list with its reason.
EXTERNAL = {
    "benchmark_g2_cold_start_snapshot_recovery_and_parallel_sessions": "benchmark, not a check",
    "dual_advance_trace": "benchmark, not a check",
    "capture_left_mic_speech": "writes a capture for a developer",
    "regenerate_fixture_json": "writes fixtures for a developer",
}
FIRMWARE = {"g2": "g2/2.5.1.12/bundle.bin", "previous-g2": "g2/2.5.0.14/bundle.bin",
            "r1-init": "r1/2.5.1.0007/application.dat", "r1-application": "r1/2.5.1.0007/application.bin",
            "previous-r1": "r1/2.5.0.0005/application.bin"}
KOTLIN = "dev.h82.evenrealities"
APP_TESTS = [f"{KOTLIN}.example.{name}" for name in ("FirmwareRealSourceTest", "MountedGlassesSpeechTest", "MountedGlassesQuestionTest")]
DRIVER = f"{KOTLIN}.example.MountedDriverTest.runsUntilDone"

SWIFT_DRIVER = "MatrixDriverTests"
SWIFT_PACKAGES = ["apple", "apple/ExampleData", "apple/HostTesting", "apple/Tests/DocumentParityHost"]
# Each test in these classes starts its own Renode host, so each one gets its own process.
SWIFT_HOSTED = re.compile(r"^EvenRealitiesHostTestingTests\.|\.(BridgeTransportTests|LiveR1FirmwareUpdaterTests)/")
SWIFT_LONGEST = "testDedicatedG2InstallTracksClockAndWriteFailures"
SWIFT_APP = "EvenRealitiesExample"


def external_reason(name):
    return EXTERNAL.get(name.rsplit("::", 1)[-1])


def ignored_tests(listing):
    """Read the names from `--ignored --list`."""
    return [line.removesuffix(": test") for line in listing.splitlines() if line.endswith(": test")]


def executables(messages):
    """Read test programs and their package folder from Cargo's JSON messages."""
    found = []
    for line in messages.splitlines():
        message = json.loads(line) if line.startswith("{") else {}
        if message.get("reason") == "compiler-artifact" and message.get("executable") and message["profile"]["test"]:
            found.append((message["executable"], Path(message["manifest_path"]).parent))
    return found


def junit_cases(folder):
    """Return the outcome of each JUnit case."""
    outcomes = {}
    for path in Path(folder).glob("TEST-*.xml"):
        for case in ET.parse(path).getroot().iter("testcase"):
            state = next((s for s in ("failure", "error", "skipped") if case.find(s) is not None), "passed")
            outcomes[f"{case.get('classname')}.{case.get('name')}"] = state
    return outcomes


def merge_outcomes(results, more):
    """Add a later run. It settles a test that an earlier one skipped, but never hides a failure."""
    for name, state in more.items():
        if results.get(name, "skipped") == "skipped":
            results[name] = state
        elif state not in ("passed", "skipped"):
            results[name] = state


def rust_jobs(only, env):
    build = subprocess.run(
        ["cargo", "test", "--locked", "--release", "--no-run", "--message-format=json",
         *(flag for name in PACKAGES for flag in ("-p", name))],
        cwd=ROOT, env=env, stdout=subprocess.PIPE, text=True, check=True)
    jobs, external = [], []
    for program, folder in executables(build.stdout):
        listing = subprocess.run([program, "--ignored", "--list"], cwd=folder, env=env,
                                 stdout=subprocess.PIPE, text=True, check=True).stdout
        for name in ignored_tests(listing):
            label = f"{folder.name}/{re.sub(r'-[0-9a-f]+$', '', Path(program).name)}::{name}"
            if not only.search(label):
                continue
            reason = external_reason(name)
            external.append((label, reason)) if reason else jobs.append((label, program, folder, name))
    return jobs, external


def run_rust(job, env, logs, limit):
    label, program, folder, name = job
    began = time.monotonic()
    path = logs / (re.sub(r"\W+", "-", label) + ".log")
    with path.open("xb") as log:
        try:
            code = subprocess.run([program, "--ignored", "--exact", name, "--nocapture"], cwd=folder, env=env,
                                  stdout=log, stderr=subprocess.STDOUT, timeout=limit).returncode
        except subprocess.TimeoutExpired:
            code = "timeout"
    passed = code == 0 and "test result: ok. 1 passed" in path.read_text(errors="replace")
    print(f"{'passed' if passed else 'FAILED'} {label} ({time.monotonic() - began:.0f} s)", flush=True)
    return label, passed


def start_host(binary, log, *args):
    """Start a private Renode host and read its credentials from the pipe, never from a file."""
    child = subprocess.Popen([binary, *args], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log)
    with selectors.DefaultSelector() as selector:
        selector.register(child.stdout, selectors.EVENT_READ)
        if not selector.select(timeout=150):
            child.kill()
            raise TimeoutError("The firmware host did not start")
    return child, json.loads(child.stdout.readline())


def app_forks():
    """How many app tests may run beside the other lane. A firmware host keeps about five CPU threads busy."""
    free = os.cpu_count() - os.getloadavg()[0]
    return min(4, max(2, int(free // 5) - 1))


def run_gradle(args, env, log, results, saved):
    """Run Gradle and keep the JUnit files in `saved`, because the next run of a module replaces them."""
    began = time.time()
    subprocess.run(["./gradlew", *args], cwd=ROOT / "android", env=env, stdout=log, stderr=subprocess.STDOUT)
    saved.mkdir(mode=0o700)
    for path in results.glob("TEST-*.xml"):
        if path.stat().st_mtime >= began:
            shutil.copy2(path, saved)
    return junit_cases(saved)


def kotlin_stage(name, module, select, cache, env, logs, flags, build=None):
    """Run one Gradle test task. `build` is a folder for a second Gradle beside the first."""
    # The tests of the whole app suite each start a host of their own.
    shared_host = module != "app" or bool(select)
    results = (build / module if build else ROOT / f"android/{module}/build") / "test-results/testDebugUnitTest"
    if build:
        build.mkdir(parents=True, exist_ok=True)
        script = build / "separate.init.gradle"
        script.write_text(f"allprojects {{ layout.buildDirectory = new File('{build}', project.name) }}\n")
        flags = [*flags, "--init-script", str(script), "--project-cache-dir", str(build / "cache")]
    with (logs / f"kotlin-{name}.log").open("xb") as log, (logs / f"kotlin-{name}-host.log").open("xb") as host_log:
        child = None
        if shared_host:
            child, startup = start_host(ROOT / "target/debug/even-test-host", host_log, "--stop-with-stdin",
                                        "--evidence-file", logs / f"kotlin-{name}-events.json")
            env = {**env, "EVEN_TEST_PRIVATE_BRIDGE_URL": startup["url"],
                   "EVEN_TEST_PRIVATE_BRIDGE_TOKEN": startup["token"],
                   "EVEN_TEST_PRIVATE_CONTROL_URL": startup["controlUrl"],
                   "EVEN_TEST_PRIVATE_CONTROL_TOKEN": startup["controlToken"]}
            # A fixed connection locks the choice that the other app tests make.
            if select:
                env |= {"EVEN_EMULATOR_WS_URL": startup["url"].rstrip("/") + "/",
                        "EVEN_EMULATOR_TOKEN": startup["token"]}
        try:
            outcomes = run_gradle([f":{module}:testDebugUnitTest", "--rerun", *flags,
                                   *(a for test in select for a in ("--tests", test))],
                                  env, log, results, logs / f"kotlin-{name}-results")
        finally:
            if child:
                child.terminate()
                child.wait(timeout=60)
    outcomes = outcomes or {f":{module}": "no result"}
    return outcomes | {test: "no result" for test in select if not any(key.startswith(test) for key in outcomes)}


def run_kotlin(cache, env, logs, offline):
    """Run the whole SDK and app suites, the app tests that need a fixed connection, and the mounted driver."""
    flags = ["--offline"] if offline else []
    host_binary = ROOT / "target/debug/even-test-host"
    env = {**env, "EVEN_TEST_G2_BUNDLE": str(cache / FIRMWARE["g2"]),
           "EVEN_TEST_R1_INIT": str(cache / FIRMWARE["r1-init"]),
           "EVEN_TEST_R1_APPLICATION": str(cache / FIRMWARE["r1-application"]), "EVEN_TEST_REAL_FIRMWARE": "1",
           "EVEN_TEST_HOST": str(host_binary), "EVEN_FIRMWARE_CACHE": str(cache),
           "EVEN_TEST_FORKS": str(app_forks())}
    with (logs / "kotlin-host-build.log").open("xb") as log:
        subprocess.run(["cargo", "build", "--locked", "-p", "even-testing", "--bin", "even-test-host"],
                       cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)

    def stage(name, module, select=(), build=None):
        began = time.monotonic()
        outcomes = kotlin_stage(name, module, select, cache, env, logs, flags, build)
        print(f"Kotlin {name}: {time.monotonic() - began:.0f} s", flush=True)
        return outcomes

    def others():
        found = [stage("sdk", "sdk"), stage("fixed", "app", APP_TESTS)]
        with (logs / "kotlin-driver.log").open("xb") as log:
            driver = subprocess.run([sys.executable, ROOT / "tools/parity/mounted.py", "--output", logs / "mounted",
                                     "--host", host_binary, *flags], cwd=ROOT, env=env, stdout=log, stderr=log)
        return [*found, {DRIVER: "passed" if driver.returncode == 0 else "failure"}]

    # The app suite takes longer than everything else together, so it runs beside the rest.
    with ThreadPoolExecutor(1) as pool:
        app = pool.submit(stage, "app", "app", (), ROOT / "target/kotlin-app-tests")
        rest = others()
        stages = [app.result(), *rest]
    results = {}
    for outcomes in stages:
        merge_outcomes(results, outcomes)
    bad = [(name, state) for name, state in results.items() if state != "passed"]
    print(f"Kotlin: {len(results) - len(bad)} passed, {len(bad)} not passed", flush=True)
    for name, state in bad:
        print(f"{state} {name}", flush=True)
    return [(name, state == "passed") for name, state in results.items()]


def swift_outcomes(output):
    """Read the outcome of each XCTest case. A case that started and never finished did not pass."""
    outcomes = {}
    for case, name, state in re.findall(r"Test Case '-\[(\S+) (\w+)\]' (started|passed|failed|skipped)", output):
        outcomes[f"{case}/{name}"] = "did not finish" if state == "started" else state
    return outcomes


def swift_groups(names):
    """Split tests into processes that can run at the same time, with the longest one first."""
    groups = {}
    for name in names:
        groups.setdefault(name if SWIFT_HOSTED.search(name) else name.partition("/")[0], []).append(name)
    return sorted(groups.values(), key=lambda group: SWIFT_LONGEST not in group[0])


def swift_jobs(package, only, env, logs):
    """Build one Swift package's tests and list them."""
    command = ["xcrun", "swift"]
    where = ["--package-path", package]
    with (logs / f"swift-build-{Path(package).name}.log").open("xb") as log:
        subprocess.run([*command, "build", "--build-tests", *where], cwd=ROOT, env=env,
                       stdout=log, stderr=subprocess.STDOUT, check=True)

    def read(*args):
        return subprocess.run([*command, *args, *where], cwd=ROOT, env=env, stdout=subprocess.PIPE, text=True,
                              check=True).stdout

    bundles = list(Path(read("build", "--show-bin-path").strip()).glob("*.xctest"))
    if len(bundles) != 1:
        raise ValueError(f"{package}: expected one test bundle, found {len(bundles)}")
    names = [line for line in read("test", "list", "--skip-build").splitlines() if re.fullmatch(r"\S+/\w+", line)]
    if not names:
        raise ValueError(f"{package}: no tests listed")
    return [(bundles[0], group) for group in swift_groups(filter(only.search, names))]


def run_swift(job, env, logs, limit):
    bundle, names = job
    label = names[0] if SWIFT_HOSTED.search(names[0]) else names[0].partition("/")[0]
    began = time.monotonic()
    path = logs / (re.sub(r"\W+", "-", label) + ".log")
    with path.open("xb") as log:
        try:
            subprocess.run(["xcrun", "xctest", "-XCTest", ",".join(names), bundle], cwd=ROOT, env=env,
                           stdout=log, stderr=subprocess.STDOUT, timeout=limit)
        except subprocess.TimeoutExpired:
            pass
    outcomes = swift_outcomes(path.read_text(errors="replace"))
    results = [(name, outcomes.get(name, "no result")) for name in names]
    for name, state in results:
        if state != "passed":
            print(f"{state} {name}", flush=True)
    passed = sum(state == "passed" for _, state in results)
    print(f"{passed}/{len(names)} passed {label} ({time.monotonic() - began:.0f} s)", flush=True)
    return [(name, state == "passed") for name, state in results]


def swift_app_command(action, udid, device_set, startup=None, extra=()):
    """The scheme passes the private addresses to the app's tests."""
    values = {"CODE_SIGN_IDENTITY": "-"}
    if startup:
        values |= {"EVEN_UI_BRIDGE_URL": startup["url"], "EVEN_UI_BRIDGE_TOKEN": startup["token"],
                   "EVEN_TEST_CONTROL_URL": startup["controlUrl"], "EVEN_TEST_CONTROL_TOKEN": startup["controlToken"]}
    return ["xcodebuild", action, "-project", "apple/Example/EvenRealitiesExample.xcodeproj", "-scheme", SWIFT_APP,
            "-destination", f"platform=iOS Simulator,id={udid}",
            *([f"-DVTSimulatorSetLocation={device_set}"] if device_set else []),
            "-derivedDataPath", "target/swift-app-tests", *extra, *(f"{key}={value}" for key, value in values.items())]


def swift_app_parts(example):
    """Split the app's tests into runs with a host each. Each voice test needs firmware that nobody has spoken to."""
    voice, screens = f"{SWIFT_APP}Tests/EvenAiVoiceTests", f"{SWIFT_APP}UITests"
    spoken = re.findall(r"func (test\w+)\(", (example / f"{voice}.swift").read_text())
    classes = sorted(name for path in (example / screens).glob("*.swift")
                     for name in re.findall(r"^final class (\w+): \w*TestCase\b", path.read_text(), re.M))
    return ([("unit", [f"-only-testing:{SWIFT_APP}Tests", "-skip-testing:" + voice])]
            + [(name, [f"-only-testing:{screens}/{name}"]) for name in classes if name != SWIFT_DRIVER]
            + [(name, [f"-only-testing:{voice}/{name}"]) for name in spoken])


def run_swift_app(options, cache, env):
    """Run the app's unit and UI tests on one simulator."""
    parts = swift_app_parts(ROOT / "apple/Example")
    with (options.logs / "swift-app-build.log").open("xb") as log:
        subprocess.run(swift_app_command("build-for-testing", options.udid, options.simulator_set), cwd=ROOT, env=env,
                       stdout=log, stderr=subprocess.STDOUT, check=True)
    results = []
    for part, select in parts:
        path = options.logs / f"swift-app-{part}.log"
        with path.open("xb") as log, (options.logs / f"swift-app-{part}-host.log").open("xb") as host_log:
            child, startup = start_host(env["EVEN_TEST_HOST"], host_log)
            command = swift_app_command("test-without-building", options.udid, options.simulator_set, startup,
                                        [*select, "-resultBundlePath", str(options.logs / f"app-{part}.xcresult")])
            try:
                # xcodebuild hands TEST_RUNNER_ variables to the test process without the prefix.
                code = subprocess.run(command, cwd=ROOT, env={**env, "TEST_RUNNER_EVEN_FIRMWARE_CACHE": str(cache)},
                                      stdout=log, stderr=subprocess.STDOUT, timeout=options.timeout).returncode
            except subprocess.TimeoutExpired:
                code = "timeout"
            finally:
                child.terminate()
                child.wait(timeout=60)
        found = list(swift_outcomes(path.read_text(errors="replace")).items()) or [(f"{SWIFT_APP} {part}", "no result")]
        if code != 0:
            found.append((f"{SWIFT_APP} {part} xcodebuild", f"exit {code}"))
        for name, state in found:
            if state != "passed":
                print(f"{state} {name}", flush=True)
        print(f"{sum(state == 'passed' for _, state in found)}/{len(found)} passed {SWIFT_APP} {part}", flush=True)
        results += found
    return [(name, state == "passed") for name, state in results]


def run_swift_suite(options, cache, env):
    """Run every Swift test with its firmware, so that none has a reason to skip."""
    host = options.host or ROOT / "target/debug/even-test-host"
    env = {**env, "EVEN_TEST_HOST": str(host.resolve()), "EVEN_G2_INSTALL_TEST": "1", "EVEN_R1_FIRMWARE_TEST": "1",
           "EVEN_TEST_R1_INIT": str(cache / FIRMWARE["r1-init"]),
           "EVEN_TEST_R1_APPLICATION": str(cache / FIRMWARE["r1-application"])}
    if not options.host:
        with (options.logs / "swift-host-build.log").open("xb") as log:
            subprocess.run(["cargo", "build", "--locked", "-p", "even-testing", "--bin", "even-test-host"],
                           cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
    with ThreadPoolExecutor(options.jobs) as pool:
        app = None
        if options.only.search(SWIFT_APP):
            app = pool.submit(run_swift_app, options, cache, env)
        with ThreadPoolExecutor(2) as builds:
            jobs = [job for found in builds.map(
                lambda package: swift_jobs(package, options.only, env, options.logs), SWIFT_PACKAGES) for job in found]
        results = [result for found in pool.map(
            lambda job: run_swift(job, env, options.logs, options.timeout), jobs) for result in found]
        return results + (app.result() if app else [])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=os.environ.get(
        "EVEN_FIRMWARE_CACHE", Path.home() / ".cache/odd-realities/firmware"))
    parser.add_argument("--logs", type=Path, required=True, help="new private directory for logs")
    parser.add_argument("--suite", choices=["rust", "kotlin", "swift", "all"], default="all")
    parser.add_argument("--only", type=re.compile, default=re.compile(""),
                        help="regular expression for Rust and Swift tests")
    parser.add_argument("--jobs", type=int, default=4, help="Renode tests that run at the same time")
    parser.add_argument("--timeout", type=int, default=5400, help="seconds for one Rust or Swift process")
    parser.add_argument("--offline", action="store_true", help="use Gradle offline")
    parser.add_argument("--udid", help="booted iPhone simulator for the Swift app's tests")
    parser.add_argument("--simulator-set", default=os.environ.get("SIMLOCK_IOS_DEVICE_SET"),
                        help="folder of the simulator set that has --udid, when it is not the default set")
    parser.add_argument("--host", type=Path, help="firmware host for the Swift suite instead of building one, "
                        "for example tools/remote-test-host; the HostTesting package still runs Renode here")
    options = parser.parse_args()
    if options.suite == "swift" and (sys.platform != "darwin" or not options.udid):
        parser.error("--suite swift needs macOS and --udid")
    cache = options.cache.resolve()
    missing = [path for path in FIRMWARE.values() if not (cache / path).is_file()]
    if missing:
        parser.error(f"missing in the firmware cache: {', '.join(missing)}")
    options.logs.mkdir(parents=True, mode=0o700)
    env = {k: v for k, v in os.environ.items() if not k.startswith(("EVEN_TEST_", "EVEN_EMULATOR_"))}
    env |= {"EVEN_FIRMWARE_CACHE": str(cache), "EVEN_REQUIRE_RENODE": "1"}
    results, external = [], []
    if options.suite in ("rust", "all"):
        jobs, external = rust_jobs(options.only, env)
        rust_env = {**env, "EVEN_G2_CAPTURE_INSTALL": "1", "EVEN_TEST_G2_TARGET": "2.5.1.12"}
        with ThreadPoolExecutor(options.jobs) as pool:
            results += pool.map(lambda job: run_rust(job, rust_env, options.logs, options.timeout), jobs)
    if options.suite in ("kotlin", "all"):
        results += run_kotlin(cache, env, options.logs, options.offline)
    if options.suite == "swift" or (options.suite == "all" and sys.platform == "darwin" and options.udid):
        results += run_swift_suite(options, cache, env)
        external.append((SWIFT_DRIVER, "tools/parity/live.py --udid runs the app through it"))
    elif options.suite == "all":
        external.append(("the Swift suite", "needs macOS and --udid"))
    failed = [name for name, passed in results if not passed]
    for name, reason in external:
        print(f"not run {name}: {reason}")
    print(f"{len(results) - len(failed)} passed, {len(failed)} failed, {len(external)} not run")
    return 1 if failed or not results else 0


if __name__ == "__main__":
    sys.exit(main())
