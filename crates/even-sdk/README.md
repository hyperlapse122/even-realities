# EvenRealities SDK status

EvenRealities is an independent, unofficial SDK for Even Realities G2 glasses and the R1 ring. It is not affiliated with the manufacturer. This crate exposes a Rust session and supporting codecs through UniFFI. Native applications supply the BLE or WebSocket transport.

## Transport contract

Create `CompanionSession`, set the device clock and offset with `set_clock`, then call `start_scan`. Execute every effect returned by `drain_effects`. Report discoveries and transport results back to the session using the same role and generation carried by the effect. For write completion, use `report_effect_result` with the effect ID and generation; the older `report_write_result` remains available but cannot drive file uploads. Call `tick` periodically with Unix epoch milliseconds to run response timeouts. A successful `perform_action` means that an operation was queued. A subsequent event, snapshot or error is needed to establish the device outcome.

After G2 control notifications are subscribed, the session asks for the right lens file characteristic or the left lens microphone characteristic. Report each subscription separately. A missing right file characteristic is tolerated. When the right lens subscriptions complete, the session sends G2 authentication, role selection, clock sync and settings requests. When the R1 subscription completes, the session sends pair authentication and clock sync. Report received notifications through `receive_notification` and consume `drain_events` for decoded G2 payloads, raw R1 frames and raw G2 microphone packets.

Android hardware transports can call `set_bond_supported(true)` before connecting R1. The session emits `Bond` and waits for `report_bonded`. A failed OS bond is recorded and R1 pairing still proceeds, as in the source implementation. Call `request_unbond` and report the result with `report_unbonded` when an application explicitly needs OS unpairing. Emulator and iOS transports leave bonding disabled.

Use `disconnect` to end one link and `retry` to reconnect its last device. Use `shutdown`, execute its remaining disconnect and scan-stop effects, then release the generated UniFFI object. The session checks connection generations on incoming callbacks. For an unexpected socket loss, the transport can call `report_transport_lost` for each affected role. A retryable loss on a ready role queues a fresh connection with a new generation. A failure while connecting is reported and can be retried explicitly.

## Implemented operations

`perform_action` currently accepts the following original action IDs. It rejects other IDs with `UnsupportedAction`.

- `action.file.upload` accepts `{ "fileType": 1, "path": "user/a", "data": [1, 2, 3] }`; `action.firmware.g2-ota` accepts `{ "role": "right", "version": "2.5.0.14", "data": [...] }` where data is the complete pinned firmware bundle. Both require write effect ID completion. EFS has been exercised against Renode firmware; check the migration test ledger for each firmware-update configuration.
- `action.glassapps.g2-set-whitelist-disabled` accepts `{ "disabled": true }`.
- G2 settings for brightness, auto brightness, silent mode, wear detection, head-up, head-up calibration, x and y coordinates, app page, universe units, dominant hand, glasses and ring shortcuts, quick restart and factory reset. Language index and dashboard auto-close commands are also available.
- `action.dashboard.g2-send-time-sync`, `action.console.ring-time-sync`, `action.console.g2-refresh-config`, and `action.console.g2-send-heartbeat-now`.
- `action.console.g2-even-hub-show`, `action.console.g2-even-hub-update`, `action.console.g2-even-hub-close`, and `action.glassapps.g2-even-hub-set-imu`.
- `action.ai.g2-audio-start`, `action.ai.g2-audio-stop`, and `action.ai.g2-even-ai-send-event`.
- R1 heart-rate start and stop, HRV, SpO2, Vivo, force-awake and GoMore status request. Daily health requests accept `{ "firmwareVersion": "2.5.1.0007" }`, require the actual connected firmware version from the native caller, and send activity then sleep after their acknowledgements. They skip the temperature request for versions 2.5.0.0005 and 2.5.1.0007, as the original example does.
- Partial G2 app packet operations for translation control, mode switch and result; Teleprompt pause, resume, close and file-list transmission; Quicklist full sync and add; and navigation start, stop, recalculate and arrive. Translation, Teleprompt control and Quicklist operations wait for a correlated reply. Navigation start sends start and favorites packets but does not yet run the periodic navigation workflow.

The app packet input contracts are: translation control `{ "command": 1, "languagePair": "en-ja", "useAudio": true }`, mode switch `{ "mode": 2 }`, result `{ "source": "Hello", "target": "안녕", "endFlag": true }`; Teleprompt control `{ "command": 2 }` for pause, 3 for resume, or 4 for close; Quicklist `{ "items": [{ "uid": 1, "completed": false, "timestamp": 100, "title": "Milk" }] }`; navigation start `{ "destination": "Seoul Station" }`. Teleprompt file-list transmission `{ "files": [{ "fileId": "1", "filename": "Speech" }] }`. The other listed packet operations take `{}`. Teleprompt start and page delivery, translation provider and streaming, Quicklist storage, and navigation updates are not implemented by these packet operations.

The settings operations send protobuf requests and correlate their acknowledgements. The EvenHub commands check the response field and success value. R1 operations match module, command, subcommand, serial and acknowledgement status. These implementations have unit tests but are not yet verified against a live Renode session for every action. R1 sport start and stop query the connected firmware version first. The source example rejects these operations on versions 2.5.0.0005 and 2.5.1.0007 because no acknowledgement was observed in firmware emulation; other versions are not thereby hardware validated. Automatic G2 heartbeat and reconnection still require longer-running cross-platform verification.

`send_g2` and `send_r1` expose lower-level wire requests. `send_raw` queues a write to an explicit characteristic. `encode_g2_message` and `decode_g2_message` use the bundled protocol schema. The optional `ODD_EMULATOR_WIRE_SCHEMA` override supports separately supplied schema definitions. `send_even_ai_event` and `send_even_ai_ask` send those specific Even AI packets. They do not implement the full voice, provider, history or agent workflows.

The library exposes 4-bit EvenHub page tile generation, EFS start payload and chunk generation, and an LC3 decoder. EFS and OTA/DFU have codec primitives. The G2 OTA coordinator handles pinned-bundle validation, ACK correlation, retries, heartbeat and cancellation. It is accessible through `perform_action("action.firmware.g2-ota", ...)` and effect-driven transport, but has not been tested end to end with firmware or a mobile transport. The EFS coordinator handles start, data header, acknowledged chunks, result check, cancellation and late data errors. `perform_action("action.file.upload", ...)` exposes it through the session; its platform transport must report each write through `report_effect_result` using the effect ID. The [live session test](../even-testing/tests/session.rs) sent a multi-frame whitelist to Renode through the WebSocket bridge and verified the three firmware replies. For notification preferences pass `action.glassapps.g2-push-notification-settings` with an array of app IDs and names in `apps`. The optional boolean fields `calendar`, `call`, `message`, `iosMail` and `enabled` default to true. More than 60 unique app IDs are rejected. The R1 DFU coordinator verifies pinned packages, enters or discovers the bootloader, sequences objects and PRN/CRC checks, and exposes native bindings. Real Renode/WebSocket tests cover clean installation, corrupted-packet retry, persistent corruption and bootloader fallback; Swift Simulator has also completed a full R1 transfer against Renode. The release does not contain the original R1 bootloader, so its Nordic endpoint is modeled. Physical R1 DFU remains unverified. The remaining original 154-action matrix, including file transfer orchestration, health history and application-owned actions, has not been fully implemented.

## R1 ownership and GoMore data

Call `report_device_address` after reporting a scan result when its transport supplies a MAC address. CoreBluetooth identifiers are not MAC addresses; omit this call on iOS when no MAC is available. Restore `RingOwnership` from application storage with `restore_ring_ownership` and persist the record whenever its snapshot revision changes. It contains device ownership metadata and no GoMore key. Offline pairing exposes its phase and status in `SessionSnapshot.offline_pairing`; it scans, connects the three roles, and reports a modeled bind complete only after a matching R1 acknowledgement. The native host must continue calling `tick`. G2 and R1 unpair actions coordinate the transport's OS unbond result, G2 response and ownership changes; OS unbond is unavailable through CoreBluetooth.

The transport adapter must call `set_modeled_ring_binding_supported` with the capability verified from the selected bridge metadata, and update it when the transport changes. With no capability reported yet, offline pairing may scan, but it cannot send a modeled binding. An explicit unsupported capability rejects modeled pairing. This setter trusts the adapter; it does not independently identify the transport.

`SessionSnapshot.r1_action.error_code` distinguishes a matching ACK rejection, an ACK timeout, transport failure, cancellation, unsupported operations, protocol errors and other failures. The accompanying `error` field contains the human-readable detail; it should not be parsed to decide whether an operation succeeded.

Hardware binding requires a confirmed OS bond and both lens MAC addresses. It sends two bounded writes 90 ms apart, as the original Android console did. If at least one transport write succeeds without a firmware acknowledgement, `SessionSnapshot.r1_action.phase` is `Submitted`: this does not mark the ring as linked. Confirmed success requires a matching R1 acknowledgement while both lens generations remain current. Renode modeled binding continues to require its matching firmware acknowledgement. Physical hardware behavior has not been verified. The explicit `action.console.ring-read-firmware-version` action returns the matched device-info version through `SessionSnapshot.r1_action.firmware_version`; a missing or invalid response fails instead of assuming a version.

`GoMoreRawStore` accepts parsed `GoMoreFrame` records, retains the most recent 2,000 TSV lines, and exposes raw and export text. Applications own durable storage and restore the stored TSV on construction. The TSV `epochMs` column preserves signed 64-bit values. For compatibility with the source, individual values in the TSV `values` column are parsed only when they fit a signed 32-bit integer; larger values are omitted on reload. `go_more_frame_from_wire` validates a supplied R1 frame and parses documented daily, point, sleep and activity layouts; acknowledged packets carry no observations. `go_more_observed_health` derives a measured-data view from caller-supplied frames, and `go_more_observed_ready_json` serializes it without raw hex. Missing measurements remain null; no synthetic readings are inserted into this observed view. `go_more_synthetic_demo_json` separately produces explicitly labeled synthetic demo data, including the original generated sleep, sport and vital series with optional RAW-frame overlays; its JSON includes additional synthetic labeling and is not byte-identical to the source. Automatic local key generation has not been ported. The set-key actions require an externally supplied 64-byte ASCII `pkey`; a key is not included in ownership metadata or intentionally logged. GoMore analysis/export APIs still require application integration and end-to-end validation on each platform.


The generated Kotlin and Swift APIs take typed records. These snippets use frames collected from real R1 protocol events and let the host choose storage and export destinations. Use a source label that identifies whether the data came from hardware or the emulator.

```kotlin
val store = GoMoreRawStore(initialTsv = savedTsv)
store.append(goMoreFrameFromWire(event.payload, epochMs, offsetMinutes))
val rawTsv = store.rawTsv() // persist in the application’s chosen storage
val observed = goMoreObservedHealth(nowSec, store.load(200u), offsetMinutes, source)
val readyJson = goMoreObservedReadyJson(observed, epochMs)
// Explicit demo: do not present it as observed health.
val demoJson = goMoreSyntheticDemoJson(nowSec, "offline-r1", store.load(200u), offsetMinutes, epochMs)
store.close()
```

```swift
let store = GoMoreRawStore(initialTsv: savedTsv)
try store.append(frame: goMoreFrameFromWire(data: event.payload, epochMs: epochMs, offsetMinutes: offsetMinutes))
let rawTsv = try store.rawTsv() // persist in the application’s chosen storage
let observed = goMoreObservedHealth(nowSec: nowSec, frames: try store.load(limit: 200), offsetMinutes: offsetMinutes, source: source)
let readyJSON = try goMoreObservedReadyJson(health: observed, generatedAtMs: epochMs)
// Explicit demo: do not present it as observed health.
let demoJSON = goMoreSyntheticDemoJson(nowSec: nowSec, seed: "offline-r1", frames: try store.load(limit: 200), offsetMinutes: offsetMinutes, generatedAtMs: epochMs)
```

These functions do not derive an activation key. The explicit set-key action requires the application to supply the existing key and should be kept out of diagnostic logs.

Applications can opt into generation-scoped health initialization with `set_gomore_auto_setup_enabled(true)` and keep calling `tick`. When an R1 becomes ready, the SDK queries provisioning status. Status zero leads to a verified firmware-version request and the supported daily health requests; status one produces `WaitingForKey`, allowing the platform to retrieve an existing user-supplied key from secure storage and call `submit_gomore_setup_key`. The call returns an attempt ID. Only a matching successful R1 acknowledgement sets `gomore_setup().confirmed_key_attempt_id`; this ID remains available during subsequent version and daily requests so the application can safely decide whether to persist a manually supplied key. The SDK does not generate or persist the key. A disconnected or replaced R1 requires a new generation and a new setup.

## Verification

`cargo test -p even-protocol -p even-sdk` runs copied independent-schema and R1 frame vectors, G2 image and app packet comparisons against the original TypeScript, EFS vectors, and session tests for subscription, authentication, acknowledgement matching, stale generations, retry, timeout, bonding and unsupported actions. Run `cargo test -p even-lc3` separately for the decoder tests. These unit tests do not establish hardware or end-to-end emulator compatibility.

## Known gaps

- The original example's complete feature state, storage, event presentation and 154 actions are not yet available from this crate.
- Negotiated MTU failure handling, bounded operation queues and full cancellation semantics remain incomplete. Automatic socket recovery has not yet been verified against a live mobile transport.
- Mobile file, firmware and audio stream lifecycles need end-to-end integration. Raw transfer helpers do not establish that an update is safe. EFS path blank handling and several portable JSON edge cases still differ from the source; the source test mapping records only fully transferred declarations.
- R1 firmware-specific support and Android OS bond behavior require validation. iOS exposes no application-controlled OS bond API.
- The native transport must handle permission changes, device discovery, network lifecycle and platform-specific errors.
- Physical G2 and R1 BLE behavior has not been verified by these tests.

For R1 module history, `perform_action("action.glassapps.r1-health-request-history", {"firmwareVersion":"..."})` sends heart-rate, SpO2, HRV, activity, sleep, temperature and all-day activity requests in order. It skips temperature for R1 2.5.0.0005 and 2.5.1.0007, whose firmware does not acknowledge that request; on 2.5.0.0005 the all-day query completes after its transport write rather than an unavailable acknowledgement. Individual rejected or timed-out requests are accumulated while later requests continue; `SessionSnapshot.r1_action` reports the final result. Health test commands first obtain the connected R1's firmware version, use its documented method bits, and await the transport write for force-awake on these two firmware versions. This status contains only command identifiers and optional provisioning metadata, never the supplied pkey. The native host must keep secrets in its own protected storage and persist a user-provided pkey only when the active request's generation, attempt ID, command and serial match a `Succeeded` status. The attempt ID increases for each request in a session and prevents conflating status updates after the wire serial wraps; it does not make the 8-bit wire serial unique or distinguish an extremely late matching wire acknowledgement after wrap.

### Settings completion and cancellation

`enqueue_action` serializes G2 settings writes and refreshes. The running request and queued requests share a limit of three, as in the original role queue. The fourth request returns an error. A queued write takes its companion fields from confirmed device state when dispatched. A delayed response with a different request magic cannot advance this queue.

For individual results call `submit_setting` with a G2 setting write, then await `SettingTicket::await_result` once. Inspect `ok`, `receive_flag` and `error`. A firmware rejection or timeout fails the current write and cancels remaining work. A disconnect, shutdown or dropped session also resolves outstanding tickets. Cancellation before dispatch skips that write and frees capacity. Once bytes have left the process, cancellation can stop the wait but cannot retract the write. Its correlated response still updates session state. Non-settings actions bypass this queue, including ring operations. The lower-level `perform_action` retains immediate overlap rejection.

[Settings tests](tests/device_settings.rs) cover per-ticket responses, cancellation, the capacity bound, stale acknowledgements, confirmation ordering and shutdown. [Verified firmware inputs](../../docs/migration/firmware-cache.md) and [transfer verification](../../docs/migration/firmware-transfers.md) describe separate preparation and installation steps.
