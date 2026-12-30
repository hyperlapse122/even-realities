# Android verification

## Current results

These results are from 2026-12-30, on Pixel 9 Android 37 emulators driven from a Linux host. Every
run used the example app, the shared Rust session and the original firmware in Renode.

| Check | Result |
| --- | --- |
| All 154 original actions, [live.py](../tools/parity/live.py) | 154 passed. Each pass needs the user action, the bridge frames, the firmware reply and the emulator state to agree. The [evidence](../docs/migration/evidence/android-live.json) comes from several runs. An action that failed was fixed and run again, and a later failure would have removed an earlier pass. |
| Release APK, [release.py](../tools/parity/release.py) | Passed with complete evidence. The checker rejected a copy with one screenshot removed. |
| Two emulators at once, [parallel.py](../tools/parity/parallel.py) | Passed with four actions on each device. The full selection was run on one device only. |
| Instrumentation tests on a device | `ConsolePanelUiTest`, `FirmwarePanelUiTest`, `SpeechControlsUiTest`, `MockBindingsTest`, `RawHealthFilesTest` and `SecureGoMoreKeyStoreTest` passed, seven tests in all. |
| AI, microphone and device actions after the last microphone fix | All 29 passed again. Canceling offline pairing failed once in the filtered run, because the ring was already connected and pairing finished at once. It passed on its own, without a connected ring. |
| Kotlin firmware suite, `python3 tools/firmware_tests.py --logs NEW_FOLDER --suite kotlin` | 480 passed, none failed or skipped, in 4 min 33 s. It covers the SDK suite, the app suite in a desktop JVM and the mounted driver. An earlier run the same day failed one microphone capture test. The cause was not found, and four later runs passed. |
| Unit tests with Java 17, as in CI | The SDK and app suites passed without firmware. |

Physical Bluetooth is not covered. It is tracked in
[issue 1](https://github.com/hyperlapse122/even-realities/issues/1). AI, speech and health inference
use local demo providers in these runs, not a real external service.

To repeat the action matrix, follow [action validation](../docs/migration/action-validation.md).

## Earlier records

The entries below are older and describe development builds from the migration work. Where they say
that something is unverified or missing, the table above and the
[action ledger](parity/actions.tsv) give the current state.

On 2026-12-29, the Android app was installed and run on a Pixel 9 Android 37 emulator using the
T3 device driver. The user-visible note flow created a note and displayed it again after a full
app relaunch. The app then connected to the host's live Renode firmware bridge. Scanning returned
G2 right, G2 left, and R1. Connecting the three peers showed `READY` for each role. The host test
control reported `backend=renode`, `executes_firmware=true`, three connect commands and six
initial wire-in events. Selecting brightness 80 from the app produced an additional G2 control
write on characteristic `5401`. Its payload included the brightness field value `0x50`.
A later release-native-library run again reached READY for all three peers. Its control API
recorded five subscriptions. G2 right subscribed to control and file, G2 left to control and
render, and R1 to its notification characteristic. See `evidence/renode-three-peers.png` for the
three READY states. The screenshot contains no pairing credential. The test relay then dropped
the app's WebSocket. The bridge recorded three new connects, three MTU requests and five new
subscriptions, and all three roles returned to READY on the Android screen.

The independent Android consumer project was copied outside the checkout and built with version
0.2.0 from the local Maven repository. The AAR contained all four Android ABI native libraries.

The independent Kotlin/JVM consumer resolved the 0.2.0 host-testing artifact from the local Maven
repository and opened Renode without setting a native library path. The JAR bundled a universal
macOS dylib for both arm64 and x86_64. The test ran on arm64.

The Kotlin/JVM `EmulatorFixtureTest.hostSessionAndControlShareFirmware` passed against Renode
and the firmware cache. It opened a host fixture and queried the same live session through its
HTTP control endpoint. The test ran for 50.8 seconds. This does not cover Android instrumentation.

These checks do not prove the complete native app migration. Many original app actions, including
glasses delivery for locally saved notes and Quicklist items, are still unavailable. The Android
instrumentation test requires an active host bridge and was built but not yet run on the device.

The debug-only TestControlActivity used the separately packaged Android test-control client to
query the host firmware status. It reported a live Renode backend on the device. A subsequent
wear injection was accepted, but the snapshot reported `wear=null` both before and after.
That attempt does not establish a wear-state transition.

The Android test-control client also sent `advance` for 100 ms to the same host session and read
snapshots on both sides. The screen reported device time increasing from 295180 ms to 295360 ms
and 69 recorded bridge commands. The extra elapsed time includes the bridge's own clock. The
client checked that the command response reported `advanced_ms=100` and that the next snapshot
was at or beyond the returned device time. A separate R1 `set_steps` injection was accepted, but
its firmware-action count did not increase in that attempt. That sensor outcome remains unverified.

The complete 154-action inventory is [parity/actions.tsv](parity/actions.tsv). It records which
actions were exercised on the Android emulator, wired without end-to-end evidence, or missing.

On 2026-12-29 the `dev.h82.evenrealities.example` application ID was installed on the Pixel 9
with the h82-generated Kotlin bindings and current four-ABI SDK build. The Talk screen displayed
an actual Rust UniFFI local mock response to `weather`; [the screenshot](evidence/h82-mock-ai.png)
contains no token or personal information. A fresh host Renode session then discovered all three
roles and all reached READY. Its bridge control reported exactly three connects, three MTU
requests and five subscriptions. Selecting brightness 80 produced this G2 right control write:
`aa21050c01010920080110051a040a0210508f4e`; firmware responded on 5402 with
`aa12a40c01010900080110051a040a0210508f4e`. This is a different app ID from the earlier
three-peer screenshot and revalidates the firmware path under the new ID.

The new Maven group `dev.h82.evenrealities` was published locally. A separate copy of the Android
consumer outside the checkout resolved `evenrealities:0.2.0` and built. The separate Kotlin/JVM
consumer resolved `evenrealitieshosttesting:0.2.0` and opened the real Renode firmware without a
native library path. A consumer instrumentation source imports the separate `evenrealitiestesting`
artifact and verifies empty method rejection; its APK builds, but that test has not been run.

`./android/gradlew -p android :app:testDebugUnitTest` passed the local productivity and inference
client tests without real third-party tokens. `parity/test-mapping.tsv` links individual assertions
to their source tests and identifies partial coverage. The Android binding instrumentation tests
were compiled but not executed. The host bridge returns a complete answer rather than a token
stream; the UI exposes cancellation and explicitly labels this limit. Android notification capture,
listener state, local preferences and a sample EvenHub page are available. The original
file-based notification delivery, notification-control and whitelist-check commands, and dismissal
on the glasses remain unfinished. Whitelist EFS transfer was subsequently exercised as described
below.

The Android `dev.h82.evenrealities.example` whitelist panel was exercised on Pixel 9 with the G2
right Renode firmware READY. Sending the six default apps, adding `dev.h82.sample` with its name
left blank, and resetting the list each produced a complete firmware EFS reply sequence on 7402:
`c4 00 00`, `c5 01 00`, `c4 02 00`. The GATT write stream contained
`user/notify_whitelist.json`, the sample ID, and the default
`dev.h82.evenrealities.example` ID. The UI displayed the added entry and removed it on reset.
The app updates and persists its local list before requesting EFS transfer when the right lens is
ready. Original notification-control and whitelist-check commands are not part of this upload;
errors or an EFS busy state require the user to retry. This test does not establish physical BLE
behavior.

The storage screen can request EFS transfer of a user-selected file (up to 1 MiB) to a chosen
ASCII path and file type. Kotlin JVM tests cover size, input bytes and path/type validation. The
system file picker and arbitrary file upload have not been exercised on the emulator. The
Quicklist screen saves changes locally and requests add or full-list sync when connected; its
toggle uses a full sync instead of the original item command. The audio reset control recreates
the decoder and output stream but does not implement the original retained PCM ring. These
additional UI paths have not been tested with device audio or firmware.

Bluetooth refresh now reads native adapter and permission state; the related JVM test covers the
permission/adapter state mapping. A failed or idle remembered G2 right link can be retried through
the SDK reconnect operation. A ready link uses the in-place authentication command. The console records a bounded list of redacted receive-event metadata and can clear that
list. The JVM test checks its 200-event bound. These three UI operations were not exercised on a
device in this pass, and the console does not yet cover the original app's full transmit and
system logs.

The separately copied Android consumer's instrumentation source now constructs
`R1FirmwareTransfer` with invalid bytes and expects `SdkException.InvalidInput`. The published AAR
and consumer test APK compiled successfully; the test was not executed on an emulator.

A later device-independent pass added Kotlin tests for PCM retention, microphone startup/stop
races, Even AI request/state handling, and SDK packet decoding. The app now exposes Even AI
control and local history, bounded phone and glasses PCM, and VAD-based host transcription.
The emulator GATT adapter tests cover stale socket traffic, delayed connect cleanup, metadata
validation, timeout, subscriptions, and write callbacks. A JVM test drives the real Rust session
through fake GATT operations and checks serialization and stale generations. These are not
Android Emulator UI, real audio, or live firmware tests. G2 OTA selection and EvenHub image
controls also compile; their Android UI and end-to-end transfers have not yet been verified.

The Android R1 firmware adapter uses the shared Rust entry coordinator and transfer state machine,
with user-selected discovered ring and pinned, locally supplied init/application files. JVM tests
exercise missing versus unknown buttonless characteristics, early disconnect, cancellation, and
a fake transfer through fake GATT; they do not validate a real DFU transfer or physical ring.
The bridge client additionally checks response command and connection, write/subscribe results,
MTU ranges, and notification peer, length and selected metadata. This remains a partial port of
the original comprehensive bridge parser guards, not a full equivalence claim.

On a fresh Pixel 9 Android 37 lease, the debug-only `TestControlActivity` exercised the Android
`EmulatorControl` and shared SDK against one dedicated Renode host: firmware backend, 100 ms
advance and increased snapshot time, three READY roles, and bridge connect records all passed.
The Transcribe screen queued a sample transcript and service 10 writes were recorded by the host;
no service 10 firmware reply was seen in the inspected window. The debug check is not a JUnit
instrumentation result. Sanitized details are in `evidence/2026-12-29-shared-session.txt`.

An unrestricted Gradle connected-test invocation also selected an attached SM-A366N unexpectedly.
Its UTP log shows the example and test APK install configuration, one instrumentation attempt,
and uninstall attempts for both packages. The attempt timed out connecting to 10.0.2.2 before
firmware or BLE validation; existing installation and uninstall success could not be established.
It was stopped and is not counted as a pass. A subsequent explicit local adb invocation targeting
the Pixel lease could not find that remote Simlock serial; no further physical-device access was
made. The Pixel debug UI check above used the device-bound T3 driver.

A fresh Renode fixture resolved the earlier offline-pairing retry. On Pixel 9, the updated Android
app automatically discovered and authenticated G2 right, G2 left and R1, then showed `G2 and R1
paired and bound` with all three links READY. The emulator does not provide OS bonding and the UI
correctly showed `bonded: false`. Host wire event 2938 recorded the R1 bind request and event 2942
recorded its firmware acknowledgment. The previous attempt against a long-used fixture failed at
G2 time synchronization and remains a failed attempt. `evidence/offline-pairing-renode.png`
contains only model device names and no credentials.

The Android example's explicitly started localhost ADB BLE bridge was exercised on the Pixel 9
against the same Renode SDK session. A debug-only socket client checked `ping`, the shared G2
connection, and `send` after the native GATT completion callback. Host event 3541 recorded
`aa21110801018020080e10116a00ef47` to G2 right; firmware event 3544 returned
`aa12860801018000080e10116a00ef47`. After Stop, a second local socket connection was refused.
The UI path is exercised; the privileged ADB broadcast start/stop path and the full original
request/error matrix are not yet verified on Android. The screenshot
`evidence/local-bridge-renode.png` contains no credentials or personal information.

After the successful modeled R1 bind, a full app relaunch and emulator-session recreation showed
`Remembered ring: EVEN R1_000101` and `Ring and glasses linked` before reconnecting. The note
`Migration note sample` also persisted across that relaunch. The note draft/list requests produced
service 0x12 writes and firmware responses (events 3393, 3395, 3415, 3417 and 3410, 3430, 3439).
These checks do not establish real-device persistence or complete note workflow parity.

On a fresh Pixel 9/Renode session, sending the sample notification saved it locally and the SDK
reported `overlay`. G2 right wire-in event 3122 carried the EvenHub notification page and firmware
wire-out event 3125 acknowledged it. This is the emulator overlay fallback; physical-device EFS
notification delivery and OS notification-listener forwarding have not been verified. Dismiss
removed the local record; a subsequent sample survived a full app relaunch, and Clear removed the
restored local record while no SDK session was active. Those local checks do not establish an
on-device notification dismissal or clear command. `evidence/notification-renode.png` contains
only the default sample text and a generated identifier.

With the Pixel connected to Renode R1, the health panel recorded three module 2/3 frames and
reported `RAW 0 of 3 applied`; no simulated heart-rate measurement was inferred. The Android
system document picker saved RAW TSV and ready JSON to Downloads, and the app reported success.
The picker listed the RAW file as 215 bytes; neither exported file was independently read back.
The clear confirmation reduced the displayed stored count to zero. Kotlin `GoMoreNativeTest`
separately exercises Rust RAW round-trip, observed analysis, JSON serialization and clear. An
R1 heart-rate request was transmitted (event 6837), but a measurement response was not observed.

On the same Pixel/Renode session, Console initially showed several redacted R1 protocol
entries. Selecting **Clear logs** removed them and displayed `No events recorded.`; the button
became disabled. A subsequent **Read ring configuration** displayed `Request queued. Await
device events or errors.` and two later R1 events appeared, but those events were not correlated
with the request, so configuration read completion remains unverified. This console contains
redacted metadata only, whereas the source console also showed richer TX and system logs.
A repeat of **Read ring configuration**, delimited by a fresh emulator event sequence,
produced R1 request/firmware-response pairs at 6969/6972 and 6973/6976. The view still
reported only queued and did not present decoded configuration, so full source behavior
remains partial; the wire exchange establishes only the individual action's execution.

A subsequent Console **G2 Send Heartbeat Now** tap produced no observed tx/rx emulator
wire event after the immediately preceding event-sequence marker. The action is not counted
as verified by this attempt; its connection state and result require further investigation.
After navigation, the UI reported `detail=G2 is not ready`, explaining the absent heartbeat
write in that attempt. The expected failure was visible; a ready-G2 repeat is still needed.
During a subsequent reconnect, the left lens reached READY; the right lens moved through
AUTHENTICATING to CONFIGURING but READY was not observed within the 15-second polling window.
The assigned bound device command then became unavailable, so the final state and cause were
not observed. The three-device READY result documented earlier was from a separate run.

Teleprompt now preserves an editable title with the script and exposes Start, Pause, Resume
and Stop; Translate persists the audio choice and dispatches the language-pair action. These
new UI paths depend on the upcoming shared SDK implementation and have not been exercised on
the Android emulator. Their presence must not be interpreted as firmware confirmation.

Notification capture now excludes the source system package set and the running app's package.
When the Do Not Disturb preference is enabled, sending checks Android's interruption filter;
a blocked sample remains stored locally with an explanatory message. Pure policy test vectors
have been added but are not yet run, and actual Android notification-listener behavior remains
unverified.
The targeted Teleprompt, Quicklist and notification JVM test command with Gradle offline and
one worker produced no output or progress for roughly a minute under host contention and was
interrupted (exit 130). The newly added Teleprompt and notification cases remain unexecuted.
Notification policy has since been moved to the shared Rust SDK. Android now supplies native
listener events and the OS interruption filter; it no longer applies its own package/DND policy
or directly forwards those events. This latest integration has not yet been built or exercised.

After the updated UniFFI generation, `:app:assembleDebug`, `:app:assembleDebugAndroidTest`,
`:app:testDebugUnitTest` and `:sdk:testDebugUnitTest` passed with Gradle offline and two workers.
This includes Teleprompt file-list, Quicklist payload, notification record, wait_clock malformed
response, fake-socket OTA batching/MTU and metadata tests, and synthetic GoMore JSON tests.
The OTA and R1 error cases use fake WebSocket responses, not the firmware emulator. The added
host-fixture lifecycle test has not run yet; neither Android instrumentation nor current Pixel
integration is implied by the APK build.

On the second Pixel lease with the updated Android build, modeled offline pairing reached READY
for G2 right, G2 left and R1. A sample notification and initial Quicklist add were rejected while
another G2 request was pending; both local entries remained visible. After advancing the same
Renode session by 12 seconds, toggling the Quicklist item sent G2 request sequence 3257 and got
firmware response sequence 3260. This verifies the individual toggle exchange, not every list
workflow. The initial pending-request failure remains an observed failure.
On the same resumed firmware session, Translate **Start** sent G2 request 3345 and the firmware
responded at 3350; the following exchange was 3351/3358. Pause, resume, stop, audio and provider
behavior were not verified by this attempt.
Translate Pause, Resume and Stop were then exercised on the same Pixel session: respective G2
request/firmware-response pairs were 4273/4279, 5670/5675 and 5677/5682. These establish
control exchanges, not translated text, speech capture or full provider integration.

With mobile3 installed over the prior APK, the saved sample notification and remembered ring
were restored. After reconnecting G2 right to the same Renode fixture, the observed initial
host-to-firmware frames contained authentication, time and device-info requests, with no service
4 notification-settings request before the next user action. Sending a new sample then showed
`overlayPending` followed by `overlay`. The bridge recorded request/firmware-response 5829/5832,
subsequent requests 5833 and 5835 and firmware responses 6063 and 6064. This verifies the
modeled overlay path and restoration; an OS listener event and real BLE remain unverified.
The preceding mobile3 JVM run initially failed three fake R1 tests because the fake lacked
`drainNotices`; after adding that fake implementation, the same grouped build and tests passed.
After the mobile3 APK replacement and process relaunch, both previously created Quicklist items
were present with their last unchecked state. This confirms local persistence of that sample;
it does not establish synchronization of the earlier unacknowledged add request.
On mobile3, Teleprompt accepted and saved an editable `Practice` title and sample body. Present
sent start/page requests 7269/7271 with firmware responses 7279/7280; a firmware page request at
7291 was followed by the app page response at 7292. Multiple pages, note selection and recovery
remain unverified. The new RAW file cleanup and export readiness changes and their Android
instrumentation test have not yet been built or run.

The mobile7 Android build uses one app-owned shared Rust `AppStorage` for GoMore frames and
internal exports, and its JVM temporary-directory test verifies source-isolated reload/clear and
preservation of ready JSON and a separate simulated shared copy. The Android instrumentation
version is built but not run. This supersedes the earlier Android AtomicFile-specific design.
Connection selection now uses the shared target parser and authenticated probe; a fake socket
JVM test covers probe acceptance, rejection and cancellation. Android DNS-SD and encrypted
credential storage have not been exercised on a device. Manual GoMore keys are encrypted with
Android Keystore and retained only after a matching successful R1 action status; the JVM ACK
fence test passed, but Keystore instrumentation and real firmware ACK have not been run.

GATT JVM fake-socket tests pass for bounded queued reads/writes, non-readable characteristics,
terminal close, malformed clock responses, delayed connection cleanup, sanitized socket failures,
clock fallback and deferred socket-failure settlement. These do not replace device transport
and full reconnection validation. The transport error callback and follow-up close are merged
when both arrive before the scheduled settlement; OkHttp normally delivers one terminal callback,
so a later stale callback is ignored and cannot amend an already published error.

Mobile9 validation: `:app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest`
passed (58 JVM app tests; the instrumentation APK was built, not run). The stricter shared
server-message validator now runs at the Android WebSocket boundary. `SourceGattContractTest`
passed all 17 JVM fake-socket tests with complete server-shaped connect and service fixtures,
including malformed allocation cleanup. The first full SDK test run failed because many older
`EmulatorGattTransportTest` fixtures use abbreviated IDs and incomplete messages; their previous
mobile7 passes do not establish compatibility with the new validator. Fixture migration and the
full SDK rerun remain outstanding. No mobile9 device or real BLE test was performed.

Mobile10 replaces the transitional result above: `:app:assembleDebug :app:assembleDebugAndroidTest
:app:testDebugUnitTest :sdk:testDebugUnitTest` passed (`/tmp/even-android-validation/mobile10.log`):
58 app and 68 SDK JVM tests. Both SDK transport test suites use the shared server-message
validator; fixture messages have full peer, generation and service shapes. The New York
2026-03-08 DST test verifies current -240 minutes and the -300-minute offset eight hours earlier.
R1 firmware fake-profile tests distinguish missing FE59 service, missing buttonless characteristic,
and unknown discovery; the actual Android BLE OS profile has not been tested with hardware.
No mobile10 device or instrumentation execution was performed.

The subsequent mobile10 build (`/tmp/even-android-validation/mobile10-appchanges.log`) passed
63 app and 68 SDK JVM tests and built both APKs. The firmware file reader tests cover exact-size,
short/long file, I/O failure and cooperative cancellation between reads. Cancellation cannot
interrupt an OS stream read already blocked in the provider. `HealthClearFenceTest` covers the
generation decision for frames captured before and after a clear; it does not reproduce the full
OS asynchronous read/append schedule. No additional device or instrumentation run was made.

Latest mobile10 verification (`/tmp/even-android-validation/mobile10-status.log`) passed 66 app
and 69 SDK JVM tests and built both APKs. The health disconnect presenter distinguishes a failed
operation from an ordinary cancellation. Deterministic coroutine tests exercise queued-frame fence
ordering, but do not replace an OS storage integration test. Malformed late GATT connects release
only a syntactically valid allocation for the requested peer. Firmware selection, Android document
picker, cancellation and transfer UI still require device execution.

Mobile13 built the app and Android test APK, and the targeted firmware/cache/download tests plus
all 74 SDK JVM tests passed (`/tmp/even-android-validation/mobile13-targeted.log`). The 16 targeted
app tests use temporary caches and fake HTTP responses; they do not contact the firmware CDN or
exercise UI on a device. `performAction` and `submitAction` enqueue settings actions, and expose
batch settlement through `deviceSettings`; per-request ACK futures are not exposed. The separate
full app run (`/tmp/even-android-validation/mobile13-all.log`) failed 9 `LocalBridgeTest` cases
while that module was being changed, so it must not be reported as passing without a rerun.

After the LocalBridge changes were completed, the full mobile13 Android build and JVM suite passed
(`/tmp/even-android-validation/mobile13-rerun.log`): 80 app tests, 74 SDK tests, and both APKs
built. This supersedes the earlier full app failure; Android instrumentation remains unexecuted.

Android unbond now waits for the selected device's `BOND_NONE` OS state before reporting success,
with a 25-second timeout and cleanup on close. The original native module reported the immediate
`removeBond()` return value; this deliberately strengthens completion reporting. Its actual Android
broadcast/permission behavior has not been executed on a physical device or emulator.

Mobile14 full Android validation passed (`/tmp/even-android-validation/mobile14-all.log`):
80 app and 77 SDK JVM tests, plus debug application and instrumentation APK builds. The new
`applySetting` tests exercise acknowledgement delivery, coroutine cancellation and ticket cleanup
with fake tickets; a Kotlin wrapper-to-Renode multi-setting test and device execution remain open.

The explicitly configured JVM `SettingsRenodeIntegrationTest` passed on a dedicated live Renode
host (`/tmp/even-android-validation/mobile14-renode.log`). After G2 right became READY, three
concurrent Kotlin `applySetting` calls each returned a successful firmware acknowledgement for
brightness 81, silent mode on and wear detection off; the readback matched and pending became false.
No Android device, concurrent R1 operation, or separate wire capture was included. Ordinary JVM
runs without a private fixture skip this integration test, and must not count that skip as a pass.

Final ordinary mobile14 Gradle run (`/tmp/even-android-validation/mobile14-final.log`) built both
APKs and passed all 80 app tests and 77 SDK tests. The separately documented live Renode test was
skipped in this ordinary run because its private fixture was absent; it was executed and passed in
`mobile14-renode.log`. No Android instrumentation test was executed in either run.

A second explicit live Renode JVM run (`/tmp/even-android-validation/mobile14-three-peer.log`)
connected both G2 lenses and R1 to READY, submitted G2 brightness and R1 time synchronization
concurrently, observed the G2 acknowledgement and R1 received data, and waited for all links to
return READY with R1 timeSynced. It did not decode the R1 frame or exercise reconnection. The
private fixture was shut down; no Android device was used.

The two explicit Renode integration methods each passed separately. A future ordinary SDK JVM
run without fixture credentials will skip both methods; only separately executed tests count as
passes. The GATT late-connect cleanup regression in `/tmp/even-android-validation/mobile14-tombstone2.log`
checks that an unrelated or mismatched response cannot consume the cleanup record.

Mobile16 Android validation (`/tmp/even-android-validation/mobile16-all.log`) built both APKs,
passed 80 app and 79 SDK JVM tests, and skipped the two fixture-dependent integration methods in
the ordinary run. Each of those methods passed separately against a dedicated Renode host as
documented above. Invalid, abbreviated and wrong-role UUIDs are rejected before raw I/O without
failing the link. These tests do not exercise physical BLE or Android instrumentation.

Mobile17 shared firmware acquisition tests (`/tmp/even-android-validation/mobile17-firmware3.log`)
passed for two callers sharing one download, cancellation of one versus the final waiter, corrupt
source rejection without cache publication, and timeout propagation. Explicit opt-in tests fetched
the pinned official G2 2.5.1.12 and both R1 2.5.1.0007 / 2.5.0.0005 sources over HTTPS, verified
their Rust cache imports and rereads (`mobile17-official-source.log` and
`mobile17-official-r1.log`); private temporary firmware files were deleted. These are JVM tests,
not Android-device downloads or firmware installation. Diagnostics and capability fake-bridge
regressions passed in `mobile17-diagnostics3.log` and `mobile18-capabilities4.log`; local bridge
summary streaming passed in `mobile18-capabilities3.log`.

Mobile19 native loader tests (`/tmp/even-android-validation/mobile19-firmware.log`) verified typed
HTTP 404/429 and redirect handling, larger/truncated source classification, offline miss, shared
waiter cancellation and timeout. The opt-in real G2 source test (`mobile19-official-repair.log`)
corrupted a private cache copy, observed an offline verification error, repaired it online and
verified offline reread. No Android device or firmware installation was involved.

Mobile19 full Android build (`/tmp/even-android-validation/mobile19-all.log`) built both APKs;
86 app JVM tests and 83 SDK JVM tests passed. Four opt-in integration methods were skipped in
this ordinary run: two official-source and two Renode methods, each separately executed and passed
as recorded above. Android instrumentation and physical BLE were not executed.

Mobile21 `mobile21-handles4.log` covers fake bridge connection handles across generations 1/2/3,
explicit disconnect, replacement, shutdown, pending-operation settlement and no stale write.
It does not provide the original 205-byte firmware microphone/event-cursor verification. Android
GATT status 5/15 pairing guidance was tested against a fake platform (`mobile21-ble-handles.log`),
not a physical BLE controller.

Mobile22 full Android build (`/tmp/even-android-validation/mobile22-all.log`) built the app and
instrumentation APKs and passed 92 app and 110 SDK JVM tests. The ordinary run skipped two
official-source, two live Renode, and two pinned-bundle dedicated-install tests; those six tests
were run separately as described above and in `mobile22-dedicated.log`. Instrumentation was built
but not run. The dedicated-install fake transport tests cover the release barrier, cancellation,
and release failure; `mobile22-g2-profile.log` covers a G2 firmware-profile connection and MTU
negotiation through a fake Android GATT platform. Neither proves a physical firmware installation.

The local bridge traffic regression in `mobile22-redaction.log` checks redaction for G2 auth
requests, R1 pairing requests and replies, and malformed or microphone data. The session snapshot
and metadata-log test checks that a bridge token is absent; SDK metadata logs do not retain packet
hex. These are JVM tests and do not constitute on-device logging verification.

Mobile23 `mobile23-queue-ui2.log` passed the emulator transport JVM suite and built the Android
instrumentation APK. `mobile23-queue-fifo.log` separately verified ordered completion of 31
queued writes across two handles, cancellation, recovery after the queue drains, the 33-operation
bound, and rejection of a 21-byte write at MTU 23 using a fake bridge. The direct-handle FIFO is
separate from the companion session queue. The added firmware panel UI and firmware-backed bridge
instrumentation tests were compiled only; no Android device was accessed and neither was executed.

Mobile24 targeted JVM checks (`mobile24-speech.log`, `mobile24-app-final.log`) passed host speech
and summary provider behavior, explicit demo after provider failure, retry and cancellation. The
Android implementation now requests a four-second G2 capture through the shared SDK, consumes
completed PCM once, calls the opted-in host ASR and conversation summarizer, and queues the
resulting SDK action. Those integration steps have not been exercised together against a real
firmware fixture or Android device. System speech recognition is a separate, labeled phone-mic
alternative. The speech, firmware, console and bridge instrumentation scenarios were compiled,
not run. Session generation admission and redacted diagnostic filtering passed SDK JVM tests
(`mobile24-sessions.log`); its app task initially failed due to a concurrent Gradle output race,
then passed in the separate `mobile24-app-final.log` run.

`mobile24-capture-lifecycle.log` additionally verifies capture readiness, one-time PCM retrieval,
cleanup on cancellation, and no cancellation of an existing owner when start fails, using an
injected capture API. It also verifies that host summarization receives the recognized transcript.
This does not test the Android OS microphone or a live G2 audio stream.

Mobile27 `mobile27-raw-cancel.log` and `mobile27-inflight-cancel.log` cover generation-bound
confirmed raw writes in the JVM fake transport. A stale generation creates no wire write; a
cancelled queued write is removed without failing the link; a cancelled write already submitted
holds the queue until its callback. Subsequent writes succeed. The matching common raw-effect
mark/cancel API was used; no unsubmitted effect is reported as a successful write. The two pinned
firmware fixture tests in that filtered SDK run were skipped and were previously run separately.

Mobile30 `mobile30-session-firmware.log` passed 66 selected SDK JVM tests with four private
firmware fixture tests skipped and built the Android instrumentation APK. The session fake GATT
checks reads and MTU requests in FIFO order with writes, negotiated MTU publication, and a service
inventory; it is not an Android Bluetooth framework or physical-device result. The bridge reports
modeled ring binding as available only after explicit Boolean true in verified Renode metadata;
missing, false and non-Boolean values remain unavailable. `mobile29-active-reset.log` separately
passed the G2 active-reset test with a real pinned bundle and fake GATT. The R1 updater tests cover
reset of failed state, retiring the old job without joining or overwriting its successor, and
cancellation during release; `mobile29-r1-disconnect3.log` separately used pinned R1 files and
fake GATT to check ordinary session disconnect versus explicit cancellation. These tests do not
prove physical firmware installation or a full on-device reset flow.

An opt-in host-only mounted speech test ran successfully in an independent Gradle snapshot and
private Renode fixture (`/var/folders/g_/v0_2rlfs4fv_r4h0vhw0brvw0000gp/T/even-mounted-speech-hs4y316k/mounted.log`):
the real Robolectric Activity connected both G2 firmware lenses, received a 6402 microphone
notification and decoded PCM, posted PCM to an explicitly configured MockWebServer ASR, and
showed that the transcription request was queued. One test passed with no skip. It did not use
an Android Emulator, a real ASR provider, or verify a final transcription acknowledgement.

To reproduce the host-only mounted speech check, start a private `target/release/even-test-host`
with `--seed 11 --port 0 --pump-ms 10`. Its startup JSON contains credentials: keep it private.
Set `EVEN_EMULATOR_WS_URL` and `EVEN_EMULATOR_TOKEN` from `url` and `token`, and set
`EVEN_TEST_PRIVATE_CONTROL_URL` and `EVEN_TEST_PRIVATE_CONTROL_TOKEN` from `controlUrl` and
`controlToken`. In an isolated copy of `android/`, the workspace `Cargo.toml`, and
`target/dist/android/`, run:

```sh
./gradlew --offline --max-workers=2 :app:testDebugUnitTest --tests '*MountedGlassesSpeechTest'
```

The test uses Robolectric API 34 and a local MockWebServer, injects test PCM through that host's
control API, and does not require or access an Android device. Stop only the host process started
for this test. Without the four environment values the test is skipped.

An isolated JVM build of the phone microphone changes passed seven injected-recorder tests and
eight host-inference tests, with no skips (`/var/folders/g_/v0_2rlfs4fv_r4h0vhw0brvw0000gp/T/even-phone-mic-4e9fnld9/phone-mic.log`).
It covers stopped PCM to mock ASR/answer, phone/glasses separation, typed injected failures,
duplicate starts, cancellation during pending start, and close/restart behavior. The unrelated
`AndroidBleFrameworkTest.kt`, then under active edit, was excluded only from that private snapshot.
The source-test mapping and the unverified Android permission, interruption and real recorder
boundaries are in `docs/migration/evidence/android-phone-mic.tsv`.

The final isolated phone-microphone snapshot passed eight recorder tests and eight host-provider
tests with no skips (`/var/folders/g_/v0_2rlfs4fv_r4h0vhw0brvw0000gp/T/even-phone-mic-yotdg7dc/phone-mic.log`).
It additionally covers cancellation during recorder construction: a recorder returned after stop
is released without ever being started. The same unrelated in-progress BLE test was omitted from
this private snapshot; Android permission dialogs and physical audio remain untested.

The mobile33 G2 recovery client and example UI were compiled in an isolated Gradle snapshot.
Three recovery policy tests and the public API's no-accepted-installation guard passed without
skips, and the instrumentation APK was built
(`/var/folders/g_/v0_2rlfs4fv_r4h0vhw0brvw0000gp/T/even-g2-recovery-s66u26ns/recovery.log`).
The tests use fake callbacks for reconnect/readback sequencing and preserve every Rust result
status; no complete OTA-to-reconnect-to-version-readback was executed. The SDK only offers this
recovery when the original left and authenticated right peers were both READY at installation
start. Accepted or failed/unavailable readback is not counted as confirmed.

An isolated mobile33 JVM run passed all 36 `AndroidBleGattTransportTest` cases
(`/var/folders/g_/v0_2rlfs4fv_r4h0vhw0brvw0000gp/T/even-ble-session-iy3n8l7i/recovery.log`).
The added tests combine the real Rust session and Android GATT adapter with an injected fake
platform: 33 queued writes preserve order and both write modes, the next write is rejected,
a write timeout settles active and queued writes with `write_timeout` and fences stale control and
render notifications, and automatic subscription failures fail the session. No Android framework,
Emulator, or physical Bluetooth device was exercised. The queue overflow error remains
`queue_overflow`, without the source's `write_backpressure` retryable field.
