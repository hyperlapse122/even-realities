# Apple action coverage

This tracks the 154 source action IDs. A wired action is not evidence of
firmware parity. Device-dependent actions still need individual end-to-end
checks. Local note and list operations are separate from glasses sync.

| Source action | Screen | Current status |
| --- | --- | --- |
| `action.ai.g2-even-ai-set-voice-wake` | `/ai` | Partial: UI requests config and reads device config; live host wake tested, UI not tested |
| `action.ai.g2-even-ai-simulate-hey-even` | `/ai` | Partial: disabled for Renode as required; native UI and physical path unverified |
| `action.ai.g2-even-ai-send-event` | `/ai` | Partial: sends selected event; device acknowledgement not verified in UI |
| `action.ai.g2-even-ai-home` | `/ai` | Partial: queues home request; device UI result unverified |
| `action.ai.g2-even-ai-ask-mock` | `/ai` | Partial: inference, local history and SDK request wired; firmware question/reply UI unverified |
| `action.ai.g2-even-ai-send-agent-menu` | `/ai` | Partial: queues demo menu; device confirmation unverified |
| `action.ai.g2-even-ai-select-agent` | `/ai` | Partial: submits observed or requested demo agent; device response unverified |
| `action.ai.g2-even-ai-send-demo-skill` | `/ai` | Partial: queues demo skill; device result unverified |
| `action.ai.g2-even-ai-skill-timeout` | `/ai` | Partial: sends selected instance timeout; device response unverified |
| `action.ai.g2-even-ai-confirm-skill` | `/ai` | Partial: sends selected instance/actions; device response unverified |
| `action.ai.g2-even-ai-cancel-skill` | `/ai` | Partial: sends selected instance cancellation; device response unverified |
| `action.ai.g2-even-ai-suggestion-confirm` | `/ai` | Partial: sends suggestion ID; device response unverified |
| `action.ai.g2-even-ai-request-history` | `/ai` | Partial: correlates received page items; real device history flow unverified |
| `action.ai.g2-even-ai-serve-local-history` | `/ai` | Partial: passes persisted local turns to SDK; real device history flow unverified |
| `action.ai.g2-audio-stop` | `/ai` | Wired; individual behavior not verified |
| `action.ai.g2-audio-start` | `/ai` | Wired; individual behavior not verified |
| `action.ai.g2-even-ai-exit` | `/ai` | Partial: requests exit and observes device control; real device exit flow unverified |
| `action.ai.g2-reset-mic-pcm` | `/ai` | Wired; individual behavior not verified |
| `action.devices.refresh-system-state` | `/more/devices` | Wired; individual behavior not verified |
| `action.devices.required-permissions` | `/more/devices` | Partial: requests Bluetooth system access and links to Settings; permission-denial recovery not verified on a device |
| `action.devices.start-scan` | `/more/devices` | Passed on simulator with firmware bridge |
| `action.devices.connect-g2` | `/more/devices` | Both lenses reached ready on simulator |
| `action.devices.connect-ring` | `/more/devices` | Ring reached ready on simulator |
| `action.devices.stop-scan` | `/more/devices` | Passed on simulator with firmware bridge |
| `action.devices.start-offline-pairing` | `/more/devices` | Simulator paired and bound; G2/R1 ready for 50,620 ms autonomous emulator time (evidence/mobile21-pairing-autonomous.json) |
| `action.devices.cancel-offline-pairing` | `/more/devices` | Partial: requests scan cancellation; device and recovery behavior unverified |
| `action.dashboard.g2-retry-auth` | `/more/status` | Partial: queues shared SDK authentication retry on a ready link; iOS device response unverified |
| `action.dashboard.g2-send-time-sync` | `/more/status` | Wired; individual behavior not verified |
| `action.dashboard.disconnect-ring` | `/more/status` | Wired; individual behavior not verified |
| `action.dashboard.disconnect-g2` | `/more/status` | Wired; individual behavior not verified |
| `action.console.g2-even-hub-show` | `/more/console` | Wired; individual behavior not verified |
| `action.console.g2-even-hub-update` | `/more/console` | Wired; individual behavior not verified |
| `action.console.g2-even-hub-close` | `/more/console` | Wired; individual behavior not verified |
| `action.console.g2-refresh-config` | `/more/console` | Wired; individual behavior not verified |
| `action.console.g2-send-heartbeat-now` | `/more/console` | Wired; individual behavior not verified |
| `action.console.g2-send-raw` | `/more/console` | Wired; individual behavior not verified |
| `action.console.ring-send-raw` | `/more/console` | Wired; individual behavior not verified |
| `action.console.ring-time-sync` | `/more/console` | Wired; individual behavior not verified |
| `action.console.ring-read-config` | `/more/console` | Partial: queues the shared R1 request sequence; device response unverified |
| `action.console.ring-start-hrv` | `/more/console` | Wired; individual behavior not verified |
| `action.console.ring-bind-to-glasses` | `/more/console` | Partial: queues emulator bind; iOS does not expose Bluetooth addresses or bond controls |
| `action.console.clear-logs` | `/more/console` | Partial: clears retained protocol events; source also cleared system and application logs |
| `action.glassapps.g2-translate-control` | `/apps/translate` | Wired; individual behavior not verified |
| `action.glassapps.g2-translate-set-language-pair` | `/apps/translate` | Partial: simulator saved a pair and updated the SDK while offline; active translation and device response unverified |
| `action.glassapps.g2-translate-mode-switch` | `/apps/translate` | Wired; individual behavior not verified |
| `action.glassapps.g2-translate-send-result` | `/apps/translate` | Wired; individual behavior not verified |
| `action.glassapps.g2-note-simulate-list-request` | `/apps/note` | Partial: queues a simulation using persisted notes; device response unverified |
| `action.glassapps.g2-note-simulate-detail-request` | `/apps/note` | Partial: queues selected note; device response unverified |
| `action.glassapps.g2-note-simulate-page-request` | `/apps/note` | Partial: queues selected page and note; device response unverified |
| `action.glassapps.g2-note-simulate-draft-save` | `/apps/note` | Partial: saves draft locally before simulation; device response unverified |
| `action.glassapps.g2-note-refresh` | `/apps/note` | Partial: queues a refresh using saved notes; device response unverified |
| `action.glassapps.g2-note-close` | `/apps/note` | Partial: queues close; device response unverified |
| `action.glassapps.g2-quicklist-sync` | `/apps/quicklist` | Wired; individual behavior not verified |
| `action.glassapps.g2-quicklist-add` | `/apps/quicklist` | Partial: persists and sends one-item request when ready; acknowledgement UI not implemented |
| `action.glassapps.g2-quicklist-toggle` | `/apps/quicklist` | Partial: persists and queues the changed item with its index; device acknowledgement unverified |
| `action.glassapps.g2-teleprompt-present` | `/apps/teleprompt` | Simulator queued demo and emitted service 6 frames; rendering unverified (evidence/current-sdk-teleprompt.json) |
| `action.glassapps.g2-teleprompt-request-file-list` | `/apps/teleprompt` | Partial: sends actual local script list; SDK handles page requests for the presented script, but multi-file selection and device rendering are unverified |
| `action.glassapps.g2-teleprompt-control` | `/apps/teleprompt` | Wired; individual behavior not verified |
| `action.glassapps.g2-transcribe-start` | `/apps/transcribe` | Simulator queued entered text and emitted service 10 frames; rendering unverified (evidence/current-sdk-teleprompt.json) |
| `action.glassapps.g2-transcribe-control` | `/apps/transcribe` | Partial: queues selected control; device response unverified |
| `action.glassapps.g2-transcribe-stop` | `/apps/transcribe` | Partial: queues stop; device response unverified |
| `action.glassapps.g2-conversate-start` | `/apps/conversate` | Partial: queues entered or phone-transcribed text; device conversation unverified |
| `action.glassapps.g2-conversate-control` | `/apps/conversate` | Partial: queues selected control; device response unverified |
| `action.glassapps.g2-navigation-start` | `/apps/navigation` | Wired; individual behavior not verified |
| `action.glassapps.g2-navigation-recalc` | `/apps/navigation` | Wired; individual behavior not verified |
| `action.glassapps.g2-navigation-switch-transport` | `/apps/navigation` | Partial: queues original unverified mode codes; device response unverified |
| `action.glassapps.g2-navigation-arrive` | `/apps/navigation` | Wired; individual behavior not verified |
| `action.glassapps.g2-navigation-stop` | `/apps/navigation` | Wired; individual behavior not verified |
| `action.glassapps.g2-terminal-open-demo` | `/apps/terminal` | Partial: queues user-provided agents; device response unverified |
| `action.glassapps.g2-terminal-ask` | `/apps/terminal` | Partial: provider answer is cancellable and queued; device session unverified |
| `action.glassapps.g2-terminal-close` | `/apps/terminal` | Partial: cancels inference and queues close; device response unverified |
| `action.glassapps.g2-push-dashboard-demo` | `/apps/dashboard` | Partial: queues demo; device response unverified |
| `action.glassapps.g2-push-health-snapshot` | `/apps/dashboard` | Partial: queues explicit sample values; actual device display unverified |
| `action.glassapps.g2-push-menu-info` | `/apps/dashboard` | Partial: queues a user-named item; actual device display unverified |
| `action.glassapps.g2-request-sync-info` | `/apps/dashboard` | Partial: queues request; response handling unverified |
| `action.glassapps.g2-set-language-index` | `/apps/dashboard` | Wired; individual behavior not verified |
| `action.glassapps.g2-set-dashboard-auto-close` | `/apps/dashboard` | Wired; individual behavior not verified |
| `action.glassapps.g2-send-onboarding` | `/apps/dashboard` | Partial: queues selected process; device response unverified |
| `action.glassapps.g2-request-dashboard-ext-info` | `/apps/dashboard` | Partial: queues request; device response unverified |
| `action.glassapps.g2-dashboard-ext-set-pos` | `/apps/dashboard` | Partial: edits position through shared SDK; device response unverified |
| `action.glassapps.g2-dashboard-ext-toggle-widget` | `/apps/dashboard` | Partial: edits widget through shared SDK; device response unverified |
| `action.glassapps.g2-dashboard-ext-move-widget` | `/apps/dashboard` | Partial: edits widget order through shared SDK; device response unverified |
| `action.glassapps.g2-dashboard-ext-set-user-ext` | `/apps/dashboard` | Partial: edits custom widget through shared SDK; device response unverified |
| `action.glassapps.g2-preview-dashboard-ext-layout` | `/apps/dashboard` | Partial: queues preview; device response unverified |
| `action.glassapps.g2-upload-dashboard-ext-layout` | `/apps/dashboard` | Partial: queues upload and shows shared transfer state; device result unverified |
| `action.glassapps.g2-even-hub-show-sample-image` | `/apps/image-hub` | Partial: queues SDK image transfer and displays ACK progress; device result unverified |
| `action.glassapps.g2-even-hub-rebuild-image` | `/apps/image-hub` | Partial: requests rebuild of an acknowledged page; device result unverified |
| `action.glassapps.g2-even-hub-set-imu` | `/apps/image-hub` | Wired; individual behavior not verified |
| `action.glassapps.g2-even-hub-show-menu` | `/apps/image-hub` | Partial: accepts menu input and queues SDK transfer; device result unverified |
| `action.glassapps.g2-even-hub-show-bitmap` | `/apps/image-hub` | Partial: selects photo, converts ARGB and queues transfer; device result unverified |
| `action.glassapps.g2-audio-report-start` | `/apps/health-device` | Partial: queues user prompt; device response unverified |
| `action.glassapps.g2-audio-report-stop` | `/apps/health-device` | Partial: queues stop; device response unverified |
| `action.glassapps.g2-simulate-audio-report-end` | `/apps/health-device` | Partial: sends explicitly simulated result; resulting workflow unverified |
| `action.glassapps.g2-push-notification-settings` | `/apps/health-device` | Partial: sends locally maintained whitelist; device result unverified |
| `action.glassapps.g2-set-whitelist-disabled` | `/apps/health-device` | Partial: sends selected setting; device response unverified |
| `action.glassapps.g2-retry-ring-bind` | `/apps/health-device` | Partial: queues shared binding retry; iOS physical pairing limitations apply |
| `action.glassapps.r1-health-request-daily` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-heart-rate-test` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-heart-rate-stop` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-spo2-test` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-hrv-test` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-vivo-test` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-force-awake-sleep` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.r1-health-sport-start` | `/apps/health-device` | Partial: SDK rejects the two known unsupported firmware versions; device response unverified |
| `action.glassapps.r1-health-sport-stop` | `/apps/health-device` | Partial: SDK rejects the two known unsupported firmware versions; device response unverified |
| `action.glassapps.r1-health-analyze-raw` | `/apps/health-device` | Simulator analyzed 18 observed R1 frames, 0 health values applied; real measurement unverified (evidence/gomore-observed.json) |
| `action.glassapps.go-more-raw-export` | `/apps/health-device` | Partial: exports retained frames through iOS file exporter; live UI not verified |
| `action.glassapps.go-more-raw-clear` | `/apps/health-device` | Partial: clears protected RAW storage after confirmation; live UI not verified |
| `action.glassapps.go-more-ready-export` | `/apps/health-device` | Partial: exports shared observed-health JSON; live UI not verified |
| `action.glassapps.ring-request-go-more-status` | `/apps/health-device` | Wired; individual behavior not verified |
| `action.glassapps.ring-activate-go-more-local` | `/apps/health-device` | Partial: stores a supplied key only after matching ACK and may reapply it on reported need; automatic derivation and live flow unverified |
| `action.glassapps.ring-send-offline-algo-key` | `/apps/health-device` | Partial: supplied or saved key is sent securely; device acknowledgement and Keychain flow unverified |
| `action.glassapps.ring-set-go-more-pkey` | `/apps/health-device` | Partial: accepts a private key and queues SDK request; device response unverified |
| `action.tools.send-sample-notification` | `/more/tools/notifications` | Simulator observed EvenHub request and response and SDK overlay; display pixels unverified (evidence/notification-overlay.json) |
| `action.tools.dismiss-notification` | `/more/tools/recent-notifications` | Partial: simulator removed a restored local entry and requested dismissal; device response unverified |
| `action.tools.clear-recent-notifications` | `/more/tools/recent-notifications` | Partial: clears locally and requests SDK clear; device response unverified |
| `action.tools.update-notification-prefs` | `/more/tools/notification-settings` | Partial: stores settings on the phone; device synchronization unverified |
| `action.tools.is-notification-listener-enabled` | `/more/tools/notification-settings` | Unsupported on iOS: the system does not grant access to other apps' notifications |
| `action.tools.g2-reset-whitelist-apps` | `/more/tools/whitelist` | Wired; individual behavior not verified |
| `action.tools.g2-whitelist-apps` | `/more/tools/whitelist` | Wired; individual behavior not verified |
| `action.tools.mock-add-note` | `/more/tools/notes` | Wired; individual behavior not verified |
| `action.tools.mock-show-note` | `/more/tools/notes` | Wired; individual behavior not verified |
| `action.tools.mock-delete-note` | `/more/tools/notes` | Wired; individual behavior not verified |
| `action.tools.mock-add-quick-item` | `/more/tools/quicklist` | Wired; individual behavior not verified |
| `action.tools.mock-toggle-quick-item` | `/more/tools/quicklist` | Wired; individual behavior not verified |
| `action.tools.mock-show-quicklist` | `/more/tools/quicklist` | Wired; individual behavior not verified |
| `action.tools.mock-refresh-briefing` | `/more/tools/briefing` | Wired; individual behavior not verified |
| `action.tools.mock-show-briefing` | `/more/tools/briefing` | Wired; individual behavior not verified |
| `action.tools.mock-translate` | `/more/tools/translate` | Wired; individual behavior not verified |
| `action.tools.send-text-to-glasses` | `/more/tools/send-text` | Wired; individual behavior not verified |
| `action.tools.start-ble-bridge` | `/more/tools/bridge` | Unsupported on iOS: the original ADB BLE bridge was Android-only |
| `action.tools.stop-ble-bridge` | `/more/tools/bridge` | Unsupported on iOS: the original ADB BLE bridge was Android-only |
| `action.settings.g2-set-brightness` | `/more/settings/brightness` | Simulator sent 80; matching firmware reply, ACK and observed value confirmed (evidence/settings-brightness.json) |
| `action.settings.g2-set-auto-brightness` | `/more/settings/brightness` | Wired; individual behavior not verified |
| `action.settings.g2-set-silent-mode` | `/more/settings/wear` | Wired; individual behavior not verified |
| `action.settings.g2-set-wear-detection` | `/more/settings/wear` | Wired; individual behavior not verified |
| `action.settings.g2-set-head-up` | `/more/settings/head` | Wired; individual behavior not verified |
| `action.settings.g2-set-head-up-calibration` | `/more/settings/head` | Wired; individual behavior not verified |
| `action.settings.g2-set-x-coordinate` | `/more/settings/display` | Wired; individual behavior not verified |
| `action.settings.g2-set-y-coordinate` | `/more/settings/display` | Wired; individual behavior not verified |
| `action.settings.g2-set-app-page` | `/more/settings/display` | Wired; individual behavior not verified |
| `action.settings.g2-set-shortcut-glasses` | `/more/settings/button` | Wired; individual behavior not verified |
| `action.settings.g2-set-shortcut-ring` | `/more/settings/button` | Wired; individual behavior not verified |
| `action.settings.g2-set-dominant-hand` | `/more/settings/button` | Wired; individual behavior not verified |
| `action.settings.g2-set-universe` | `/more/settings/units` | Partial: merges selected and observed format codes, preserves unknown values, and queues all five; device acknowledgement unverified |
| `action.settings.g2-send-ring-info` | `/more/settings/advanced` | Partial: queues shared SDK request; device response unverified |
| `action.settings.ring-unpair` | `/more/settings/advanced` | Partial: shared SDK request and confirmation; iOS system unpair is unavailable |
| `action.settings.g2-quick-restart` | `/more/settings/advanced` | Wired; individual behavior not verified |
| `action.settings.g2-unpair-glasses` | `/more/settings/advanced` | Partial: shared SDK request and confirmation; iOS system unpair is unavailable |
| `action.settings.g2-restore-factory` | `/more/settings/advanced` | Wired; individual behavior not verified |
| `action.tools.g2-unpair-ring` | `/more/tools/pairing` | Partial: shared SDK request and confirmation; iOS system unpair is unavailable |
| `action.glassapps.r1-firmware-update-latest` | `/apps/firmware` | Partial: pinned firmware picker and emulator-only native updater; Swift host transfer passed, simulator picker flow unverified |
| `action.glassapps.g2-firmware-update-latest` | `/apps/firmware` | Partial: accepts pinned user bundle and starts selected lens OTA; iOS end-to-end transfer unverified |
| `action.glassapps.clear-ota-state` | `/apps/firmware` | Partial: resets G2, R1 and acquisition jobs with stale-job fencing; native unit tests pass, live reset during transfers unverified |
