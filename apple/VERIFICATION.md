# Apple verification

The SDK and test packages use locally generated UniFFI bindings and binary
artifacts. Generate the Apple and host artifacts before running these checks.

```sh
python3 tools/bindings.py apple
python3 tools/bindings.py host
xcrun swift test --package-path apple
xcrun swift test --package-path apple/ExampleData
xcrun swift test --package-path apple/HostTesting
xcrun swift run --package-path apple/Consumer
cd apple/Example
xcodegen generate
xcodebuild -project EvenRealitiesExample.xcodeproj \
  -scheme EvenRealitiesExample -configuration Debug -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

## Current results

Checked on 2026-12-30 with Xcode 27.3, Swift 6.4.4, Rust 1.100.1 and Renode 1.17.1, on an iPhone 18 Pro simulator with iOS 27.3. No physical glasses or ring took part.

These ran on `2fac98d` or `018e273`. Both have the same SDK and app sources as `0e91e45`:

| Command | Result |
| --- | --- |
| `python3 tools/bindings.py apple`, `host` and `android` | exit 0 |
| `xcrun swift run --package-path apple/Consumer` | exit 0 |
| `xcodebuild … -configuration Debug -sdk iphonesimulator … build` | exit 0 |
| `xcodebuild … -configuration Release -destination 'generic/platform=iOS' … build` | exit 0 |
| `python3 tools/parity/release.py ios --udid …` | exit 0: 7 UI tests passed against real firmware, 0 failed, 0 skipped |
| The same with `--plant-failure` | exit 1, from the planted failure alone; the other 6 tests passed |
| `bash tools/verify-host.sh` | exit 0: 14 Swift host tests passed |
| `python3 tools/packages.py --verify` | exit 0: 14 Swift host tests passed; clean Swift and Gradle consumers built |
| `python3 tools/firmware_tests.py --suite swift --only testDedicatedG2Install --host tools/remote-test-host …` | 1 passed in 2,819 s: the complete G2 2.5.1.12 install and the installed version |
| `xcrun swift test --package-path apple` and `apple/ExampleData` | 233 passed, 0 failed. 21 tests that need firmware were skipped; the next row and the G2 install cover 15 of them |
| `python3 tools/firmware_tests.py --suite swift --only R1FirmwareInstallTests …` | 14 passed |
| App unit tests, without the voice tests | 70 passed, and `BridgeControlTests` passed with a host |
| `EvenAiVoiceTests`, each with a new host | 3 passed |
| App UI tests `ActionCatalogUITests` and `ConnectionSwitchUITests` | 6 passed |
| Four tests of `DeviceFlowsUITests`: a lost device, tabs, delegated actions, and an action from each tab | 4 passed |

`packages.py --verify` needs all bindings and the three Maven components first: `./gradlew :sdk:publish :testing:publish :host-testing:publish` in `android`. Otherwise it refuses the stale library.

The whole suite then ran once from start to end on `1f03c55`, on an iPhone 17 simulator with iOS 27.3: `python3 tools/firmware_tests.py --suite swift --host … --udid … --jobs 2 --logs …`. **382 passed, 0 failed, 1 not run.** The firmware hosts ran on a Linux computer through `tools/remote-test-host`, started by a wrapper that waits for a free host. The HostTesting package ran Renode on the Mac.

| Part | Passed |
| --- | --- |
| Swift SDK, with the complete G2 install (1,016 s) and the live R1 transfer (319 s) | 173 |
| `ExampleData` | 83 |
| `HostTesting` | 14 |
| `DocumentParityHost` | 6 |
| App unit tests | 74 |
| App voice tests, each with a new host | 3 |
| App UI tests | 29 |

The sources changed after that run. These ran on `4feece6`, and the complete suite has not been repeated there:

| Part | Result |
| --- | --- |
| Swift SDK, without `R1FirmwareInstallTests` | 154 passed, 7 skipped, 0 failed |
| `ExampleData` | 83 passed |
| App unit tests | 66 passed, 11 skipped, 0 failed |
| The ring update UI test with real firmware | Passed. It also checks that ring connections and offline pairing wait for the update. |
| All 154 actions in one run | Stopped by request after 27 passed and none failed. 127 were not run, so it does not count as a complete run. The action ledger combines earlier runs. |

`MatrixDriverTests` is the test not run in the complete suite. It is a driver for `tools/parity/live.py`. No test records real audio from the phone's microphone. [apple-mac.tsv](../docs/migration/evidence/apple-mac.tsv) names the commit at which each migrated test passed.

An app must be signed, at least ad hoc with `CODE_SIGN_IDENTITY=-`, to use the simulator's Keychain. An unsigned app forgets the chosen emulator.


## Earlier runs

These notes record single checks from before 2026-12-30. Where they say that a
Swift test was skipped, not run or failed, the results above replace them.

The independent consumer invoked a generated Rust session, requested a scan,
reported a discovery and read it back from the snapshot. It also verified
that `R1FirmwareTransfer` rejects invalid firmware bytes with `InvalidInput`.
The Swift tests
checked device classification, control JSON and sequential control and file
subscriptions. A macOS host test started a Renode-backed session, advanced it
100 ms and queried the same session through its authenticated control server.
Two host tests passed after the latest changes, including the original bundled
G2 schema checks. [test-mapping.tsv](test-mapping.tsv) maps the assertions
ported so far to exact source and Swift lines; it is not a complete migration
of the original Vitest and Bun suites.

An iPhone 18 Pro simulator running iOS 27.3 connected to a fresh host Renode
session. The app discovered all three peers, requested MTU 247, subscribed to
five characteristics, and showed all three links as ready. The screenshot
[`evidence/devices-ready.png`](evidence/devices-ready.png) shows that state.
The sanitized [`evidence/bridge-fresh.json`](evidence/bridge-fresh.json) records
the bridge command counts and G2/R1 wire event counts from that run. It contains
neither packet payloads nor credentials.

In a separate fresh session, a loopback relay deliberately closed the shared
WebSocket after all three roles reached ready. The app reconnected and all
three returned to ready. The sanitized command counts rose from three to six
connects and five to ten subscriptions in
[`evidence/reconnect-before.json`](evidence/reconnect-before.json) and
[`evidence/reconnect-after.json`](evidence/reconnect-after.json). The state
after recovery is in
[`evidence/devices-reconnected.png`](evidence/devices-reconnected.png).
The brightness action was then pressed in the simulator and an independent
parser read the G2 wire event. The value sent was 80, as recorded in
[`evidence/brightness.json`](evidence/brightness.json). This proves the write,
not a physical display change.

The separate Debug-only `EvenRealitiesTestHarness` target uses
`EvenRealitiesTesting` from a simulator app. It queried the same session's
status and traffic and issued an `advance` command. The token was cleared
before capturing [`evidence/control-advanced.png`](evidence/control-advanced.png).
Build it with `xcodebuild -scheme EvenRealitiesTestHarness` after generating
the example project. Start `even-test-host` separately and enter its control
URL and token into the harness. The harness must remain in a private test
environment because its control endpoint can operate the emulator.

The simulator app also persisted a new note across an app relaunch. That test
note was deleted afterwards. These checks do not establish real BLE hardware
compatibility, complete UI parity, or correct execution of all 154 actions.
The Swift app currently marks unimplemented actions unavailable. The hosted
Swift XCTest target was built for an iOS simulator, but Xcode did not list the
leased simulator as a destination, so that XCTest was not executed. The
separate simulator control harness was executed instead.

[ACTION_COVERAGE.md](ACTION_COVERAGE.md) lists each source action, its screen,
and its current status. Run `python3 apple/action-coverage.py` after changing
the action wiring. A wired action still needs its own firmware check, and local
notes and list changes do not prove synchronization to glasses.

The app was separately built and launched with bundle identifier
`dev.h82.evenrealities.example`. On that installation, adding a note with an
empty title and nonempty body produced the original default title “Untitled”;
the test note was then removed. A fresh Renode host was used to reconnect all
three roles under the new identifier. The redacted
[`evidence/newid-devices-ready.png`](evidence/newid-devices-ready.png) shows
their ready states, and [`evidence/newid-bridge.json`](evidence/newid-bridge.json)
records three connects and five subscriptions along with firmware wire-event
counts. [`evidence/newid-brightness.json`](evidence/newid-brightness.json)
records an actual G2 brightness request for level 80. These files contain no
tokens or private URLs. No physical display behavior was checked.

The tools screens now save notification preferences locally and can send
text, notes and a Quicklist through EvenHub. The preferences do not yet sync
to the device, and iOS does not provide access to other apps' notifications.
The assistant can use Apple Foundation Models or the original local inference
bridge at `127.0.0.1:17865`, or explicit deterministic sample data. Tools
translation and briefing also use the Rust sample-data functions. The mock
translation's five source vectors passed in Swift, and `Hello` translated to
`こんにちは` in the iOS simulator. Host-provider output and the other new tool
paths have not been individually exercised on the simulator.

The example also allows editing local notes and list items, selecting an Apple
Speech language and cancelling transcription. Diagnostics show and export only
an event summary. The whitelist screen stores up to 60 apps locally and
requests an EFS transfer when the right lens is ready; transfer acceptance and
the final whitelist implementation have not been validated in the iOS app.

The Swift host tests now exercise local note and Quicklist persistence across
store recreation, invalid input, 64-bit millisecond timestamps and migration
of the earlier seconds-based example data. They also cover four-line
Teleprompt preview pagination using source assertions. The example sends its
actual saved Teleprompt file list, but cannot yet present scripts or answer
page requests. Quicklist add requests a device update while connected; toggle
requests a full sync instead of the original single-item toggle. These UI and
firmware paths have not been retested on a device after the changes.

Bluetooth refresh reads the system authorization and adapter state through
CoreBluetooth; Swift tests exercise the state mapping, but a device refresh
was not run in this pass. Console clear removes the example's retained
protocol events, which is less than the original system and application logs.
Status can retry authentication on a ready G2 link. Devices can reconnect a failed link. The in-place retry has not been exercised through the iOS screen.

## Swift bridge and native app checks after the session changes

The current SDK build was installed as `dev.h82.evenrealities.example` on the
leased iOS 27.3 simulator. With a dedicated firmware-backed Renode host, the
three roles reached `ready`; bridge telemetry reported three connections and
five subscriptions, plus inbound and outbound G2 and R1 frames. The screenshot
[`evidence/current-sdk-ready.png`](evidence/current-sdk-ready.png) contains no
credentials or private URLs.

In that same session, the Teleprompt screen's demo presentation produced G2
service 6 input frames, and starting the Transcribe screen with entered text
produced service 10 input frames. The sanitized counts and limits are in
[`evidence/current-sdk-teleprompt.json`](evidence/current-sdk-teleprompt.json).
This establishes transmission, not a visible glasses display or complete app
behavior. The iOS `EvenRealitiesTestHarness`, using the separate test SDK,
queried the same session's firmware status and wire counts and advanced its
virtual time by 100 ms. No token, private URL or user text was saved as evidence.

The Swift fake-socket tests also cover invalid connection identifiers,
mismatched response commands, malformed notification values, duplicate
sequences, disconnect ordering, timeout and cancellation. The new R1 firmware
coordinator was tested with a fake transport and transfer, including early
buttonless disconnect and missing-characteristic fallback; a real firmware
transfer from Swift has not yet been run. The original bridge parser test is
not fully mapped to native client tests.

The simulator's offline pairing reached the UI state “G2 and R1 paired and
bound” with both devices ready; see
[`evidence/offline-pairing-complete.png`](evidence/offline-pairing-complete.png)
and [`evidence/offline-pairing.json`](evidence/offline-pairing.json). During
longer observation, G2 left firmware emitted repeated `controller_reset`
link-down events around 22.5 seconds of virtual time, followed by reconnects.
The initial pairing result therefore does not establish a stable session.
The screenshot and JSON contain neither credentials nor private URLs.

`EVEN_R1_FIRMWARE_TEST=1 EVEN_TEST_HOST="$PWD/target/debug/even-test-host" xcrun swift test --package-path apple --filter LiveR1FirmwareUpdaterTests`
passed in 179.271 seconds with the locally supplied signed R1 2.5.0.0005
firmware. The Swift coordinator entered buttonless DFU, reconnected to the
modeled Nordic bootloader, sent the 141-byte signed init and all 619,252
application bytes, and observed completion and reboot. The separately
sanitized [`evidence/r1-firmware-update.json`](evidence/r1-firmware-update.json)
records the model's validation, offset and CRC. The release does not contain
the vendor bootloader; its FE59 endpoint is modeled. This test does not
validate physical BLE. Two earlier attempts failed on a response deadline or
socket cancellation before the SDK response timer and final-write deadline
were corrected; one superseded run was intentionally terminated.

A later iOS simulator run saved a sample notification while offline, observed
SDK status `saved`, restored the entry after relaunch, and dismissed it locally.
The app does not access other applications' notifications. The Swift local
store tests cover the 12-entry limit, restoration, removal and corrupt-file
preservation; a successful firmware delivery for the sample remains to be
verified. The simulator also restored the emulator-only R1 ownership record
after relaunch. iOS and hardware ownership are stored separately.

The GoMore screen compiles against the shared Rust parser and observed-health
analysis. It keeps hardware and emulator RAW files separate, protects them at
rest, and exports only after the user selects a file destination. Its iOS
unit-test target builds, but those tests and the device export flow have not
been executed on this simulator. A supplied GoMore key is staged for Keychain
only after its matching R1 acknowledgement; a saved key can be reapplied when
the ring reports it is needed. Automatic key derivation is not implemented.
The Keychain path and reapplication have not yet been validated on a signed
iOS app or physical ring.

In a fresh Renode session, a simulator notification sample reached SDK state
`overlayPending` and then `overlay`; the bridge retained an EvenHub service
0xe0 input frame and a corresponding output frame. The sanitized
[`evidence/notification-overlay.json`](evidence/notification-overlay.json)
contains counts, with no message text, credentials, private URLs or raw bytes.
This confirms the observed protocol exchange, not rendered display pixels.

An earlier Swift package default test run reported 29 tests, including two
explicitly skipped firmware integration tests; the separate enabled Renode
runs described above passed. The ExampleData package reports 20 passing tests,
including notification storage and corruption handling. The independent
Swift consumer reports session scan/discovery and invalid G2/R1 firmware
rejection passed. `xcodebuild ... build-for-testing` builds the UI and GoMore
storage test targets. The new XCTest UI cases have not run because the leased
Simlock simulator is not exposed in `xcodebuild -showdestinations` on this
host. The observed iOS UI checks above used the bound device tool directly.
The shared GoMore observed-health export emits an empty `sleepNights` array,
matching the original observed-RAW path. RAW sleep frames are retained; the
original example's separate synthetic demonstration is exposed as explicitly
labelled generated data, distinct from the observed export. On the iOS
simulator, generating and expanding the demo displayed `synthetic: true`, seven
sleep nights and two sport sessions with an empty hardware RAW store. Saving a
different language pair updated both the local and SDK values while offline;
the default was restored afterward. File export and active translation remain
unverified on device.
For source parity, individual GoMore RAW TSV values outside signed 32-bit
range are dropped on reload, while the separate epoch-millisecond column
retains its 64-bit range. This includes the original post-2038 limitation for
individual second-based timestamp values.

The local data store now requests complete iOS file protection when writing
notes and quicklist data. A subsequent focused Swift run passed seven store
tests, including rollback of a quicklist toggle after a failed disk write.

Connection selection validates addresses and pairing codes through the shared
SDK, probes the bridge before switching, and attempts to store the selection in
iOS Keychain. A real Renode host probe accepted a valid token and rejected an
invalid one. On the unsigned simulator build, Keychain returned -34018; the app
then connected for the current session and explicitly reported that it could
not persist the selection. Signed-app persistence has not been verified.

A later host R1 transfer recheck failed after 230.191 seconds: the application
reached 619252 of 619252 bytes and then reported a transport timeout. This is
separate from the earlier passing transfer and requires further investigation.
A diagnostic rerun subsequently passed in 213.433 seconds; this does not
explain or eliminate the preceding intermittent timeout.
The new simulator build succeeded. Its install command timed out, but after the
device tool's advised runner preparation the app opened. Initial offline
pairing reported a G2 error; retrying G2 Right brought both lenses and R1 to
ready, but the offline binding remained incomplete. A first 50-second
virtual-time observation timed out at 180 wall seconds. A second observation
completed after 50,759 ms of virtual time with 14 G2 writes, 19 G2 responses,
no link-down events, and all three roles still ready. The sanitized counts are
in [`evidence/heartbeat-stability.json`](evidence/heartbeat-stability.json).
Longer-term stability and the initial pairing failure remain unverified.

The Swift GATT lifecycle suite passed 26 fake-socket tests including
OTA service/metadata capability, one ordered canonical OTA batch, per-frame MTU
validation, malformed clock responses, and malformed connection responses.
These are transport boundary tests, not evidence of a completed G2 firmware OTA.
Separate Swift host tests passed against the actual Renode R1 bridge for a
bootloader being rejected as a normal session and an unsubscribed buttonless
write returning ATT 0xFD. The former enters the bootloader through the same
test-only `send_wire` setup as the original test.


With the mobile9 bindings, `swift test --package-path apple` executed 49
tests: 47 passed, two were skipped, and none failed. The iOS simulator app
and test targets also built successfully. The server-message validator now runs
at the Swift WebSocket receive boundary. Fake bridge fixtures use the actual
GATT characteristic properties; malformed responses fail closed and stale or
malformed unsolicited notifications remain ignored.

The Swift host test `testFirmwareGattDeviceNameReadAndNotifyReadRejection`
passed against Renode G2 firmware using the same validator. A separate R1 host
test selected the pair ACK by characteristic, serial and subcommand, then
matched the entire 18-byte notification against the shared encoder, including
status, payload and CRCs. At that time, the Swift notification API did not expose the bridge
sequence, so that run did not verify its wire sequence. Earlier test
attempts failed: a wrong subcommand timed out; an unrelated unsolicited frame
was selected; and XCTest's asynchronous expectation path aborted in Swift
concurrency. The corrected polling-based test passed.

The app's key coordinator now correlates the SDK's monotonic attempt ID as
well as generation, module, command, subcommand and serial before saving a
key. Its host test passed a serial-wrap scenario with the same generation and
serial but distinct attempt IDs. Signed-device Keychain persistence and a live
key acknowledgment remain unverified.


An independent iOS simulator installation with the mobile9 server validator
connected to a fresh firmware bridge and showed G2 and R1 paired, ready and
linked. The sanitized bridge counts are in
[`evidence/mobile9-firmware-pairing.json`](evidence/mobile9-firmware-pairing.json).
The mobile10 simulator app/test build succeeded; its clock adapter uses the
time-zone offset at the same instant and eight hours earlier. The host Swift
unit test covers the New York daylight-saving transition on 2026-03-08.


A simulator Quicklist test exposed a row-button regression: tapping the item
also activated Delete. After applying independent borderless button behavior,
adding and completing the item left it visible; the completed state was still
visible after relaunch. The screenshot
[`evidence/quicklist-persisted.png`](evidence/quicklist-persisted.png) contains
only the example item and no bridge address, credential or private data. This
was a local offline test; it does not prove a firmware sync.


The firmware screen can explicitly request pinned vendor releases into an
app-private cache. The HTTPS adapter rejects redirects, unexpected status and
lengths, checks the stream length even without Content-Length, and supports
cancellation. The shared SDK verifies bytes before publishing the cache. Eight
macOS app-source tests passed: a local G2 fixture was imported and reloaded,
invalid data was rejected without a cache entry, and mocked network and
cancellation cases were checked. An initial test accidentally selected an
older G2 fixture and failed; the pinned 2.5.1.12 fixture passed after correcting
the test input. On iOS Simulator, requesting R1 2.5.0.0005 downloaded and
verified the vendor file, and a later request after reinstall/relaunch reported
a verified cache hit. No update was started. The screenshot
[`evidence/r1-firmware-cache.png`](evidence/r1-firmware-cache.png) contains no
credentials or private connection address.

The R1 updater cancellation fake-transport test passed while waiting for a
reply. The real Swift bridge test for a ring already in bootloader mode also
connected and disconnected G2 Left after the expected normal-ring service
error; the test entered the bootloader using the original test-only wire setup.


On a later Swift host integration run, three overlapping G2 settings requests
(brightness, silent mode and wear detection) reached their expected observed
firmware values, the settings queue drained, and no busy rejections occurred.
That run as a whole failed: its subsequent Even AI wake expectation timed out
after 30 seconds. These settings assertions are not a passing result for the
full integration test, and the wake failure remains open.

The Swift host test `testFirmwareLeftMicNotificationsRespectSubscriptionAtMtu23`
passed against dual Renode G2 firmware. It observed no left microphone
notifications in a 200 ms unsubscribed interval, requested MTU 23, subscribed,
received the full 205-byte notification, and matched its bytes to a left-lens
firmware `wire_out` event. That earlier run did not independently verify the bridge event
sequence; the later enhanced run below does. A separate Swift unit
test covers invalid MTU bounds and the write limit after changing MTU.

The standalone Swift firmware queue integration test passed after its settings
assertions were separated from the failing Even AI wake expectation. It
observed the three expected settings and an empty queue with no busy rejections
through the public client; individual raw ACK bytes were not compared in that
Swift test.


The async Swift `applySetting` API forwards task cancellation to its Rust
ticket. Two isolated tests covered the returned acknowledgement and cancellation
forwarding. A separate real firmware test awaited brightness, silent and wear
requests individually, checked their matching successful labels and observed
values, and passed in 54.374 seconds. Cancellation against real firmware was
not tested by that Swift run.


A later standalone Even AI wake test passed in 53.764 seconds after waiting
for the configuration transport effect to finish before injecting the wake.
That run omitted the settings operations that preceded the earlier timeout,
so it does not establish the cause of that failure.

With the mobile14 bindings, the Swift SDK's default test invocation executed 58
cases: 53 passed, five integration cases were skipped, and none failed. The
example app and its tests built for the iOS simulator. The example settings
rows now show the individual asynchronous acknowledgement and offer cancellation;
that new UI status has not yet been exercised against firmware on the device.


The enhanced left-microphone test later passed in 53.440 seconds with
notification sequence matched to the exact firmware event. It also checked
invalid subscriptions, invalid MTUs, unsupported write mode and oversized
writes; rejected writes generated no new wire input. Valid 20- and 21-byte
frames were produced by the shared codec and matched to the corresponding
firmware wire input at MTUs 23 and 247.

A subsequent combined settings-then-wake test also timed out even after the
configuration write was flushed. It had enabled silent mode immediately before
requesting voice wake; a follow-up with silent mode restored is needed to
identify whether that state caused the failure. The failed combined run is not
counted as a pass.


After adding bridge sequence access, the Swift real-firmware R1 pair test
passed again in 8.002 seconds. It matched the notification's sequence and
complete ACK bytes to the corresponding R1 `wire_out` event. The shared raw
characteristic preflight is also used by both Apple transport read paths; a
fake-bridge test verified that short, unknown and wrong-peer UUIDs do not
produce a read request, while a valid uppercase Device Name UUID is normalized
and read. Physical BLE read behavior has not been tested.


A fresh iOS/Renode run began paired and bound. After test control repeatedly
drove the same session through 50,000 ms of virtual time, the pairing summary
still reported both device groups ready and linked, while the live Status page
showed G2 Right authenticating and an emulator timeout; Left and R1 remained
ready. The paired/ready summary was therefore stale and the run is not a
stability pass. Evidence is in
[`evidence/paired-stability-disagreement.json`](evidence/paired-stability-disagreement.json)
and [`evidence/paired-stability-link-state.png`](evidence/paired-stability-link-state.png).
This driven-clock run does not by itself establish whether autonomous timing
would produce the same outcome.


The real Swift host R1 pair test later passed with the new diagnostics list
empty, and a separate wrong-token request produced `socket_error` against the
actual firmware bridge. The fake bridge test separately sends malformed JSON,
a malformed unrelated scan response and binary data, and checks exactly three
`malformed_message` diagnostics followed by a valid notification. A malformed
response matching an in-flight request still closes the Swift socket; this
fail-closed behavior differs from the source client's general ignore policy.

The mobile17 example loader uses the shared acquisition API. Its app-source
tests passed for two concurrent callers sharing one download when one cancels,
the last waiter cancelling native I/O, malformed firmware being rejected, and
a real local G2 fixture being validated and reloaded from the cache. Four
additional URL-loading tests cover HTTPS, redirects and byte limits.

The mobile21 Swift host adapter passed the original G2 raw-authentication
boundary against Renode in 15.972 seconds, including two response frames, wire
and sequence correlation, name reads and an empty diagnostics list. A second
live test sent G2 and R1 commands concurrently and verified their separate
connections, responses, wire sequences and G2 authentication state in 15.527
seconds. These tests do not validate physical BLE.

The app's startup policy evaluates environment and saved connection selection
before constructing its Bluetooth adapter. `ConnectionPolicyTests` exercises
normalization and locked invalid overrides; `ConnectionStartupTests` checks
that invalid and emulator selections do not call the hardware factory. The
simulator build succeeds, but an invalid build-time override has not yet been
exercised in the simulator UI.

A separate fresh mobile21 simulator session completed G2/R1 offline pairing
and binding. After 50,620 ms of autonomous emulator time, its UI still showed
both device groups ready and linked, and the firmware snapshot showed G2
authenticated. The measurement used `advance(0)` only to observe the clock;
it did not drive time. See
[`evidence/mobile21-pairing-autonomous.json`](evidence/mobile21-pairing-autonomous.json)
and [`evidence/mobile21-pairing-autonomous.png`](evidence/mobile21-pairing-autonomous.png).
The screenshot was inspected and contains no token, URL or personal data. This
result does not erase the earlier driven-clock failure or verify physical BLE.
The unsigned simulator app reported Keychain error -34018, so the connection
selection in that run was usable only for the current session.

The Swift host transport exercised three successive left-lens firmware
connections in 72.458 seconds. It checked microphone notifications against
Renode wire sequences, disconnection and replacement guards, and disposal of
scan and write operations. The test uses emulated GATT; physical Bluetooth
reconnection is not covered.

A mobile24 simulator run started G2 Right firmware installation on a fresh
`g2DualFirmware` + `g2OtaReboot` Renode host using the verified 2.5.1.12
bundle. It reached component 2 of 6, retried, and failed at component 1 offset
8,192 bytes with `write_timeout: G2 OTA write completion timed out`; no
installed version was confirmed. The sanitized command/event counts and
screenshot are in
[`evidence/mobile24-g2-ota-timeout.json`](evidence/mobile24-g2-ota-timeout.json)
and [`evidence/mobile24-g2-ota-timeout.png`](evidence/mobile24-g2-ota-timeout.png).
The screenshot contains no token, URL or personal data. The preceding
mobile23 attempt used a host without OTA enabled and correctly returned
`G2 OTA service unavailable`; it is a separate setup failure.

Teleprompt's preview previously appeared briefly and dismissed itself during
simulator testing. It now uses the app's navigation stack. On the iOS
simulator, a custom script was saved, restored after relaunch, and opened in a
stable preview with its text intact. The sanitized screenshot is
[`evidence/teleprompt-restored-preview.png`](evidence/teleprompt-restored-preview.png).
This offline check does not verify transfer to glasses.

The same simulator also saved a note, listed it as a second Teleprompt script,
and displayed that note's body in the preview independently of the custom
script. [`evidence/teleprompt-note-preview.png`](evidence/teleprompt-note-preview.png)
contains only the example text and no connection credentials or private URLs.

The firmware-enabled host reproduced the OTA failure in release Swift. Before
the SDK reported a write timeout, a `wait_clock` request timed out, closed the
shared socket, and caused the clock to fall back. The transport now allows a
bounded 300-second clock/END wait and 120-second OTA batch wait; ordinary
writes keep their shorter timeout. Fake transport tests cover slow replies,
true timeout and late replies. A subsequent release test reached `Block` with
no clock fallback or transport error but hit its then-600-second test limit;
it did not verify installation. Its next-run limit is 3,600 seconds. The SDK
now uses the acknowledged bridge clock for notification deadlines, with
separate tests for future and delayed peer timestamps.

The v29 host's explicit modeled-binding metadata was exercised through the
Swift client against Renode: offline pairing completed with both device groups
ready and linked in 47.502 seconds. Missing or invalid metadata remains
unsupported. This host test does not establish physical BLE compatibility.

The firmware screen now coordinates a synchronous reset request across both
firmware acquisitions, the R1 updater and the shared G2 owner. Native tests
cover cancellation ordering, stale job generations and immediately restarting
a verified G2 acquisition without accepting the old result. A live reset of
simultaneous G2 and R1 transfers has not yet been exercised. R1 `submitted`
means a GATT write completed; tests confirm that this alone never saves a key or
claims device acknowledgement.

Home now declares the 11 source shortcuts in three sections with stable
accessibility IDs. A native unit test checks the complete ID-to-destination
mapping; the XCUI navigation and Gear accessibility tests compile but have not
run on the leased simulator.

### Connection lock and session cache restoration (mobile32)

A build-specified connection now presents `connection-locked`; closing it opens Devices while the source selectors and emulator discovery stay hidden. `ConnectionScreenPolicyTests` passed both unlocked and locked/closed cases. `NativeFlowsUITests.testBuildLockedConnectionHidesSelectionAndCloseOpensDevices` was compiled but was not run because the previously assigned simulator lease expired. The coordinator's separate tests cover the locked-invalid factory path; this UI result is not evidence of device execution.

The Swift SDK test suite on mobile32 ran 107 tests with 7 skipped and no failures. `LocalFeatureStoreTests.testItemsCallbackOnlyPublishesCommittedChanges` passed, demonstrating that failed local writes do not publish an uncommitted list. On session creation or replacement the app restores committed notes and Quicklist items into that session, and subsequent successful Quicklist changes update its cache. Cache restoration itself is not a device synchronization.

`TransportTests.testRestoringQuicklistDoesNotSendDeviceCommands` also passed against mobile32: restoring items emitted no connection or write effects, and duplicate IDs were rejected without emitting effects. A later iOS rebuild overlapped a concurrent Bluetooth transport edit and failed to compile that in-progress file; the earlier mobile32 build succeeded. The final integrated build must be rerun after that edit is complete.

With mobile31, `GoMoreKeyCoordinatorTests` ran three focused tests against a mock session and secret store. Automatic setup is owned by the shared session; the app stores a manually entered key only when generation and shared confirmed attempt ID match, and does not re-store a restored key. These tests do not validate signed-app Keychain behavior. `TranscriptionControlsPolicyTests` ran two focused tests: the pause/resume/stop controls remain visible after stop confirmation, are enabled after a failed close while still active, and are disabled after a matching successful close. Firmware UI behavior for these changes remains unverified.

Connection switching retains the advertised instance name in the saved target and follows that instance's latest resolved endpoint until the address is edited. If an advertisement vanishes, the original picked address remains visible, but probing is blocked until rediscovery or a manual edit. The original allowed its saved URL fallback; this deliberate safeguard avoids sending a pairing code to an address that may have changed owners. Three draft policy tests and six isolated coordinator tests passed; the latter verify probing, persisted name and source, old-session cleanup, cancellation and failed persistence. iOS mounted connection-switch verification remains pending.

For the BLE inventory boundary, `TransportTests.testDiscoveredGattInventoryIsPublishedAndClearedOnDisconnect` and `testGattInventoryIsClearedOnUnexpectedTransportLoss` passed with a fake transport. The public client now exposes per-role service and characteristic UUIDs and removes them when the connection ends; the console renders those UUIDs without frame payloads. CoreBluetooth service discovery is covered separately by its transport tests, but this is not a physical-BLE or mounted UI result.

A release Swift G2 dedicated OTA run completed all six components and reboot phase in 1,490.662 seconds without device-clock fallback, but failed its version-confirmation assertion: the installation remained `accepted`. Investigation found the completed dedicated transfer released both lens sessions and the test had waited without reconnecting them. The client now exposes a shared post-transfer reconnection/readback operation used by both the example and the firmware integration test. It requires a fresh SDK-confirmed version and reports timeout, mismatch or missing-version failure visibly; it does not treat transfer acceptance as confirmation. A new complete firmware run is in progress; no confirmed result is claimed until that run ends.

The mobile33 Swift SDK suite ran 125 tests with 7 skipped and no failures before the later focused additions. `testSharedSettingsOptionsAndManualLanguageValidation` separately passed for Korean code 8, Never code 65365 and strict manual code boundaries; two pure draft tests cover incomplete fields, preservation of unknown device codes and clearing only acknowledged values. The updated units SwiftUI screen compiled for iOS; its mounted behavior and real device writes remain unverified. A focused test also confirms post-OTA verification refuses an unfinished transfer without opening a connection.

`TransportTests.testLeftSessionSubscribesControlThenRenderAndRoutesRawEvent` passed with a fake transport: the session subscribes to control and render in order, becomes ready, forwards a 205-byte render notification, and ignores a stale notification after disconnect. The transport-level CoreBluetooth fake test separately checks the two native subscription routes; this combined evidence is not a physical-BLE check.

Swift host BLE entry-point tests `testConnectWaitsForAdapterDeadlineWithoutCentralWork`, `testPendingReadyDisconnectBlocksRetryUntilTerminalThenReplacementWrites`, and `testWriteDeadlineCancelsNativePeerAndFencesNotifications` passed against fake CoreBluetooth delegates. They cover the adapter admission timeout without native work, a pending disconnect fencing a replacement until its terminal callback, and the native central cancellation and stale-notification fencing on an acknowledged-write timeout. These do not replace physical BLE validation.

For the R1 firmware profile boundary, `BluetoothEntryPointTests.testRingBootloaderInventoryRejectsAppProfileButSupportsFirmwareControl` passed with a fake CoreBluetooth bootloader inventory, including no automatic subscribe, missing buttonless characteristic, usable firmware control and rejection of the absent app notification. `TransportTests.testG2FirmwareInstallRejectsRingWithoutTransportEffects` passed against the pinned G2 bundle and actual shared SDK: targeting R1 fails before emitting any effect. The Swift transport exposes firmware discovery without separate buttonless/bootloader profile arguments; R1 entry fallback is handled by the shared state machine and native updater.
