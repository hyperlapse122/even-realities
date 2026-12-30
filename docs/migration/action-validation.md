# Offline action validation

Run the Python checks from the repository root. They use Python 3.9 or later and read saved files without launching a native app.

```sh
python3 -B tools/parity/validate.py inventory
python3 -B -m unittest discover -s tools/parity
```

`inventory` joins the original [action registry](parity/actions.json) by its dotted action ID to the [native inventory](parity/native.tsv), and by its test ID to the [original expectations](parity/expectations.json) and historical [Android](parity/android/full-matrix.tsv) and [iOS](parity/ios/full-matrix.tsv) matrices. Each source must contain every action exactly once. The check validates plan reasons, evidence types, and platform and filter overrides.

| Coverage in the saved inputs | Android | iOS |
| --- | ---: | ---: |
| Historical `pass` | 135 | 132 |
| Historical `unsupported_by_emulator` | 18 | 18 |
| Historical `unavailable_on_platform` | 1 | 4 |
| Native `exercised` | 154 | 154 |
| Native `ui-wired` | 0 | 0 |
| Native `partial` | 0 | 0 |
| Native `platform-limited` | 0 | 0 |

Each platform has 154 actions. Native counts describe the observations already recorded in `native.tsv`. A historical pointer check verifies the type of evidence listed in the archive. Replaying a saved window checks its captured observations.

## Check a saved report

Provide the expected run ID, platform, device identifier, and process exit code from the run's independent record. Omit `--device` for a null device. For a filtered report, repeat `--action` for each expected test ID. The tool checks the ordered selection against the original matrix.

```sh
python3 -B tools/parity/validate.py report saved/run-01/report.json \
  --platform android --run-id run-01 --device example-android --process-code 0 \
  --action action-devices-start-scan --require-screenshots
```

The report checker reads the unattended JSON schema shared with the Rust report fixture. It checks run identity, step outcomes, plan types, evidence pointers, elapsed time, firmware metadata, and the verdict and exit code. An observed limitation can produce a passed step with a UI pointer and the plan's reason. The summary includes both step and plan counts. An unfinished report keeps its recorded steps and cannot return a successful exit. An archived repro string is treated as text.

The checker accepts zero as a battery percentage. If the report directory contains `faults.jsonl`, the first record must match the report's fault configuration. The checker compares each saved battery or notification fault with the configured settings, including delay, drop, and disconnect precedence. It accepts partial logs from interrupted runs. The log records what the exporter observed. Live fault delivery and recovery require runtime evidence.

Attachments resolve inside the report's directory. A referenced screenshot must be a nonempty file with a PNG signature. For an archived mounted Android run, pass `--mounted-log interactions.jsonl` to require a successful tap or touch receipt and a screenshot for each passed tap. Add `--touch-only` to require touch receipts. A touch also requires its run-local `device/before-<test-ID>.png`.

The report writer in [report.py](../../tools/parity/report.py) writes all steps as `not_run` on creation. It publishes complete JSON files after each result and freezes the report on finish. Use `create_run_directory` in [freshness.py](../../tools/parity/freshness.py) to claim a fresh directory by platform, device, and run ID. A duplicate claim fails and preserves the first run's files. The `device_file` helper computes the archived Android filename for a run. Report creation requires a local filesystem that supports hard links.

### Combine mounted attempts

For mounted Android reports, list the saved runs in order from oldest to newest. For each run supply the report path relative to the manifest, the run ID, device identifier, recorded process code, and the log path relative to the report. A filtered run also needs its selected test IDs. Use a null process code when the process exit status was lost.

```json
{
  "runs": [{
    "report": "run-01/report.json",
    "run_id": "run-01",
    "device": "example-android",
    "process_code": 0,
    "log": "interactions.jsonl",
    "actions": ["action-devices-start-scan"]
  }]
}
```

```sh
python3 -B tools/parity/validate.py mounted-history saved/runs.json
python3 -B tools/parity/validate.py mounted-history saved/runs.json --tsv
```

The JSON contains every attempt and counts the latest result for each action. The TSV contains one row per action with its latest result. A later run that selected an action and left it `not_run` takes precedence over an older pass. The command exits 1 until every action has a passed latest result. With `--touch-only`, each latest tap must have a touch receipt.

## Replay an evidence window

A replay checks a single action against the original plan. Preserve the run ID and action ID when exporting the evidence. For a filtered plan, save `"filtered": true` and pass `--filtered`.

```sh
python3 -B tools/parity/validate.py replay saved/run-01/start-scan.json \
  --platform android --run-id run-01 --action action-devices-start-scan
```

A minimal capture for this action has the following fields.

```json
{
  "action": "action-devices-start-scan",
  "platform": "android",
  "run_id": "run-01",
  "started_ms": 0,
  "first_proof_ms": 100,
  "ended_ms": 1100,
  "marker": {"seq": 9, "commandIndex": 2},
  "events": [],
  "commands": [{"index": 3, "type": "scan_start"}],
  "snapshot": {},
  "ui": {
    "scan-status": {"text": "Scan: scanning"},
    "device-name-g2_r": {"text": "Even G2"}
  }
}
```

- Use device time in milliseconds for the window and settling interval. Quiet and scan-stop plans run through the full window. Firmware plans use a minimum timeout of 45,000 ms where a full window is required. Allow 1,000 ms after the first proof for late firmware rejection.
- Preserve increasing event sequence numbers and command indexes. The marker excludes earlier wire, restart, rejection, and action-specific bridge evidence. The most recent scan command can establish that scanning was already stopped.
- Record wire events as `{seq, kind, data: {peer, characteristic, hex}}`, with `wire_in` for writes and `wire_out` for replies. G2 fragments are reassembled and checked together. R1 accepts its app and firmware v2 frame formats. An expected raw send can contain deliberately unframed bytes.
- Preserve the final snapshot and UI observations. Use `"text": null` for an observed absent control and `"enabled": false` for an observed disabled control. A missing UI observation cannot prove absence. For lens drawing, include the initial frame sequence as `marker.frame` and the final pixel count in the snapshot.
- Include firmware log and restart events with their original `device`, `kind`, and `data`. The replay checks logged rejections after the marker, including expected rejections when the plan calls for one.

The replay trusts the exporter to supply a complete window and to record its timing and identity. A report check validates references and metadata. The replay checks the packet bytes and other observations supplied in its capture. The replay JSON includes a shell-quoted `repro` command with the same capture, catalog paths, and filter mode. Run it in a POSIX shell to repeat the file check.

## Check a saved build record

List the files or directories the build reads under a source root. Include tool versions, build commands, and baked settings that affect the result in the manifest's `settings` object.

```json
{
  "inputs": ["apple/Example", "crates/even-sdk/Cargo.toml", "Cargo.lock"],
  "settings": {"configuration": "Release", "toolchain": "recorded-toolchain-version"}
}
```

```sh
python3 -B tools/parity/validate.py build-record --root . --manifest saved/inputs.json
python3 -B tools/parity/validate.py build-record --root . \
  --manifest saved/inputs.json --record saved/build/matrix-build.json
```

Save the first command's `sources` value when the build is produced. In the record, add an `app` field with a relative path to a nonempty build artifact alongside or below the record. The second command checks the current file contents and settings. New files under a declared directory count as inputs. Use a manifest that excludes generated output. Legacy record fingerprints need to be regenerated for this format.

Start with the [Android release input list](../../tools/parity/android-release-inputs.json) or the [iOS release input list](../../tools/parity/ios-release-inputs.json). They cover the native example, local SDK dependencies, and binding generator inputs for the commands shown. Copy the relevant manifest and record the tool versions and build settings for the artifact you produced. The optional `environment` list adds the current value of each named variable to the fingerprint. Android uses this to detect changes to `ANDROID_NDK_HOME` or the default SDK location under `ANDROID_HOME`. Record the effective tool versions too if an installer can change them at the same path.

A Python build caller can use `ensure_build(root, manifest, output, build)` in [freshness.py](../../tools/parity/freshness.py). The callback receives a fresh staging directory and returns a filename relative to that directory. For an iOS app bundle, return the relative path to its archive file. The helper holds an exclusive lock for the output directory, checks the inputs again after building, and publishes the record atomically. It preserves the preceding record if the build fails or the inputs change during the build. The caller supplies the actual build command.

## Acquire a resource lock

Use `acquire_lock(directory, name)` in [locks.py](../../tools/parity/locks.py) as a context manager. Every process that uses the same resource must use the same name and directory on a local POSIX filesystem. Contention fails immediately by default. Set a finite `timeout` in seconds to wait and pass `log` to receive the holder notice. The operating system releases the lock when the last file descriptor closes. A killed process can leave a holder record, which the next owner replaces. Keep the guard files in place so all processes contend on the same inode.

## Exit status and coverage

The commands emit JSON to stdout. Invalid or unreadable inputs produce a diagnostic on stderr and exit 2. A valid report preserves the run's exit status, including 1 for failure, 2 when it could not run, 3 for incomplete, and 130 or 143 for interruption. A zero process exit without a finished passed report becomes 1. A replay with missing evidence or a stale build record also exits 1.

All 60 pinned matrix declarations have replacements in the [test mapping](../../crates/even-sdk/test-mapping.tsv). The original mounted driver (`node-driver.test.tsx:114`) now runs against the Android example activity on a desktop JVM. Its [test process](../../android/app/src/test/kotlin/dev/h82/evenrealities/example/MountedDriverTest.kt) receives tap, type, read, screenshot and done commands on a per-run loopback channel. Only the test process has a driver. A command that fails returns its sequence number and error class, and the next command can still run.

### Run the mounted Android driver

Build the local Android and host bindings first. Run from the repository root and select a new output directory each time.

```sh
python3 -B tools/parity/mounted.py --output target/mounted/local
EVEN_REQUIRE_RENODE=1 python3 -B tools/parity/mounted.py \
  --host target/release/even-test-host --output target/mounted/firmware
```

The local run checks edits, missing elements, disabled controls, password redaction and refusal to capture the connection form. The firmware run requires the private [release inputs](firmware-cache.md). A [saved report](../../android/evidence/jvm-reconnected.json) records two separate authenticated connections. Both the initial connection and the retry have three G2 replies and two R1 replies, with bidirectional frames on each of the three peers. The [capture](../../android/evidence/jvm-reconnected.png) shows the connected peers on the second attempt. With the build connection fixed, the app hid both connection choices. After reconnecting, the activity set brightness to 80, enabled silent mode and turned off wear detection. The Rust verifier correlated each firmware response with its request and checked the value. Authentication cleared on teardown.

The first firmware attempt checked authentication after the activity was gone. Subsequent tests take separate live and teardown snapshots. An initial immediate report also observed an incomplete exchange. The driver waits up to 20 seconds for matching replies. It fails on a broken frame or wrong clock. It reads the host event cursor before reconnecting so earlier replies cannot satisfy a second connection.

This test uses Robolectric on the JVM. Keep the results separate from action evidence collected on the Android Emulator and iOS Simulator.

## Prepare an isolated run

```sh
python3 -B tools/parity/validate.py plan --android emulator-5558 --ios sim --only '^action-settings-g2-set-brightness$'
python3 -B -m unittest discover -s tools/parity
```

The identifiers above are plan inputs. This command selects actions without launching a device. Use the actual assigned simulator and emulator identifiers when preparing a run. The [runner tests](../../tools/parity/test_matrix_runner.py) cover filtering and selection. [Process tests](evidence/matrix-process.md) cover executable selection, cancellation, termination ordering and helper cleanup. [DriverChannel](../../tools/parity/channel.py) accepts one reply per request over an isolated loopback endpoint. Do not publish its temporary URL.

The Android release build accepts a loopback or Android Emulator host endpoint in `EVEN_EMULATOR_WS_URL`. Two isolated APK builds embedded the requested `ws://10.0.2.2:47815/` and `ws://127.0.0.1:47811/` routes. An external hostname was rejected before compilation. The build check did not launch the APKs.

## Run the actions on devices

These tools start real firmware. Build the host first with `cargo build --locked -p even-testing --bin even-test-host`. Build the debug APKs with `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`. For iOS, run `python3 tools/bindings.py apple --debug`, generate the project with XcodeGen, and run `xcodebuild build-for-testing` with `-derivedDataPath target/ios-derived`. Every run needs a new output directory, which stays private.

[live.py](../../tools/parity/live.py) runs the selected actions on one Android Emulator or iOS simulator. For iOS, build the app into `target/ios-derived` on macOS and pass the booted simulator with `--udid`.

```sh
python3 tools/parity/live.py --output target/matrix/one --serial emulator-5586 --adb "simlock adb"
python3 tools/parity/live.py --output target/matrix/ios --udid SIMULATOR_UDID --photo docs/migration/parity/gallery-pick.png
```

On iOS the driver is `MatrixDriverTests` in the app's UI tests. It answers the same requests as the Android driver. What each action must send, receive and change comes from the same expectations on both platforms. An `ios` entry in [native-ui.json](parity/native-ui.json) replaces only controls and words that differ in the iOS app.

To run the firmware on another computer, set `EVEN_HOST_SERVER` and `EVEN_HOST_KEY` in the environment and add `--host tools/remote-test-host`. A run without `--only` takes several hours on one device.

[record.py](../../tools/parity/record.py) adds the actions that passed to [android-live.json](evidence/android-live.json) or [ios-live.json](evidence/ios-live.json).

### Create a throwaway device

[devices.py](../../tools/parity/devices.py) creates, lists and deletes devices named `even-par-*`. It refuses any other name, so devices made by hand are safe. A new emulator copies the system image and profile of the first other AVD, or the one given with `--template`. A new simulator copies an installed simulator in the same way. Set `ANDROID_HOME` for Android. iOS needs macOS.

```sh
python3 tools/parity/devices.py create android
python3 tools/parity/devices.py list
python3 tools/parity/devices.py delete android even-par-1a2b3c-android1
```

`create` prints one JSON line with the serial or UDID in `id`. To use a device leased from a pool, check it with the pool's command. A leased device is never created or deleted here.

```sh
python3 tools/parity/devices.py --adb "simlock adb" use android emulator-5586
```

### Run several devices at once

[parallel.py](../../tools/parity/parallel.py) runs the whole selection on each device, because later actions rely on links that earlier ones made. Each run has its own firmware host and output directory. Use `--serial` for leased emulators and `--create` for throwaway ones, which are deleted at the end. With `--ios`, the devices are simulators, and `--udid` names the booted ones. One run uses one platform.

```sh
python3 tools/parity/parallel.py --output target/matrix/two --create 2 -- --photo photo.png
```

The output holds one directory and log for each device, and `summary.json`. The exit code is the worst of the runs. SIGINT or SIGTERM stops every run and still deletes the created devices.

### Use the GPUI workbench as the firmware host

The driver build of the workbench can host the firmware in place of `even-test-host`. [gpui.py](../../tools/parity/gpui.py) writes request files, matches each answer by its ID and saves the workbench window after each action as `device/<test-ID>-gpui.png`. On Linux, [gpui-display.sh](../../scripts/emulator/gpui-display.sh) starts a private X display. It needs Xvfb, xdotool and ImageMagick, or `nix-shell` to provide them.

```sh
cargo build --locked -p even-emulator-gpui --features driver
python3 tools/parity/live.py --output target/matrix/gpui --serial emulator-5586 \
  --workbench target/debug/even-emu-gpui --only '^action-devices-'
```

Replace `--serial` with `--jvm` to run the debug app in a desktop JVM. This needs no device and checks the tools and the shared code. It cannot use sliders, system dialogs or the picture picker, and it does not count as Android evidence.

### Collect release evidence

[release.py](../../tools/parity/release.py) builds the release app, runs its UI on the named device against real firmware, and checks the result. On Android it signs the release APK with the local debug key so that the UI test may drive it. On macOS it runs the XCUITest suite against a Release build.

```sh
python3 tools/parity/release.py android --serial emulator-5586 --adb "simlock adb" --output target/release-evidence/android
python3 tools/parity/release.py ios --udid SIMULATOR_UDID --output target/release-evidence/ios
python3 tools/parity/release.py check target/release-evidence/android
```

The check needs a screenshot and accessibility tree of each main screen, an exchange verified by the firmware host, wire traffic in both directions for both lenses and the ring, a device log and an inspected release app. It prints each missing item and exits 1. Add `--plant-failure` to prove that a failure is reported. That run always exits 1. `release.py jvm` rehearses the Android flow with the debug app in a desktop JVM and is not release evidence.

## Check notification faults

The [test controller](../emulator/consumer.md#notification-faults) can delay, drop and disconnect on real subscribed notifications. This test exercises a fresh R1 session, write receipts, ordered fault records and a replacement WebSocket connection.

```sh
EVEN_REQUIRE_RENODE=1 cargo test --offline --locked -p even-emulator-bridge --test server notification_fault
```

The initial attempt assumed one notification per pairing write. R1 firmware delivered several notifications at the same virtual time, reaching the disconnect threshold immediately. The final test pairs before subscribing and sends one status request at a time. It passed in 10.67 seconds and checked the close reason. No synthetic replies are generated.
