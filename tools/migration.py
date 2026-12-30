#!/usr/bin/env python3
"""Check provenance and native route inventories independently of runtime coverage."""
from collections import Counter
from pathlib import Path
import argparse
import csv
import hashlib
import json
import re
import subprocess
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[1]
DOC = ROOT / "docs/migration"
PARITY = DOC / "parity"
SOURCE = "15e8ddfdfd4d1980e1d8b70ac7f482dd0fd9afce"


def rows(path):
    with path.open(encoding="utf-8", newline="") as file:
        return list(csv.DictReader(file, delimiter="\t"))


def check(value, reason):
    if not value:
        raise ValueError(reason)


def blob(data):
    return hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()


def update_test_coverage(cases, write):
    """Only an explicit declaration-level record marks a case as ported."""
    index = {(r["source"], int(r["line"])): r for r in cases}
    fingerprint = "".join(f'{r["source"]}\t{r["line"]}\t{r["specification"]}\n' for r in cases)
    check(hashlib.sha256(fingerprint.encode()).hexdigest() ==
          (DOC / "test-declarations.sha256").read_text().strip(),
          "test declarations differ from the pinned inventory")
    declared = {}
    for record in rows(ROOT / "crates/even-sdk/test-mapping.tsv"):
        key = record["source"], int(record["line"])
        check(key in index and key not in declared, f"unknown or duplicate test mapping {key}")
        declared[key] = record["target"].split(";")
        for path in declared[key]:
            check((ROOT / path).resolve().is_relative_to(ROOT) and (ROOT / path).is_file(),
                  f"missing test file {path}")
    links = {}
    lines = {}
    for path, number in index:
        lines.setdefault(path, []).append(number)

    def trace(source, line, target):
        # Some entries point at production helper functions or a top-level describe().
        # Keep those in the platform's own table. They cannot complete a declaration.
        check((ROOT / target).resolve().is_relative_to(ROOT) and (ROOT / target).is_file(),
              f"missing native evidence {target}")
        start = max((n for n in lines.get(source, []) if n <= int(line)), default=None)
        if start is not None:
            links.setdefault((source, start), []).append(target)

    for r in rows(ROOT / "android/parity/test-mapping.tsv"):
        trace(r["source_path"], r["source_line"], "android/" + r["android_test"].split("#")[0])
    for r in rows(ROOT / "apple/test-mapping.tsv"):
        path, number = r["source assertion at pinned commit"].rsplit(":", 1)
        trace(path, number, r["Swift assertion"].split(":")[0])
    # Platform policy tests often cover only one part of the source assertion.
    # Link evidence to exact declarations without upgrading those to ported.
    for r in rows(ROOT / "android/parity/ble-source.tsv"):
        if r["test_methods"]:
            trace(r["source_path"], r["line"], r["android_test_path"])
    for r in rows(ROOT / "apple/ble-source.tsv"):
        if r["status"] == "host-policy":
            trace("apps/example-react-native/tests/transport/" + r["source_file"],
                  r["line"], "apple/Tests/EvenRealitiesTests/BleNativeTransportTests.swift")
    for r in rows(DOC / "evidence/r1-updater.tsv"):
        for path in ("apple/Tests/EvenRealitiesTests/R1FirmwareUpdaterTests.swift",
                     "android/sdk/src/test/kotlin/dev/h82/evenrealities/R1FirmwareUpdaterTest.kt"):
            trace(r["source_path"], r["source_line"], path)
    for r in rows(DOC / "evidence/bonding.tsv"):
        path = ("apple/Tests/EvenRealitiesTests/AppleBondTests.swift" if r["target"] == "Swift macOS"
                else "android/sdk/src/test/kotlin/dev/h82/evenrealities/AndroidBondAddressTest.kt")
        trace(r["source_path"], r["source_line"], path)
    for r in rows(DOC / "evidence/apple-providers.tsv"):
        trace(r["source_path"], r["source_line"],
              "apple/ExampleData/Tests/EvenExampleDataTests/AppleProviderTests.swift")
    for r in rows(DOC / "evidence/android-local-bridge.tsv"):
        if r["status"] != "retired":
            for path in r["target_files"].split(";"):
                if "/test/" in path or "/tests/" in path:
                    trace(r["source_path"], r["source_line"], path)
    for r in rows(DOC / "evidence/ble-both.tsv"):
        if r["target"] and r["status"] != "retired-only":
            for path in r["target"].split(";"):
                trace(r["source"], r["line"], path)
    for r in rows(DOC / "evidence/firmware-owners-parity.tsv"):
        if r["public_rust_test"]:
            for test in r["public_rust_test"].split(","):
                trace(r["source"], r["line"], test.split("::", 1)[0])
    for r in rows(DOC / "evidence/switch-parity.tsv"):
        for path in r["target_files"].split(";"):
            if "/test/" in path or path.endswith("Tests.swift"):
                trace(r["source_path"], r["source_line"], path)
    for r in rows(DOC / "evidence/session-vertical.tsv"):
        if r["target"] and r["status"] != "retired-only":
            for path in r["target"].split(";"):
                trace(r["source"], r["line"], path)
    for r in rows(DOC / "evidence/android-phone-mic.tsv"):
        if r["target JVM test"]:
            trace(r["source"], r["line"],
                  "android/app/src/test/kotlin/dev/h82/evenrealities/example/PhoneMicrophoneTest.kt")
    for key, case in index.items():
        state = case["coverage"]
        check(state in ("open", "partial", "ported"), case)
        check(state != "ported" or key in declared, f"missing declaration-level evidence {key}")
        if key in declared:
            state = "ported"
            targets = declared[key]
        elif key in links and state == "open":
            state = "partial"
            targets = []
        else:
            targets = case["target"].split(";")
        target = ";".join(dict.fromkeys(targets + links.get(key, [])))
        if write:
            case.update(coverage=state, target=target)
        else:
            check(case["coverage"] == state and case["target"] == target,
                  f"{key} changed, run python3 tools/migration.py --write-tests")
    if write:
        with (DOC / "tests.tsv").open("w", newline="", encoding="utf-8") as out:
            writer = csv.DictWriter(out, fieldnames=list(cases[0]), delimiter="\t", lineterminator="\n")
            writer.writeheader()
            writer.writerows(cases)


def verify_files(write_tests=False):
    check(not (ROOT / "apps" / "emulator").exists(), "retired emulator package directory")
    manifest = json.loads(subprocess.check_output(
        ["cargo", "metadata", "--locked", "--no-deps", "--format-version", "1"], cwd=ROOT))
    members = {p["name"] for p in manifest["packages"]}
    check({"even-emulator-" + n for n in ("core", "cli", "bridge", "gpui")} <= members,
          "missing emulator crate")
    for package in manifest["packages"]:
        check(Path(package["manifest_path"]).resolve().parent.parent == ROOT / "crates",
              f"{package['name']} is outside the root crates directory")
    records = rows(DOC / "files.tsv")
    by_name = {r["source"]: r for r in records}
    check(len(by_name) == len(records) == 938, "incorrect source file count")
    keys = "".join(f'{r["mode"]} {r["git_blob"]} {r["source"]}\n' for r in records)
    check(hashlib.sha256(keys.encode()).hexdigest() == (DOC / "tree.sha256").read_text().strip(),
          "source object IDs or modes differ from the pinned inventory")
    for r in records:
        state = r["disposition"]
        check(state in {"moved", "rewritten", "excluded", "merged", "partial"}, r)
        check(r["reason"], r)
        for name in r["destination"].split(";"):
            if state == "excluded":
                check(name == "-", r)
                continue
            path = ROOT / name
            check(path.resolve().is_relative_to(ROOT) and path.exists(), f"missing {name}")
            if state == "moved":
                check(blob(path.read_bytes()) == r["git_blob"], f"changed since import: {name}")
    cases = rows(DOC / "tests.tsv")
    check(len(cases) == len({(r["source"], r["line"]) for r in cases}) == 1039,
          "missing or repeated test declaration")
    check(sum(r["source"].startswith("apps/emulator/tests/") for r in cases) == 80,
          "missing emulator declaration")
    update_test_coverage(cases, write_tests)
    for case in cases:
        check(case["source"] in by_name and case["specification"], case)
        for target in case["target"].split(";"):
            check(target and (ROOT / target).resolve().is_relative_to(ROOT) and (ROOT / target).exists(), case)
    print("Source files", dict(Counter(r["disposition"] for r in records)))
    print("Test declarations (inventory only)", dict(Counter(c["coverage"] for c in cases)))
    return sum(r["disposition"] == "partial" for r in records) + sum(
        c["coverage"] != "ported" for c in cases)


def verify_actions():
    actions = json.loads((PARITY / "actions.json").read_text())["actions"]
    ids = {a["testID"]: a["id"] for a in actions}
    matrix = json.loads((PARITY / "expectations.json").read_text())["entries"]
    check(len(actions) == len(ids) == len(set(ids.values())) == 154, "action count")
    check(Counter(a["action"] for a in matrix) == Counter(ids.keys()), "expectation mismatch")
    expected = {}
    for path, cells in re.findall(r'^\| `(/[^\` ]*)` \| (.*?) \|', (PARITY / "navigation.md").read_text(), re.M):
        expected[path] = sorted(ids[k] for k in re.findall(r'`(action-[\w-]+)`', cells))
    expected.setdefault("/more/diagnostics", [])
    check(len(expected) == 43, f"found {len(expected)} navigation paths")
    check(set(sum(expected.values(), [])) == set(ids.values()), "navigation omissions")
    swift = json.loads((ROOT / "apple/Example/EvenRealitiesExample/routes.json").read_text())
    kotlin = next((ROOT / "android/app/src/main/kotlin").rglob("ActionCatalog.kt")).read_text()
    kotlin_routes = re.findall(r'Destination\("([^"]+)", listOf\(([^)]*)\)\)', kotlin)
    check(len(swift) == len(kotlin_routes) == len(expected), "unexpected route count")
    for name, routes in [
        ("iOS", {r["path"]: sorted(a["id"] for a in r["actions"]) for r in swift}),
        ("Android", {key: sorted(re.findall(r'"(action\.[^"]+)"', content)) for key, content in kotlin_routes}),
    ]:
        mismatch = [key for key, value in expected.items() if routes.get(key) != value]
        check(not mismatch, f"{name} mismatched catalog entries: {mismatch}")
    print("Both native catalogs match all 43 paths and 154 action IDs. This does not test handlers.")


def verify_ios_evidence(action, filename):
    check(filename.is_file(), f"missing iOS evidence for {action}")
    evidence = json.loads(filename.read_text())
    check(isinstance(evidence, dict) and evidence, f"empty iOS evidence for {action}")
    if action == "action.devices.start-offline-pairing":
        # A retry can restore all three GATT links without completing the binding.
        ui = evidence.get("ui")
        if ui is not None:
            check(isinstance(ui, dict) and all(ui.get(k) is True for k in
                  ("g2Ready", "r1Ready", "linked", "pairingComplete"))
                  and evidence.get("firmwareSnapshot", {}).get("g2Authenticated") is True,
                  f"iOS pairing evidence lacks a completed binding in {filename.name}")
            check(evidence.get("screenshot") == f"evidence/{filename.stem}.png"
                  and filename.with_suffix(".png").is_file(),
                  f"Missing matching pairing screenshot for {filename.name}")
        else:
            check("linked" in evidence or "offlinePaired" in evidence,
                  f"iOS pairing evidence lacks a completed binding in {filename.name}")
        check(all(evidence.get(k, True) is True for k in ("linked", "offlinePaired")),
              f"iOS pairing evidence lacks a completed binding in {filename.name}")


def verify_ios_live(key, plan, live):
    entry = live.get(key, {})
    check(entry.get("plan") == plan and entry.get("run") and entry.get("evidence"),
          f"no matching simulator run for {key}")


def verify_native_actions(write):
    """Keep source expectations, native wiring and simulator observations separate."""
    actions = json.loads((PARITY / "actions.json").read_text())["actions"]
    names = {a["id"] for a in actions}
    history = {}
    for platform in ["android", "ios"]:
        original = rows(PARITY / platform / "full-matrix.tsv")
        check(Counter(row["action"] for row in original) == Counter(a["testID"] for a in actions),
              f"{platform} historical matrix does not cover the 154 distinct actions")
        history[platform] = {row["action"]: row["result"] for row in original}

    kotlin = rows(ROOT / "android/parity/actions.tsv")
    check(Counter(row["source_action"] for row in kotlin) == Counter(names), "Android action inventory")
    android = {r["source_action"]: r["android_status"] for r in kotlin}
    check(set(android.values()) <= {"exercised", "missing", "ui-wired"}, "unknown Android status")
    apple = (ROOT / "apple/ACTION_COVERAGE.md").read_text()
    swift = re.findall(r'^\| `(action\.[^`]+)` \| `([^`]+)` \| ([^|]+) \|$', apple, re.M)
    check(Counter(name for name, _, _ in swift) == Counter(names), "iOS action inventory")
    ios = {name: (route, result) for name, route, result in swift}
    live_path = ROOT / "docs/migration/evidence/ios-live.json"
    live = json.loads(live_path.read_text()) if live_path.exists() else {}
    swift_status = {
        "Unavailable or not yet implemented": "missing",
        "Wired; individual behavior not verified": "ui-wired",
        "Passed on simulator with firmware bridge": "exercised",
        "Both lenses reached ready on simulator": "exercised",
        "Ring reached ready on simulator": "exercised",
        "Simulator sent value 80; G2 wire event decoded": "exercised",
    }
    routes = json.loads((ROOT / "apple/Example/EvenRealitiesExample/routes.json").read_text())
    locations = {action["id"]: r["path"] for r in routes for action in r["actions"]}
    table = [["action", "screen", "original_android", "original_ios",
              "native_android", "native_ios", "ios_observation"]]
    for source in actions:
        name, key = source["id"], source["testID"]
        route, observation = ios[name]
        check(route == locations[name], f"{name} appears on {route} instead of {locations[name]}")
        if observation.startswith("Partial: "):
            swift_status[observation] = "partial"
        if observation.startswith("Unsupported on iOS: "):
            swift_status[observation] = "platform-limited"
        evidence = re.fullmatch(r"Simulator .+ \((evidence/[a-z0-9-]+\.json)\)", observation)
        if evidence:
            filename = ROOT / "apple" / evidence[1]
            verify_ios_evidence(name, filename)
            swift_status[observation] = "exercised"
        exercised = re.fullmatch(r"Exercised on the simulator with real firmware(?:; same limit as the original matrix \((\w+)\))?", observation)
        if exercised:
            verify_ios_live(key, exercised[1] or "pass", live)
            swift_status[observation] = "exercised"
        check(observation in swift_status, f"unclassified iOS evidence for {name}: {observation}")
        table.append([name, route, history["android"][key], history["ios"][key],
                      android[name], swift_status[observation], observation])
    path = PARITY / "native.tsv"
    data = "".join("\t".join(row) + "\n" for row in table)
    if write:
        path.write_text(data, encoding="utf-8")
    check(path.read_text(encoding="utf-8") == data,
          "refresh the native evidence table with python3 tools/migration.py --write-actions")
    for index, platform in [(4, "Android"), (5, "iOS")]:
        print(platform, "actions", dict(Counter(row[index] for row in table[1:])))
    return sum(row[i] != "exercised" for row in table[1:] for i in [4, 5])


def verify_identifiers():
    prefix = "dev.h82.evenrealities"
    app = prefix + ".example"
    for crate, suffix in [("even-sdk", ".bindings"), ("even-testing", ".testing.bindings")]:
        config = tomllib.loads((ROOT / "crates" / crate / "uniffi.toml").read_text())
        check(config["bindings"]["kotlin"]["package_name"] == prefix + suffix, crate)
    for module, suffix in [("sdk", ""), ("testing", ".testing"), ("app", ".example"),
                            ("consumer", ".consumer"), ("host-testing", None)]:
        gradle = (ROOT / "android" / module / "build.gradle.kts").read_text()
        if suffix is not None:
            check(f'namespace = "{prefix}{suffix}"' in gradle, f"namespace mismatch in {module}")
        if module in ("consumer", "app"):
            check(f'applicationId = "{prefix}{suffix}"' in gradle, f"Android ID mismatch in {module}")
        else:
            check(f'groupId = "{prefix}"' in gradle, f"Maven group mismatch in {module}")
            artifact = {"sdk": "evenrealities", "testing": "evenrealitiestesting",
                        "host-testing": "evenrealitieshosttesting"}[module]
            check(f'artifactId = "{artifact}"' in gradle, f"artifact mismatch in {module}")
    project = (ROOT / "apple/Example/EvenRealitiesExample.xcodeproj/project.pbxproj").read_text()
    ids = re.findall(r'PRODUCT_BUNDLE_IDENTIFIER = ([^;]+);', project)
    expected = [app, app + ".tests", app + ".uitests", prefix + ".testharness"]
    check(Counter(ids) == Counter(expected * 2), f"Apple bundle IDs differ across targets or configurations: {ids}")
    gpui = (ROOT / "crates/even-emulator-gpui/src/windows/mod.rs").read_text()
    check(f'app_id: Some("{prefix}.emulator".into())' in gpui, "GPUI application ID")
    print(f"Verified {app} on both platforms, test IDs, GPUI, Maven and UniFFI namespaces.")


def update_report():
    """Report counters are projections, never a source of test evidence."""
    files = Counter(r["disposition"] for r in rows(DOC / "files.tsv"))
    cases = rows(DOC / "tests.tsv")
    tests = Counter(r["coverage"] for r in cases)
    emulator = Counter(r["coverage"] for r in cases if r["source"].startswith("apps/emulator/"))
    native = rows(PARITY / "native.tsv")

    def test_counts(counts):
        return (f"{counts.total():,}개 중 이관 {counts['ported']}개, 일부 이관 {counts['partial']}개, "
                f"미이관 {counts['open']}개")

    def mobile(column):
        c = Counter(r[column] for r in native)
        return (f"43개 경로와 {c.total()}개 ID 일치. 개별 실행 확인 {c['exercised']}개, "
                f"연결 후 개별 검증 대기 {c['ui-wired']}개, 부분 구현 {c['partial']}개, 플랫폼 제한 {c['platform-limited']}개, 미구현 {c['missing']}개")

    summary = {
        "원본 파일": (f"그대로 이전 {files['moved']}개, 재작성 {files['rewritten']}개, 통합 {files['merged']}개, "
                   f"제외 {files['excluded']}개, 일부 이전 {files['partial']}개"),
        "원본 테스트 선언": test_counts(tests),
        "위에 포함된 에뮬레이터 Vitest·Bun 테스트": test_counts(emulator),
        "Android": mobile("native_android"),
        "iOS": mobile("native_ios"),
    }
    path = DOC / "report.ko.md"
    report = path.read_text()
    for name, value in summary.items():
        report, n = re.subn(r"^\| " + re.escape(name) + r" \| [^|]* \|$", f"| {name} | {value} |", report, flags=re.M)
        check(n == 1, f"expected one row for {name}")
    path.write_text(report)

    def declarations(title, counts):
        return f"| {title} | {counts['ported']} ported, {counts['partial']} partial, {counts['open']} open. |"

    output = [
        f"| {files.total()} files | {files['moved']} unchanged, {files['rewritten']} rewritten, "
        f"{files['merged']} merged, {files['excluded']} excluded, {files['partial']} partial. |",
        declarations("1,039 source test declarations", tests),
        declarations("80 emulator Vitest and Bun declarations, included above", emulator),
    ]
    remaining = 0
    for title, column in (("Android", "native_android"), ("iOS", "native_ios")):
        c = Counter(r[column] for r in native)
        remaining += c.total() - c["exercised"]
        output.append(f"| {title} | {c['exercised']} exercised, {c['ui-wired']} wired without individual verification, "
                      f"{c['partial']} partial, {c['platform-limited']} platform limits, {c['missing']} missing. |")
    action_doc = DOC / "action-validation.md"
    description = action_doc.read_text()
    for status in ("exercised", "ui-wired", "partial", "platform-limited"):
        values = [sum(r[field] == status for r in native) for field in ("native_android", "native_ios")]
        label = f"| Native `{status}` |"
        description, n = re.subn("^" + re.escape(label) + r" [0-9]+ [|] [0-9]+ [|]$",
                                 f"{label} {values[0]} | {values[1]} |", description, flags=re.M)
        check(n == 1, f"expected one action count row for {status}")
    action_doc.write_text(description)
    unresolved = files["partial"] + tests.total() - tests["ported"]
    output.append(f"| Completion gate | {unresolved:,} unresolved file and test mappings. "
                  f"{remaining} platform/action pairs still need evidence. |")
    path = DOC / "verification.md"
    start, end = "<!-- migration-counts -->", "<!-- /migration-counts -->"
    # Avoid splitting the Markdown table with a block comment.
    report = path.read_text()
    head, tail = report.split(start)
    _, tail = tail.split(end)
    path.write_text(head + start + "\n| Scope | Result |\n| --- | --- |\n" + "\n".join(output)
                    + "\n" + end + tail)


def verify_dependencies():
    files = subprocess.check_output(["git", "ls-files", "-co", "--exclude-standard", "-z"], cwd=ROOT).decode().split("\0")
    for name in files:
        check(not name.endswith((".js", ".jsx", ".mjs", ".cjs", ".ts", ".tsx", "package.json", "pnpm-lock.yaml")),
              f"retired dependency: {name}")
    tree = subprocess.check_output(["cargo", "tree", "--locked", "-p", "even-sdk",
                                    "--edges", "normal", "--prefix", "none"], cwd=ROOT, text=True)
    forbidden = re.findall(r"^(?:even-emulator-\S+|even-testing|gpui\S*|napi\S*) ", tree, re.M)
    check(not forbidden, f"host packages in mobile SDK: {forbidden}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--require-complete", action="store_true")
    parser.add_argument("--write-summary", action="store_true", help="refresh counts in the Korean migration report")
    parser.add_argument("--write-tests", action="store_true", help="refresh test links from the local coverage tables")
    parser.add_argument("--write-actions", action="store_true", help="regenerate the native action evidence table")
    options = parser.parse_args()
    try:
        gaps = verify_files(options.write_tests)
        verify_actions()
        actions = verify_native_actions(options.write_actions)
        verify_identifiers()
        verify_dependencies()
        if options.write_summary:
            update_report()
        if options.require_complete:
            check(not gaps and not actions, f"unresolved file/test mappings: {gaps}, unverified platform actions: {actions}")
    except (KeyError, ValueError, OSError) as error:
        sys.exit(str(error))
