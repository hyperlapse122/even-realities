# Apple action coverage

This tracks the 154 source action IDs. A wired action is not evidence of
firmware parity. An exercised action ran in the app on the iPhone simulator with
real firmware in Renode. `docs/migration/evidence/ios-live.json` names the frames,
firmware states and controls that matched. Physical glasses and rings are unverified.

| Source action | Screen | Current status |
| --- | --- | --- |
| `action.ai.g2-even-ai-set-voice-wake` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-simulate-hey-even` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unavailable_on_platform) |
| `action.ai.g2-even-ai-send-event` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-even-ai-home` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-ask-mock` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-send-agent-menu` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-select-agent` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-even-ai-send-demo-skill` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-skill-timeout` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-confirm-skill` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-even-ai-cancel-skill` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-even-ai-suggestion-confirm` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-even-ai-request-history` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-even-ai-serve-local-history` | `/ai` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.ai.g2-audio-stop` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-audio-start` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-even-ai-exit` | `/ai` | Exercised on the simulator with real firmware |
| `action.ai.g2-reset-mic-pcm` | `/ai` | Exercised on the simulator with real firmware |
| `action.devices.refresh-system-state` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.devices.required-permissions` | `/more/devices` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.devices.start-scan` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.devices.connect-g2` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.devices.connect-ring` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.devices.stop-scan` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.devices.start-offline-pairing` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.devices.cancel-offline-pairing` | `/more/devices` | Exercised on the simulator with real firmware |
| `action.dashboard.g2-retry-auth` | `/more/status` | Exercised on the simulator with real firmware |
| `action.dashboard.g2-send-time-sync` | `/more/status` | Exercised on the simulator with real firmware |
| `action.dashboard.disconnect-ring` | `/more/status` | Exercised on the simulator with real firmware |
| `action.dashboard.disconnect-g2` | `/more/status` | Exercised on the simulator with real firmware |
| `action.console.g2-even-hub-show` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.g2-even-hub-update` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.g2-even-hub-close` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.g2-refresh-config` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.g2-send-heartbeat-now` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.g2-send-raw` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.ring-send-raw` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.ring-time-sync` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.ring-read-config` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.ring-start-hrv` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.ring-bind-to-glasses` | `/more/console` | Exercised on the simulator with real firmware |
| `action.console.clear-logs` | `/more/console` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-translate-control` | `/apps/translate` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-translate-set-language-pair` | `/apps/translate` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-translate-mode-switch` | `/apps/translate` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-translate-send-result` | `/apps/translate` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-note-simulate-list-request` | `/apps/note` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-note-simulate-detail-request` | `/apps/note` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-note-simulate-page-request` | `/apps/note` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-note-simulate-draft-save` | `/apps/note` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-note-refresh` | `/apps/note` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-note-close` | `/apps/note` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-quicklist-sync` | `/apps/quicklist` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-quicklist-add` | `/apps/quicklist` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-quicklist-toggle` | `/apps/quicklist` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-teleprompt-present` | `/apps/teleprompt` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-teleprompt-request-file-list` | `/apps/teleprompt` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-teleprompt-control` | `/apps/teleprompt` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-transcribe-start` | `/apps/transcribe` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-transcribe-control` | `/apps/transcribe` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-transcribe-stop` | `/apps/transcribe` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.g2-conversate-start` | `/apps/conversate` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-conversate-control` | `/apps/conversate` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-navigation-start` | `/apps/navigation` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-navigation-recalc` | `/apps/navigation` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-navigation-switch-transport` | `/apps/navigation` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-navigation-arrive` | `/apps/navigation` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-navigation-stop` | `/apps/navigation` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-terminal-open-demo` | `/apps/terminal` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-terminal-ask` | `/apps/terminal` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-terminal-close` | `/apps/terminal` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-push-dashboard-demo` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-push-health-snapshot` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-push-menu-info` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-request-sync-info` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-set-language-index` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-set-dashboard-auto-close` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-send-onboarding` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-request-dashboard-ext-info` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-dashboard-ext-set-pos` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-dashboard-ext-toggle-widget` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-dashboard-ext-move-widget` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-dashboard-ext-set-user-ext` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-preview-dashboard-ext-layout` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-upload-dashboard-ext-layout` | `/apps/dashboard` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-even-hub-show-sample-image` | `/apps/image-hub` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-even-hub-rebuild-image` | `/apps/image-hub` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-even-hub-set-imu` | `/apps/image-hub` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-even-hub-show-menu` | `/apps/image-hub` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-even-hub-show-bitmap` | `/apps/image-hub` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-audio-report-start` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-audio-report-stop` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-simulate-audio-report-end` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-push-notification-settings` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-set-whitelist-disabled` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-retry-ring-bind` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-request-daily` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-heart-rate-test` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-heart-rate-stop` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-spo2-test` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-hrv-test` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-vivo-test` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-force-awake-sleep` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-health-sport-start` | `/apps/health-device` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.r1-health-sport-stop` | `/apps/health-device` | Exercised on the simulator with real firmware; same limit as the original matrix (unsupported_by_emulator) |
| `action.glassapps.r1-health-analyze-raw` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.go-more-raw-export` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.go-more-raw-clear` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.go-more-ready-export` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.ring-request-go-more-status` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.ring-activate-go-more-local` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.ring-send-offline-algo-key` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.glassapps.ring-set-go-more-pkey` | `/apps/health-device` | Exercised on the simulator with real firmware |
| `action.tools.send-sample-notification` | `/more/tools/notifications` | Exercised on the simulator with real firmware |
| `action.tools.dismiss-notification` | `/more/tools/recent-notifications` | Exercised on the simulator with real firmware |
| `action.tools.clear-recent-notifications` | `/more/tools/recent-notifications` | Exercised on the simulator with real firmware |
| `action.tools.update-notification-prefs` | `/more/tools/notification-settings` | Exercised on the simulator with real firmware |
| `action.tools.is-notification-listener-enabled` | `/more/tools/notification-settings` | Exercised on the simulator with real firmware; same limit as the original matrix (unavailable_on_platform) |
| `action.tools.g2-reset-whitelist-apps` | `/more/tools/whitelist` | Exercised on the simulator with real firmware |
| `action.tools.g2-whitelist-apps` | `/more/tools/whitelist` | Exercised on the simulator with real firmware |
| `action.tools.mock-add-note` | `/more/tools/notes` | Exercised on the simulator with real firmware |
| `action.tools.mock-show-note` | `/more/tools/notes` | Exercised on the simulator with real firmware |
| `action.tools.mock-delete-note` | `/more/tools/notes` | Exercised on the simulator with real firmware |
| `action.tools.mock-add-quick-item` | `/more/tools/quicklist` | Exercised on the simulator with real firmware |
| `action.tools.mock-toggle-quick-item` | `/more/tools/quicklist` | Exercised on the simulator with real firmware |
| `action.tools.mock-show-quicklist` | `/more/tools/quicklist` | Exercised on the simulator with real firmware |
| `action.tools.mock-refresh-briefing` | `/more/tools/briefing` | Exercised on the simulator with real firmware |
| `action.tools.mock-show-briefing` | `/more/tools/briefing` | Exercised on the simulator with real firmware |
| `action.tools.mock-translate` | `/more/tools/translate` | Exercised on the simulator with real firmware |
| `action.tools.send-text-to-glasses` | `/more/tools/send-text` | Exercised on the simulator with real firmware |
| `action.tools.start-ble-bridge` | `/more/tools/bridge` | Exercised on the simulator with real firmware; same limit as the original matrix (unavailable_on_platform) |
| `action.tools.stop-ble-bridge` | `/more/tools/bridge` | Exercised on the simulator with real firmware; same limit as the original matrix (unavailable_on_platform) |
| `action.settings.g2-set-brightness` | `/more/settings/brightness` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-auto-brightness` | `/more/settings/brightness` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-silent-mode` | `/more/settings/wear` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-wear-detection` | `/more/settings/wear` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-head-up` | `/more/settings/head` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-head-up-calibration` | `/more/settings/head` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-x-coordinate` | `/more/settings/display` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-y-coordinate` | `/more/settings/display` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-app-page` | `/more/settings/display` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-shortcut-glasses` | `/more/settings/button` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-shortcut-ring` | `/more/settings/button` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-dominant-hand` | `/more/settings/button` | Exercised on the simulator with real firmware |
| `action.settings.g2-set-universe` | `/more/settings/units` | Exercised on the simulator with real firmware |
| `action.settings.g2-send-ring-info` | `/more/settings/advanced` | Exercised on the simulator with real firmware |
| `action.settings.ring-unpair` | `/more/settings/advanced` | Exercised on the simulator with real firmware |
| `action.settings.g2-quick-restart` | `/more/settings/advanced` | Exercised on the simulator with real firmware |
| `action.settings.g2-unpair-glasses` | `/more/settings/advanced` | Exercised on the simulator with real firmware |
| `action.settings.g2-restore-factory` | `/more/settings/advanced` | Exercised on the simulator with real firmware |
| `action.tools.g2-unpair-ring` | `/more/tools/pairing` | Exercised on the simulator with real firmware |
| `action.glassapps.r1-firmware-update-latest` | `/apps/firmware` | Exercised on the simulator with real firmware |
| `action.glassapps.g2-firmware-update-latest` | `/apps/firmware` | Exercised on the simulator with real firmware |
| `action.glassapps.clear-ota-state` | `/apps/firmware` | Exercised on the simulator with real firmware |
