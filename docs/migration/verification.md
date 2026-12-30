# Verification record

The [decision log](decisions.tsv) and the [test ledger](tests.tsv) distinguish new work from the source revision. [Original Android](parity/android/full-matrix.tsv) and [original iOS](parity/ios/full-matrix.tsv) results are historical. No source pass is inherited by a native application.

## Latest results

These ran on 2026-12-30 on Linux, on the sources of the commit that contains this file. Later sections describe older snapshots.

| Check | Result |
| --- | --- |
| Rust workspace, `cargo test --locked --workspace` in three parallel parts | 1,163 passed, none failed. The 85 ignored tests need firmware or write fixtures. |
| Rust firmware tests, `tools/firmware_tests.py --suite rust` | All 81 passed, among them complete installs on both lenses. A restart of the computer split the run into 54 and 27 tests. The four other ignored tests are benchmarks and fixture writers. |
| Kotlin firmware tests, `tools/firmware_tests.py --suite kotlin` | 480 passed, none failed or skipped. |
| Android app on a Pixel 9 emulator | Seven instrumentation tests passed, and 29 AI, microphone and device actions passed again after the last SDK change. |
| Clippy with `-D warnings`, `cargo fmt --check`, Python tools and public scan | Passed. |
| Swift packages and the iOS app | Not repeated in full on these sources. [iOS verification](../../apple/VERIFICATION.md) lists what ran. |

## How to interpret this import

The migration is **incomplete**. Run `python3 tools/migration.py` for consistency checks. Run `python3 tools/migration.py --require-complete` to check incomplete files, test declarations and application actions. The command currently exits 1. The checks below do not waive those gaps. A declaration can contain several parameterized cases. Historical records, navigation IDs, protocol-level tests and exercised UI operations answer different questions.

| Check | Observed result and scope |
| --- | --- |
| Pinned import | All 938 blobs matched their Git IDs. [Files](files.tsv) preserves every source name, mode, ID, decision and destination. Both native catalogs have the 43 paths and 154 action IDs. |
| Standalone distribution | [Builder](../../tools/packages.py) checks archive contents and installs from a temporary copy. The host tests require a separate Renode executable and firmware cache. The Android JVM native host and macOS Swift host were run on Apple Silicon. Intel host slices are built, their execution is unverified. |
| Framework removal | Cargo dependency checks exclude the host engine, GPUI, test bindings and N-API from the mobile SDK. Historical text includes retired technologies for provenance. |
| Native applications | Read [Android verification](../../android/VERIFICATION.md) and [iOS verification](../../apple/VERIFICATION.md) alongside the Android [action ledger](../../android/parity/actions.tsv) and [Swift action ledger](../../apple/ACTION_COVERAGE.md). Both ledgers list all 154 original actions as exercised, with the screen, the bridge frames, the firmware reply and the emulator state compared for each. The new identifiers are checked independently. |
| Firmware | [Scenario evidence](evidence/scenarios.json) lists the firmware hashes and the successful steps for each scenario. Generate it from six fresh report directories using `python3 scripts/emulator/scenario-evidence.py target/evidence/scenarios --compare docs/migration/evidence/scenarios.json`. The baseline was extended only after replaying the prior G2 release. R1 sleep now uses an isolated ring when the cache supplies the firmware. Explicit inputs remain under caller control. |
| Firmware fixture tests | `cargo test --locked -p even-testing --test fixtures -- --include-ignored` passed six tests. They include screenshot changes and G2 auth, two versions of R1 health requests including expected silence, and injected wear, sleep, vitals and step reports. |
| Shared session | `cargo test --locked -p even-testing --test session -- --ignored` passed. Two generations of three peers reached ready. The first exchange checked authenticated firmware, role, both clocks, three setting writes and matching echoes. Rejection tests removed specific wire events, supplied a wrong backend and damaged a frame. A second run also transferred a multi-frame notification whitelist through the SDK and checked successful START, DATA and RESULT replies from the right lens. |
| Test host | `cargo test --locked -p even-testing --test host -- --ignored` passed. A real subprocess served raw WebSocket scans, connections and subscriptions, handled SIGINT and SIGTERM and wrote credential-free evidence. |
| GPUI | The driver captured Device, 2x zoom, Events, Protocol Console, Logs, Inspector and Scenarios after moving the assets. The wall-clock pacing test failed during concurrent Renode work and passed in isolation and during a serial repeat. The virtual-time test also failed during a run with multiple active Renode processes. Both tests later passed in isolation and in a serial workspace library and binary run. Their time limits were unchanged. |
| Previous runs | The original two-board R1 health run exceeded the scenario deadline. A workspace test with the old paths was interrupted after 228 earlier passes and 27 ignores. Neither counts as a passing workspace run. |

Three `renode_g2_files` tests were deliberately run without the external schema. All three timed out waiting for a settings report. The previous service encoder silently returned an empty payload without that schema. Typed service definitions now encode and parse settings, reports, explicit zeroes, and acknowledgements from the independent numeric builders. After the repair, all three passed with the independent schema, including a 244-byte write, good and damaged uploads, queued settings requests, a restart and a reset. They now run by default. Generic requests for absent schemas remain errors.

## Results by source and platform

[Native parity](parity/native.tsv) compares original outcomes and current implementations one action at a time. Regenerate it with `python3 tools/migration.py --write-actions`. Source passes, platform exclusions and known firmware limitations stay in separate columns. A manual firmware check covers the action described by the observation. It cannot validate every parameter, failure path or adjacent screen.

<!-- migration-counts -->
| Scope | Result |
| --- | --- |
| 938 files | 231 unchanged, 479 rewritten, 81 merged, 144 excluded, 3 partial. |
| 1,039 source test declarations | 1039 ported, 0 partial, 0 open. |
| 80 emulator Vitest and Bun declarations, included above | 80 ported, 0 partial, 0 open. |
| Android | 154 exercised, 0 wired without individual verification, 0 partial, 0 platform limits, 0 missing. |
| iOS | 154 exercised, 0 wired without individual verification, 0 partial, 0 platform limits, 0 missing. |
| Completion gate | 3 unresolved file and test mappings. 0 platform/action pairs still need evidence. |
<!-- /migration-counts -->

Both examples used `dev.h82.evenrealities.example` for three ready peers, five subscriptions and the brightness 80 write. Android additionally exercised three whitelist operations and checked the START, DATA and RESULT acknowledgements. The app screenshots for [Android](../../android/evidence/renode-three-peers.png) and [iOS](../../apple/evidence/newid-devices-ready.png) and [iOS bridge record](../../apple/evidence/newid-bridge.json) show the specific runs. See the platform reports for which interactions were made after the ID change and which earlier images they retain. The final Bluetooth refresh, log, file, Quicklist and authentication controls have build or unit coverage only unless the platform report explicitly states otherwise.

## Follow-up firmware and wire checks

The tests below use the same shared session as the native wrappers. These results are separate from the per-action mobile ledgers.

| Check | Observations |
| --- | --- |
| `cargo test --locked -p even-emulator-core --test g2_protocol services_` | Ten service tests passed with the built-in table. The full 362-message schema has its own test. |
| `cargo test --locked -p even-sdk --lib` | 98 passed, two bundle-dependent tests ignored in this invocation. [Source sequences](../../crates/even-sdk/tests/fixtures/app_packets.json) compare entire payloads after G2 frame reassembly. The fixtures came from the pinned mobile builders with a fixed Unix timestamp of 1781900000 and UTC offset of +540 minutes. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-testing --test session sdk_hub_transfer -- --ignored --nocapture` | [Three-peer transport](../../crates/even-testing/tests/session.rs) authenticated against firmware. Field 4 was followed by 20 acknowledged image fragments, then field 8 and 20 more, 74,200 bytes per page. Shutdown closed the page. A completed transfer took 61.15 seconds. Earlier trials mixed board time with bridge time and disconnected before completion. Use one monotonic host clock for notification receipt and ticks. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-testing --test r1_offline_session -- --ignored` | Discovery of both lenses and ring, automatic connection, synthetic advertisement addresses, R1 firmware binding acknowledgement and ownership state passed over WebSocket. |
| Workspace during schema development | A full run reported 462 passes, two failed independent-schema tests and 47 ignored tests. Those failures expected Even AI definitions to be missing. The two replacement tests exercise valid and malformed packets. This run is excluded from completion evidence. |

## Reproduction and test boundaries

Use the [build and firmware instructions](../../README.md). Each row below describes its own run. Never add rows together to estimate unique tests.

| Command or entry point | Observed scope |
| --- | --- |
| `EVEN_REQUIRE_RENODE=1 bash tools/verify-checkout.sh` | Exports the working source with a temporary Git index. The Rust build uses a fresh target directory and an existing offline Cargo cache. No previous repository checkout, generated mobile packages or external research schema is needed. It still requires preinstalled tools and, for the health comparison, both firmware releases and Renode. In the later clean export, 591 Rust tests passed and 41 were ignored. The separately selected two-release health comparison passed in 11.16 s. Python checks passed 25 repository, 93 action runner and 20 firmware-tool tests. |
| `python3 tools/bindings.py` followed by the [Android and Apple build commands](../../README.md#build-from-source) | The Android debug and instrumentation APKs built. 14 Android JVM tests passed. The iOS simulator target built, 6 Swift SDK and 6 example-data tests passed. The Swift consumer verifies discovery and rejection of invalid R1 firmware bytes. |
| `python3 tools/packages.py --verify` | Local Maven SDK AAR and test AAR consumed by an independent Android project, JVM host JAR under JUnit, local SwiftPM package under a separate consumer, and 2 XCTest cases under HostTesting. The temporary consumer PATH excluded Rust, Cargo, UniFFI generators, Node.js, Bun and Expo. Android test APK assembly does not run instrumentation. All 95 files in the staged SHA-256 inventory matched on re-read. |
| `cargo fmt --all -- --check` and `cargo clippy --locked --workspace --all-targets --no-deps --target-dir target/gui -- -D warnings` | Formatting and workspace checks passed. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked --workspace --target-dir target/gui --lib --bins --no-fail-fast -- --test-threads=1` | 208 passed, zero failed and 3 ignored. This run only includes libraries and binaries. The repository has additional integration and documentation tests. |
| `cargo test --locked -p even-emulator-core --test core --test r1_dfu --test r1_frame --test independent_schema --test g2_protocol --no-fail-fast -- --test-threads=1` | 61 passed, 8 ignored. This includes the G2 protocol and independent schema suites listed separately below. |
| `EVEN_G2_BUNDLE="$HOME/.cache/odd-realities/firmware/g2/2.5.0.14/bundle.bin" cargo test --locked -p even-sdk -- --ignored` | The two pinned G2 bundle cases passed when selected explicitly. |
| `cargo test --locked -p even-protocol` | 55 tests passed including original G2 explicit zeroes, shortcut layouts, heartbeat, negative time zones and R1 DFU codec fields. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-emulator-core --test g2_protocol --test independent_schema -- --test-threads=1` | 20 G2 protocol and 9 independent schema tests passed in their respective suites. 7 full-schema cases remained ignored. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-emulator-core --test renode_g2_files -- --test-threads=1` | All three firmware tests passed. See the initial failures above. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-emulator-core --test session --test session_contract --test wire_events --test independent_schema -- --test-threads=2` | 21 passes and 3 ignores. A previous expectation incorrectly counted seven CLI-owned checks as session operations. The session checks the 14 commands in order, and the CLI checks all 21 steps of R1 health. |
| `cargo test --release --locked -p even-testing --test g2_update --test r1_update -- --ignored --test-threads=1 --nocapture` | [Transfer records](evidence/updates.json) and [test scope](firmware-transfers.md). The first G2 test attempt corrupted the command header and got no block reply. With corruption confined to the block, the real lens returned CRC_ERR on service 0xC1. The old coordinator only accepted 0xC0. It now matches sequence and opcode and accepts 0xC1 for BLOCK only. One retry succeeded, persistent corruption exhausted retries and no component was committed. The R1 application booted and authenticated again after storage reopen. |
| `EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-emulator-bridge --test gatt_source_parity -- --ignored --test-threads=1` | Five source tests passed individually and again in a single serial run. They cover token handling, deterministic advertising, three characteristic sets, CCCD, MTU and DFU write policy, and errors after disconnect. |
| `cargo test --locked -p even-testing --test session -- --ignored --nocapture` | The repeat also authenticated G2 right again on the same connection and generation. The previous and new connection generation tests remain distinct. |

The emulator's Rust shortcut vector combines glasses and ring in one field. The original app vector repeats field 13, once per shortcut. Separate builders and golden tests retain both encodings. A top-level DevCfg error field no longer decodes into a successful auth record. A zero device ID survives unpair encoding and the matching MAC is present.

## Session and transport regression runs

* With the original right-only heartbeat, the left firmware emitted a controller reset after 40,181 ms of simulated connection time. A direct 5-second heartbeat to the left bridge peer kept all three roles ready for 65,131 ms. The public session then ran without the experimental write for 65,041 ms, including 13 direct left heartbeat writes. [Baseline and both results](evidence/heartbeat.json) show virtual and elapsed host time separately. Physical BLE retains the earlier right-only policy. The unit tests cover both MTU 23 and MTU 247, monotonic timing and a new connection generation.
* The G2 subscription isolation check initially timed out with the host clock because the test did not advance it. Using bridge-driven time and waiting for the MTU and write replies let the two Renode controllers process the input. The rerun passed in 95.94 s including isolation of right authentication notifications and left microphone data.
* The workspace run failed to start one R1 monitor within 30 s while running alongside G2 firmware. After extending the maximum startup wait to 90 s, the isolated official 2.5.0 to 2.5.1 transfer, cold boot and reopen test passed in 62.03 s. The failed workspace invocation remains a failure.
* Six codec unit tests passed including PCM and packet-loss concealment hashes, closed handles and inconsistent native status. The SDK also exercised three microphone stream tests. The [EvenHub fixture](../../crates/even-protocol/tests/fixtures/hub.json) contains 43 original encoder and parser observations. The replay exposed a missing checked menu index and field ordering difference. After fixing both, the replay and image count limits passed.

```sh
EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-testing --test session sustained_connection -- --ignored --nocapture
EVEN_REQUIRE_RENODE=1 cargo test --locked -p even-emulator-core --test renode_r1_dfu r1_official_250_to_251_dfu_boots_and_survives_reopen -- --test-threads=1
cargo test --locked -p even-lc3 --lib
cargo test --locked -p even-protocol --test source_hub
```

## Follow-up checks on the migrated clients

These runs used different source snapshots. Counts overlap. The tables above retain earlier attempts so a successful focused rerun cannot mask a failed workspace run.

* `EVEN_REQUIRE_RENODE=1 cargo test --offline --locked --workspace --no-fail-fast -- --test-threads=1` initially reported a desktop EvenHub menu vector mismatch. The desktop and mobile encoders now share a builder with an explicit field order. A later frozen run produced 890 passes, one GPUI pacing failure and 70 ignored tests. A three-second virtual interval took 3.124 s of wall time. The same binary passed on its own. Two rustdoc targets could not load the bridge crate while a second build used the same target directory. Repeating `cargo test --offline --locked -p even-emulator-gpui -p even-testing --doc` on the same source with an isolated target directory succeeded. Both targets had zero runnable doc examples.
* `cargo test --offline --locked -p even-sdk --test firmware_cache -- --include-ignored` passed all 23 cases with the [two input roots](firmware-cache.md). The first combined run failed because one test looked for R1 ZIPs under the unpacked cache. Both archive readers now honor the same input override. The separately selected SDK library run passed 251 tests with the pinned G2 input.
* [Android BLE](../../android/parity/ble-source.tsv) has 20 new host tests. [Apple BLE](../../apple/ble-source.tsv) has 11. The reports describe each original case and any behavior outside host coverage. The [R1 updater checks](evidence/r1-updater.tsv) passed 9 Android and 10 Apple host tests. These tests check connection ownership, indication order, cancellation and cleanup. The hardware adapters still require on-device validation.
* The [Android build log](../../android/VERIFICATION.md) distinguishes emulator observations from the unintended physical-device runner selection. The physical-device run timed out and contributes no passing evidence. The [Apple build log](../../apple/VERIFICATION.md) records failures and independent retries. A [fresh iOS pairing run](../../apple/evidence/mobile21-pairing-autonomous.json) showed a completed binding and G2 firmware authentication after 50,620 ms of autonomous emulator time. The UI reported G2 readiness in aggregate. This observation cannot establish individual left and right lens phases.
* `python3 tools/bindings.py mobile`, local Gradle Maven publication, and `EVEN_REQUIRE_RENODE=1 python3 tools/packages.py --verify` produced an 8,161,329-byte Android SDK, a 4,175-byte test AAR and a 9,013,449-byte macOS host JAR for the console-parser revision. The separate consumer Android and test APKs built, the JVM consumer tests passed, and the macOS test package passed 11 XCTest cases in 119.315 s. The first Swift consumer also checked discovery and rejected invalid firmware. This predates the new dedicated G2 connection and the subsequent Bluetooth changes.

### Isolated workspace and host reruns

* A fresh index snapshot with SHA-256 `ab4e1bb6a6bb932602998643cba51088b6865f4a5442bf9a7af6f0e13abea7df` (`git ls-files --stage` output) ran the same serial workspace command from 18:18 to 19:03 UTC on 2026-12-29. All 117 result groups completed, with 960 passes, zero failures and 73 ignored tests. The raw log SHA-256 is `909c83334dd5d90e62af97775519db65d232c4394b6204a9d88b4dc342c8caac`. This snapshot predates the new diagnostics, transfer reset and modeled binding guard.
* `EVEN_REQUIRE_RENODE=1 bash tools/verify-host.sh` passed three Kotlin/JVM tests and 14 Swift tests. The Swift suite took 298.123 seconds. The input and staged release binary checks passed before and after the tests. Both languages exercised bridge options and the firmware-backed host.
* `EVEN_REQUIRE_RENODE=1 bash tools/verify-checkout.sh` independently rebuilt the CLI, binding generator, mobile SDK and testing library in a temporary checkout. The run reported 638 passes and 46 ignores across its selected suites, including the separately selected firmware comparison (23.44 seconds). It discovered six scenarios and 318 message descriptors. It did not run the entire workspace or build native UI targets.
* `cargo test --offline --locked -p even-sdk --lib firmware::transfer_tests::dedicated::reset` initially failed two of three tests because the clear action rejected active transfers. After cancellation and state clearing moved under one session lock, all three passed. These tests exercise reset during an unacknowledged block, a new transfer started before the previous disconnect returns, and clearing a failed release. They inject synthetic components after bundle validation.

### Later local checks

* A subsequent `EVEN_REQUIRE_RENODE=1 python3 tools/packages.py --verify` staged the Android SDK AAR (8,388,342 bytes), Android test AAR (4,175 bytes) and Kotlin/JVM test JAR (9,135,928 bytes). Isolated consumers compiled the app and instrumentation APKs. The JVM consumer passed `startsFirmwareFromPublishedJar` and the SwiftPM host consumer passed 14 tests in 335.715 seconds. Consumer builds had no Rust or Node.js tools on their search path. These measurements apply to this package snapshot. They predate the latest changes to the session API.
* `cargo test --offline --locked -p even-sdk --lib --test g2_link` passed 283 library cases and five public link cases with three ignored library cases. The [link audit](evidence/g2-link.tsv) covers the nonzero ID range, both lenses, retryable exhaustion, and immediate reuse following a failed write.
* `cargo test --offline --locked -p even-sdk --test firmware_owners_parity -- --include-ignored` passed eight tests with locally supplied releases. The [firmware owner table](evidence/firmware-owners-parity.tsv) distinguishes Rust transfer assertions from outstanding native owner assertions.
* The [Bluetooth audit](evidence/ble-both.tsv) now covers 42 declarations. Twelve have partial proof and three apply only to the retired transport. The revised classification uses the [Android](evidence/ble-android-entry.tsv) and [Apple](evidence/ble-apple-entry.tsv) entry-point tests. Hardware behavior remains unverified.

### Frozen workspace run

A temporary Git index exported the tracked and new source files, excluding ignored build outputs. The SHA-256 of the staged file listing from `git ls-files --stage` was `d709d5dd19a9e2b0241ff8d9e01cb3fa02a020f759ecd9a1a2a6015dfc979b24`. On that export, `EVEN_REQUIRE_RENODE=1 cargo test --offline --locked --workspace --no-fail-fast -- --test-threads=1` reported 1,015 passes, zero failures and 78 ignored cases across 123 result groups. The run used a shared Cargo build cache. Later changes to settings, reconnect and disconnect handling need their own results.

### Clean build and native consumers

A later temporary checkout passed `EVEN_REQUIRE_RENODE=1 bash tools/verify-checkout.sh`. Its 68 Rust result groups reported 674 passes, zero failures and 53 ignored cases. The explicit health firmware comparison passed in 19.31 seconds. The script also ran the three Python suites of 34, 98 and 20 tests. It found all six scenarios and 318 generic messages without the source repository. These counts describe a separate run and should not be added to the workspace totals.

After the shared health setup and cache updates, the next local distribution contained an 8,538,345-byte Android library AAR, 4,175-byte test AAR and 9,138,678-byte host JAR. The standalone Android app and instrumentation APKs compiled, the JVM host consumer ran its firmware test, and SwiftPM passed 14 host tests in 360.192 seconds. The [independent consumer](evidence/consumer-scripts.md) also discovered, connected to and disconnected from Renode R1 with the pinned 2.5.0.0005 files. This distribution precedes the named settings selectors.

The [Android host driver](action-validation.md#run-the-mounted-android-driver) checked a first connection, disconnect, reconnect, three settings echoes and teardown in the production activity against real firmware. Separate mounted tests displayed 43 routes, followed 11 Home shortcuts and exercised [nine connection cases](evidence/switch-parity.tsv). For an expired DNS-SD advertisement, both apps retain the fallback address for editing but require rediscovery or a manual choice before sending a pairing code. The pinned source allowed automatic use of that stale address. These tests have no Android Emulator or iOS Simulator destination.

The Android host command `./gradlew --offline :app:testDebugUnitTest --tests '*MountedAppTest*' --tests '*MountedConnectionTest*' --tests '*DeviceFormatsTest*' --tests '*ConnectionCoordinatorTest*' --tests '*QuicklistPayloadTest*'` reported 25 passes with no failures or skips. This includes the lost advertisement, re-resolution at a new address, a single saved selection and the removal of duplicate disabled controls on Health and Firmware. Swift host tests with the same settings bindings reported 124 passes, 7 skipped and no failures.

## What these results do not prove

* Hardware-specific behavior. [Physical BLE validation](physical-ble.md) is tracked in [issue 1](https://github.com/hyperlapse122/even-realities/issues/1).
* AI, speech and health inference with an external service. The app runs used local demo providers, which are chosen explicitly. They never supply firmware replies.
* Audio from a real phone microphone. The tests feed recorded samples on both platforms.
* An R1 update of a physical ring. The bootloader part is a model, as in the original. The application firmware before and after the update is real.
* Intel Macs. The host slices are built for them, but nothing was run on one.
