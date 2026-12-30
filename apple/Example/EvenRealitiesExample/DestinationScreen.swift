import SwiftUI
import EvenRealities

struct DestinationScreen: View {
    @ObservedObject var model: ExampleModel
    let destination: Destination?
    @StateObject private var firmwareReset = FirmwareResetCoordinator()
    @StateObject private var g2FirmwareAcquire = FirmwareAcquireModel()
    @StateObject private var r1FirmwareAcquire = FirmwareAcquireModel()
    @StateObject private var r1FirmwareUpdate = R1FirmwareScreenModel()
    @SwiftUI.AppStorage("brightness") private var brightness = 80.0
    @SwiftUI.AppStorage("silent") private var silent = false
    @SwiftUI.AppStorage("wear") private var wear = false

    var body: some View {
        List {
            if let destination {
                if destination.path == "/apps/note" { NotesEditor(store: model.appsStore, client: model.client); GlassNotesSection(client: model.client, store: model.appsStore) }
                if destination.path == "/more/tools/notes" { NotesEditor(store: model.toolsStore, client: model.client) }
                if destination.path == "/apps/quicklist" { QuicklistEditor(store: model.appsStore, client: model.client, syncOnChanges: true) }
                if destination.path == "/more/tools/quicklist" { QuicklistEditor(store: model.toolsStore, client: model.client) }
                if destination.path == "/ai" { PhoneAudioSection(audio: model.audio) }
                if destination.path == "/ai" { GlassesAudioSection(audio: model.audio, client: model.client) }
                if destination.path == "/ai" { EvenAiControlSection(controller: model.evenAI, observation: model.evenAI.observation, client: model.client, history: model.assistantHistory) }
                if destination.path == "/ai" { AssistantSection(assistant: model.assistant, client: model.client, history: model.assistantHistory, audio: model.audio, evenAI: model.evenAI, aiObservation: model.evenAI.observation, translating: false) }
                if destination.path == "/apps/translate" { AssistantSection(assistant: model.assistant, client: model.client, history: model.assistantHistory, audio: model.audio, evenAI: model.evenAI, aiObservation: model.evenAI.observation, translating: true) }
                if destination.path == "/apps/translate" { TranslatePairSection(client: model.client) }
                if destination.path == "/apps/transcribe" || destination.path == "/apps/conversate" { TranscriptionAppSection(client: model.client, audio: model.audio, conversation: destination.path == "/apps/conversate") }
                if destination.path == "/apps/navigation" { NavigationModeSection(client: model.client) }
                if destination.path == "/apps/dashboard" { DashboardLayoutSection(client: model.client) }
                if destination.path == "/apps/terminal" { GlassTerminalSection(client: model.client, assistant: model.assistant, audio: model.audio) }
                if destination.path == "/apps/health-device" { GlassAudioReportSection(client: model.client) }
                if destination.path == "/apps/teleprompt" { TelepromptSection(store: model.appsStore, client: model.client) }
                if destination.path == "/apps/health-device" { HealthSection(health: model.transportName == "Bluetooth" ? model.hardwareHealth : model.emulatorHealth); GoMoreSection(health: model.transportName == "Bluetooth" ? model.hardwareGoMore : model.emulatorGoMore, client: model.client); WhitelistSection(client: model.client) }
                if destination.path == "/apps/image-hub" { ImageHubSection(model: model.imageHub, client: model.client) }
                if destination.path == "/apps/firmware" { FirmwareSection(client: model.client, reset: firmwareReset, acquire: g2FirmwareAcquire); R1FirmwareSection(model: model, client: model.client, reset: firmwareReset, update: r1FirmwareUpdate, acquire: r1FirmwareAcquire) }
                if destination.path == "/more/tools/notifications" { NotificationPermissionSection(notifications: model.notifications); NotificationSampleSection(client: model.client, history: model.notificationHistory, emulator: model.transportName == "Firmware emulator") }
                if destination.path == "/more/tools/recent-notifications" { RecentNotificationsSection(client: model.client, history: model.notificationHistory) }
                if destination.path == "/more/tools/notification-settings" { NotificationPreferencesSection() }
                if destination.path == "/more/tools/send-text" { SendTextSection(client: model.client) }
                if destination.path == "/more/tools/translate" { MockTranslateSection() }
                if destination.path == "/more/tools/briefing" { MockBriefingSection(client: model.client) }
                if destination.path == "/more/tools/whitelist" { WhitelistSection(client: model.client) }
                if destination.path == "/more/status" || destination.path == "/more/diagnostics" {
                    StatusSection(client: model.client)
                }
                if destination.path == "/more/diagnostics" { DiagnosticEventsSection(client: model.client) }
                if destination.path == "/more/console" { ConsoleRawSection(client: model.client) }
                if destination.path == "/more/settings/units" { GlassUnitsSection(client: model.client) }
                if destination.path.hasPrefix("/more/settings/") || destination.path == "/more/status" { ObservedDeviceSettingsSection(client: model.client) }
                if destination.path == "/more/settings/brightness" {
                    Section("Brightness") {
                        Slider(value: $brightness, in: 2...100, step: 1) { Text("Brightness") }
                        LabeledContent("Level", value: "\(Int(brightness))%")
                    }
                }
                if destination.path == "/more/settings/wear" {
                    Section("Preferences") {
                        Toggle("Silent mode", isOn: $silent)
                        Toggle("Wear detection", isOn: $wear)
                    }
                }
                if !destination.actions.isEmpty {
                    Section("Actions") {
                        ForEach(destination.actions.filter { !(destination.path == "/ai" && $0.id.hasPrefix("action.ai.g2-even-ai-")) && !["action.settings.g2-set-universe", "action.glassapps.r1-health-analyze-raw", "action.glassapps.go-more-raw-export", "action.glassapps.go-more-raw-clear", "action.glassapps.go-more-ready-export", "action.glassapps.g2-push-notification-settings", "action.tools.send-sample-notification", "action.tools.dismiss-notification", "action.tools.clear-recent-notifications", "action.glassapps.r1-firmware-update-latest", "action.glassapps.g2-push-health-snapshot", "action.glassapps.g2-push-menu-info", "action.glassapps.g2-request-sync-info", "action.glassapps.g2-send-onboarding", "action.glassapps.g2-translate-set-language-pair", "action.glassapps.g2-navigation-switch-transport", "action.glassapps.g2-push-dashboard-demo", "action.glassapps.g2-request-dashboard-ext-info", "action.glassapps.g2-dashboard-ext-set-pos", "action.glassapps.g2-dashboard-ext-toggle-widget", "action.glassapps.g2-dashboard-ext-move-widget", "action.glassapps.g2-dashboard-ext-set-user-ext", "action.glassapps.g2-preview-dashboard-ext-layout", "action.glassapps.g2-upload-dashboard-ext-layout", "action.glassapps.g2-note-simulate-list-request", "action.glassapps.g2-note-simulate-detail-request", "action.glassapps.g2-note-simulate-page-request", "action.glassapps.g2-note-simulate-draft-save", "action.glassapps.g2-note-refresh", "action.glassapps.g2-note-close", "action.glassapps.g2-transcribe-start", "action.glassapps.g2-transcribe-control", "action.glassapps.g2-transcribe-stop", "action.glassapps.g2-conversate-start", "action.glassapps.g2-conversate-control", "action.glassapps.g2-terminal-open-demo", "action.glassapps.g2-terminal-ask", "action.glassapps.g2-terminal-close", "action.glassapps.g2-audio-report-start", "action.glassapps.g2-audio-report-stop", "action.glassapps.g2-simulate-audio-report-end", "action.glassapps.g2-teleprompt-present", "action.console.g2-send-raw", "action.console.ring-send-raw", "action.console.clear-logs", "action.glassapps.g2-even-hub-show-menu", "action.glassapps.g2-even-hub-show-sample-image", "action.glassapps.g2-even-hub-show-bitmap", "action.glassapps.g2-even-hub-rebuild-image", "action.glassapps.g2-quicklist-sync", "action.glassapps.g2-quicklist-add", "action.glassapps.g2-quicklist-toggle", "action.glassapps.g2-teleprompt-request-file-list", "action.ai.g2-audio-start", "action.ai.g2-audio-stop", "action.ai.g2-reset-mic-pcm", "action.tools.mock-add-note", "action.tools.mock-show-note", "action.tools.mock-delete-note", "action.tools.mock-add-quick-item", "action.tools.mock-toggle-quick-item", "action.tools.mock-show-quicklist", "action.tools.update-notification-prefs", "action.tools.send-text-to-glasses", "action.tools.mock-translate", "action.tools.mock-refresh-briefing", "action.tools.mock-show-briefing", "action.tools.g2-whitelist-apps", "action.tools.g2-reset-whitelist-apps"].contains($0.id) }) { action in
                            ActionRow(client: model.client, keyCoordinator: model.goMoreKey, action: action, brightness: Int(brightness), silent: silent, wear: wear, isEmulator: model.transportName == "Firmware emulator")
                        }
                    }
                } else if destination.path != "/more/status" && destination.path != "/more/diagnostics" {
                    Text("No actions are available on this screen yet.").foregroundStyle(.secondary)
                }
            } else { Text("This screen could not be loaded.").foregroundStyle(.secondary) }
        }
        .navigationTitle(destination?.title ?? "Unavailable")
        .onAppear {
            if destination?.path == "/apps/firmware" {
                firmwareReset.cancelG2Acquisition = { [weak g2FirmwareAcquire] in g2FirmwareAcquire?.reset() }
                firmwareReset.cancelR1Acquisition = { [weak r1FirmwareAcquire] in r1FirmwareAcquire?.reset() }
                firmwareReset.resetR1 = { [weak r1FirmwareUpdate] in r1FirmwareUpdate?.reset() }
            }
        }
        .onDisappear {
            if destination?.path == "/apps/firmware" {
                if g2FirmwareAcquire.busy { g2FirmwareAcquire.cancel() }
                if r1FirmwareAcquire.busy { r1FirmwareAcquire.cancel() }
                if r1FirmwareUpdate.active { r1FirmwareUpdate.cancel() }
            }
        }
    }
}

struct DiagnosticEventsSection: View {
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        Section("Protocol events") {
            LabeledContent("Retained", value: "\(client.events.count) / 500")
            Button("Clear events") { client.clearEvents() }
            ForEach(Array(client.events.suffix(20).enumerated()), id: \.offset) { _, event in
                VStack(alignment: .leading) {
                    Text(String(describing: event.role))
                    Text("\(event.payload.count) bytes · \(event.characteristic)")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Text("Only recent event metadata is shown; payloads are excluded.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct StatusSection: View {
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        Section("Device status") {
            ForEach(client.snapshot.links, id: \.role) { link in
                VStack(alignment: .leading) {
                    Text(DeviceRole(coreRole: link.role).title)
                    Text(String(describing: link.phase)).font(.subheadline).foregroundStyle(.secondary)
                    if let error = link.error { Text(error).font(.caption).foregroundStyle(.red) }
                }
            }
            if let error = client.error ?? client.snapshot.error { Text(error).foregroundStyle(.red) }
        }
    }
}

struct ActionRow: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var keyCoordinator: GoMoreKeyCoordinator
    let action: ActionItem
    let brightness: Int
    let silent: Bool
    let wear: Bool
    let isEmulator: Bool
    @State private var enabled = true
    @State private var value = 1
    @State private var text = ""
    @SwiftUI.AppStorage("translateLanguagePair") private var translatePair = "en-ja"
    @SwiftUI.AppStorage("translateUseAudio") private var translateUseAudio = true
    @State private var title = ""
    @State private var confirm = false
    @State private var settingTask: Task<Void, Never>?
    @State private var settingStatus: String?

    private var supported: Bool {
        [
            "action.dashboard.g2-retry-auth", "action.dashboard.g2-send-time-sync", "action.console.ring-time-sync",
            "action.settings.g2-set-brightness", "action.settings.g2-set-auto-brightness",
            "action.settings.g2-set-silent-mode", "action.settings.g2-set-wear-detection",
            "action.settings.g2-set-x-coordinate", "action.settings.g2-set-y-coordinate",
            "action.settings.g2-set-app-page", "action.settings.g2-set-head-up",
            "action.settings.g2-set-head-up-calibration", "action.settings.g2-set-dominant-hand",
            "action.settings.g2-set-shortcut-glasses", "action.settings.g2-set-shortcut-ring",
            "action.settings.g2-quick-restart", "action.settings.g2-restore-factory",
            "action.console.g2-even-hub-show", "action.console.g2-even-hub-update",
            "action.console.g2-even-hub-close", "action.console.g2-send-heartbeat-now",
            "action.console.g2-refresh-config", "action.ai.g2-audio-start", "action.ai.g2-audio-stop",
            "action.ai.g2-even-ai-send-event", "action.glassapps.g2-even-hub-set-imu",
            "action.glassapps.g2-set-language-index", "action.glassapps.g2-set-dashboard-auto-close",
            "action.glassapps.g2-translate-control", "action.glassapps.g2-translate-mode-switch",
            "action.glassapps.g2-translate-send-result", "action.glassapps.g2-teleprompt-control",
            "action.glassapps.g2-teleprompt-request-file-list", "action.glassapps.g2-navigation-start",
            "action.glassapps.g2-navigation-stop", "action.glassapps.g2-navigation-recalc",
            "action.glassapps.g2-navigation-arrive",
            "action.glassapps.r1-health-heart-rate-test", "action.glassapps.r1-health-heart-rate-stop",
            "action.glassapps.r1-health-hrv-test", "action.console.ring-start-hrv",
            "action.glassapps.r1-health-spo2-test", "action.glassapps.r1-health-vivo-test",
            "action.glassapps.r1-health-request-daily",
            "action.glassapps.r1-health-force-awake-sleep", "action.glassapps.ring-request-go-more-status",
            "action.dashboard.disconnect-ring", "action.dashboard.disconnect-g2", "action.console.ring-read-config",
            "action.settings.g2-send-ring-info", "action.tools.g2-send-ring-info", "action.glassapps.ring-set-go-more-pkey",
            "action.console.ring-bind-to-glasses", "action.tools.ring-bind-to-glasses",
            "action.settings.ring-unpair", "action.tools.g2-unpair-ring", "action.settings.g2-unpair-glasses", "action.tools.g2-unpair-glasses",
            "action.glassapps.g2-set-whitelist-disabled", "action.glassapps.g2-retry-ring-bind", "action.glassapps.r1-health-sport-start", "action.glassapps.r1-health-sport-stop",
            "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key"
        ].contains(action.id)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if action.id == "action.console.g2-even-hub-show" { TextField("Page title", text: $title) }
            if ["action.console.g2-even-hub-show", "action.console.g2-even-hub-update"].contains(action.id) {
                TextField("Page text", text: $text, axis: .vertical)
            }
            if action.id == "action.glassapps.g2-translate-control" { TextField("Language pair, e.g. en-ja", text: $translatePair) }
            if action.id == "action.glassapps.g2-translate-send-result" {
                TextField("Source text", text: $title, axis: .vertical)
                TextField("Translated text", text: $text, axis: .vertical)
            }
            if action.id == "action.glassapps.g2-navigation-start" { TextField("Destination", text: $text) }
            if action.id == "action.glassapps.r1-health-request-daily" { TextField("Connected R1 firmware version", text: $text).textInputAutocapitalization(.never) }
            if ["action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key"].contains(action.id) {
                SecureField("64-byte ASCII GoMore key", text: $text).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button("Use saved key") { text = keyCoordinator.savedKey(client: client, emulator: isEmulator) ?? "" }
                if !keyCoordinator.status.isEmpty { Text(keyCoordinator.status).font(.caption) }
                Text("A supplied key is saved in Keychain only after the matching ring acknowledgement. A saved key may be reapplied when the ring reports it is needed; no key is generated automatically.").font(.caption).foregroundStyle(.secondary)
            }
            if ["action.console.ring-bind-to-glasses", "action.tools.ring-bind-to-glasses"].contains(action.id) && !isEmulator {
                Text("iOS does not expose the lens Bluetooth MAC addresses or programmatic bonding.").font(.caption).foregroundStyle(.secondary)
            }
            if action.id == "action.glassapps.g2-set-whitelist-disabled" { Toggle("Disable whitelist", isOn: $enabled) }
            if ["action.glassapps.r1-health-sport-start", "action.glassapps.r1-health-sport-stop"].contains(action.id) {
                Text("The SDK reads the ring firmware first. Versions 2.5.0.0005 and 2.5.1.0007 do not support this action.").font(.caption).foregroundStyle(.secondary)
            }
            if action.id == "action.glassapps.g2-translate-control" { Toggle("Use glasses audio", isOn: $translateUseAudio) }
            if ["action.settings.g2-set-auto-brightness", "action.settings.g2-set-head-up", "action.settings.g2-set-head-up-calibration", "action.glassapps.g2-even-hub-set-imu", "action.glassapps.g2-translate-send-result"].contains(action.id) {
                Toggle("Enabled", isOn: $enabled)
            }
            if ["action.settings.g2-set-x-coordinate", "action.settings.g2-set-y-coordinate", "action.settings.g2-set-app-page", "action.settings.g2-set-head-up", "action.settings.g2-set-head-up-calibration", "action.settings.g2-set-dominant-hand", "action.settings.g2-set-shortcut-glasses", "action.settings.g2-set-shortcut-ring", "action.ai.g2-even-ai-send-event", "action.glassapps.g2-even-hub-set-imu", "action.glassapps.g2-set-language-index", "action.glassapps.g2-set-dashboard-auto-close", "action.glassapps.g2-translate-control", "action.glassapps.g2-translate-mode-switch", "action.glassapps.g2-teleprompt-control"].contains(action.id) {
                Stepper("Value: \(value)", value: $value, in: 0...valueLimit)
            }
            Button(action.title) {
                if destructive { confirm = true }
                else { run() }
            }
                .disabled(!supported || settingTask != nil)
                .accessibilityIdentifier(action.testID)
            if let settingStatus { Text(settingStatus).font(.caption) }
            if settingTask != nil { Button("Cancel setting request") { settingTask?.cancel() } }
            if !supported {
                Text(unavailableReason)
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .buttonStyle(.borderless)
        .onDisappear { settingTask?.cancel() }
        .confirmationDialog(action.id == "action.settings.g2-restore-factory" ? "Restore the glasses to factory settings?" : "Remove this pairing?", isPresented: $confirm, titleVisibility: .visible) {
            Button(action.title, role: .destructive) { run() }
        } message: { Text(action.id == "action.settings.g2-restore-factory" ? "This erases settings on the glasses." : "You may also need to remove the device in iOS Bluetooth settings.") }
    }

    private var destructive: Bool { action.id == "action.settings.g2-restore-factory" || action.id.contains("unpair") }

    private var unavailableReason: String {
        switch action.id {
        case "action.tools.start-ble-bridge", "action.tools.stop-ble-bridge": "The original ADB BLE bridge is available only on Android."
        case "action.tools.is-notification-listener-enabled": "iOS does not provide access to other apps' notifications."
        default: "Unavailable in this build"
        }
    }

    private var valueLimit: Int {
        switch action.id {
        case "action.settings.g2-set-dominant-hand": 1
        case "action.settings.g2-set-x-coordinate", "action.settings.g2-set-y-coordinate", "action.settings.g2-set-app-page": 10
        case "action.settings.g2-set-shortcut-glasses", "action.settings.g2-set-shortcut-ring": 12
        case "action.settings.g2-set-head-up": 60
        case "action.glassapps.g2-translate-control", "action.glassapps.g2-teleprompt-control": 4
        case "action.glassapps.g2-even-hub-set-imu": 60_000
        default: 255
        }
    }

    private func run() {
        var fields: [String: Any] = [:]
        switch action.id {
        case "action.dashboard.disconnect-ring": client.disconnect(.ring)
        case "action.dashboard.disconnect-g2": client.disconnect(.right); client.disconnect(.left)
        case "action.settings.g2-set-brightness": fields["level"] = brightness
        case "action.settings.g2-set-auto-brightness": fields = ["enabled": enabled, "level": brightness]
        case "action.settings.g2-set-silent-mode": fields["enabled"] = silent
        case "action.settings.g2-set-wear-detection": fields["enabled"] = wear
        case "action.settings.g2-set-x-coordinate", "action.settings.g2-set-y-coordinate": fields["level"] = value
        case "action.settings.g2-set-app-page": fields["page"] = value
        case "action.settings.g2-set-head-up": fields = ["enabled": enabled, "angle": value]
        case "action.settings.g2-set-head-up-calibration": fields = ["enabled": enabled, "calibration": value]
        case "action.settings.g2-set-dominant-hand": fields["hand"] = value
        case "action.settings.g2-set-shortcut-glasses", "action.settings.g2-set-shortcut-ring": fields["application"] = value
        case "action.console.g2-even-hub-show": fields = ["title": title, "body": text]
        case "action.console.g2-even-hub-update": fields["body"] = text
        case "action.ai.g2-even-ai-send-event": fields = ["event": value, "sessionId": 1]
        case "action.glassapps.g2-even-hub-set-imu": fields = ["enabled": enabled, "intervalMs": value]
        case "action.glassapps.g2-set-language-index": fields["index"] = value
        case "action.glassapps.g2-set-dashboard-auto-close": fields["value"] = value
        case "action.glassapps.g2-translate-control": fields = ["command": max(value, 1), "languagePair": translatePair, "useAudio": translateUseAudio]
        case "action.glassapps.g2-translate-mode-switch": fields["mode"] = value
        case "action.glassapps.g2-translate-send-result": fields = ["source": title, "target": text, "endFlag": enabled]
        case "action.glassapps.g2-teleprompt-control": fields["command"] = max(value, 2)
        case "action.glassapps.g2-teleprompt-request-file-list": fields["files"] = [] as [[String: String]]
        case "action.glassapps.g2-navigation-start": fields["destination"] = text
        case "action.glassapps.r1-health-request-daily": fields["firmwareVersion"] = text
        case "action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key": fields["pkey"] = text
        case "action.console.ring-bind-to-glasses", "action.tools.ring-bind-to-glasses": fields["modeled"] = isEmulator
        case "action.glassapps.g2-retry-ring-bind": fields["modeled"] = isEmulator
        case "action.glassapps.g2-set-whitelist-disabled": fields["disabled"] = enabled
        default: break
        }
        if action.id == "action.dashboard.disconnect-ring" || action.id == "action.dashboard.disconnect-g2" { return }
        if ["action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key"].contains(action.id) {
            keyCoordinator.submit(client: client, action: action.id, key: text, emulator: isEmulator)
            text = ""
            return
        }
        guard let data = try? JSONSerialization.data(withJSONObject: fields),
              let payload = String(data: data, encoding: .utf8) else { return }
        if action.id.hasPrefix("action.settings.g2-set-") {
            settingStatus = "Waiting for device acknowledgement…"
            settingTask = Task {
                do {
                    let result = try await client.applySetting(action.id, payload: payload)
                    settingStatus = result.ok ? "\(result.label): acknowledged" : "\(result.label): \(result.error ?? "rejected")"
                } catch is CancellationError { settingStatus = "Setting request cancelled." }
                catch { settingStatus = "Setting request failed: \(error.localizedDescription)" }
                settingTask = nil
            }
        } else { client.performAction(action.id, payload: payload) }
        if ["action.glassapps.ring-set-go-more-pkey", "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key"].contains(action.id) { text = "" }
    }
}
