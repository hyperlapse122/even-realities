import SwiftUI
import EvenRealities
import EvenExampleData

/// The preferences in the form that the SDK keeps for its delivery decisions.
func preferenceFields(_ prefs: NotificationPrefs, emulator: Bool) -> [String: Any] {
    ["enabled": prefs.enabled, "autoDisplay": prefs.autoDisplay, "durationSec": prefs.durationSec,
     "avoidDisturb": prefs.avoidDisturb, "forwardIncoming": false, "emulator": emulator]
}

func allowedKindFields(_ kinds: AllowedKinds) -> [String: Any] {
    ["calendar": kinds.calendar, "call": kinds.calls, "message": kinds.messages, "iosMail": kinds.mail, "enabled": kinds.apps]
}

@MainActor
private func perform(_ client: EvenRealitiesClient, _ action: String, _ fields: [String: Any]) {
    guard let data = try? JSONSerialization.data(withJSONObject: fields) else { return }
    client.performAction(action, payload: String(decoding: data, as: UTF8.self))
}

/// What happened to the saved tool choices. A failure stays visible on every screen that edits them.
struct SavedToolsStatus: View {
    @ObservedObject var store: LocalFeatureStore
    var body: some View {
        if store.storageStatus == .corrupt || store.storageStatus == .error {
            Text(store.storageText).foregroundStyle(.red).accessibilityIdentifier("tools-storage-error")
        }
    }
}

struct ToolsStorageSection: View {
    @ObservedObject var store: LocalFeatureStore
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        Section("Saved tools") {
            Text(store.storageText)
                .foregroundStyle(store.storageStatus == .corrupt || store.storageStatus == .error ? Color.red : .primary)
                .accessibilityIdentifier("tools-storage")
            LabeledContent("Notes", value: "\(store.notes.count)")
            LabeledContent("Quicklist items", value: "\(store.items.count)")
        }
        FileServiceSection(json: client.notificationSnapshotJSON())
    }
}

struct NotificationPreferencesSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var store: LocalFeatureStore
    let emulator: Bool

    private func binding<Value>(_ key: WritableKeyPath<NotificationPrefs, Value>) -> Binding<Value> {
        Binding(get: { store.tools.prefs[keyPath: key] }, set: { value in
            store.updateTools { $0.prefs[keyPath: key] = value }
            perform(client, "action.tools.update-notification-prefs", preferenceFields(store.tools.prefs, emulator: emulator))
        })
    }

    var body: some View {
        Section("Notification preferences") {
            Toggle("Send notifications to glasses", isOn: binding(\.enabled)).accessibilityIdentifier("action-tools-update-notification-prefs")
            Toggle("Show on the glasses right away", isOn: binding(\.autoDisplay)).accessibilityIdentifier("tools-pref-auto-display")
            Stepper("Display time: \(store.tools.prefs.durationSec) s", value: binding(\.durationSec), in: NotificationPrefs.durations)
                .accessibilityIdentifier("tools-pref-duration")
            Toggle("Follow Do not disturb", isOn: binding(\.avoidDisturb)).accessibilityIdentifier("tools-pref-avoid-disturb")
            SavedToolsStatus(store: store)
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("These choices are saved on this phone and apply to the samples that you send. iOS cannot read notifications from other apps.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        Section("Other apps") {
            Text("Automatic forwarding from other apps is unavailable. iOS does not let an app read their notifications.")
                .accessibilityIdentifier("action-tools-is-notification-listener-enabled")
        }
    }
}

/// The original bridge drives adb on Android, so this phone can only say that it is stopped.
struct AdbBridgeSection: View {
    var body: some View {
        Section("ADB BLE bridge") {
            LabeledContent("Status", value: "Stopped").accessibilityIdentifier("tools-bridge-state")
            Text("The ADB BLE bridge needs Android. This phone connects directly over Bluetooth or to the firmware emulator.")
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("tools-bridge-unavailable")
        }
    }
}

struct SendTextSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var title = ""
    @State private var bodyText = ""
    var body: some View {
        Section("Send text to glasses") {
            TextField("Title", text: $title).accessibilityIdentifier("tools-text-title")
            TextField("Text", text: $bodyText, axis: .vertical).lineLimit(2...6).accessibilityIdentifier("tools-text-body")
            Button("Show on glasses") { showOnGlasses(client, title: title, body: bodyText) }
                .disabled(bodyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("action-tools-send-text-to-glasses")
            if let error = client.error { Text(error).foregroundStyle(.red) }
        }
    }
}

struct MockTranslateSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var store: LocalFeatureStore
    @State private var input = "How is the weather today?"
    @State private var target = ""
    @State private var error: String?
    var body: some View {
        Section("Sample translation") {
            TextField("Text", text: $input, axis: .vertical).accessibilityIdentifier("tools-translate-input")
            TextField("Target language code", text: $target).textInputAutocapitalization(.never).autocorrectionDisabled()
                .accessibilityIdentifier("tools-translate-target")
            Button("Translate") {
                let language = target.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                guard !language.isEmpty else { error = "Enter a target language."; return }
                store.updateTools { $0.translation = SavedTranslation(target: language, output: mockTranslate(text: input, targetLang: language)) }
                error = nil
            }.accessibilityIdentifier("action-tools-mock-translate")
            if let saved = store.tools.translation {
                Text("\(saved.target.uppercased()): \(saved.output)").textSelection(.enabled).accessibilityIdentifier("tools-translation-result")
                Button("Show on glasses") { showOnGlasses(client, title: "Translate (\(saved.target))", body: saved.output) }
                    .accessibilityIdentifier("tools-translation-show-glasses")
            }
            SavedToolsStatus(store: store)
            if let error = error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("This uses sample translations, not an AI model.").font(.footnote).foregroundStyle(.secondary)
        }
        .onAppear { if target.isEmpty { target = store.tools.translation?.target ?? "ja" } }
    }
}

struct MockBriefingSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var store: LocalFeatureStore
    @State private var city = ""
    @State private var condition = ""
    @State private var temperature = 0
    @State private var error: String?
    @State private var eventTitle = ""
    @State private var eventTime = ""
    @State private var eventLocation = ""

    private var weather: SampleWeather { store.tools.weather }
    private var briefing: String {
        mockBriefingText(weather: MockWeather(city: weather.city, condition: weather.condition, tempC: Int32(clamping: weather.temperature)),
                         events: store.tools.events.map { MockCalendarEvent(title: $0.title, time: $0.time) })
    }
    private func fill() { city = weather.city; condition = weather.condition; temperature = weather.temperature }
    private func attempt(_ change: (inout ToolsValues) throws -> Void) -> Bool {
        do { try store.updateTools(change); error = nil; return true }
        catch { self.error = error.localizedDescription; return false }
    }

    var body: some View {
        Section("Sample briefing") {
            TextField("City", text: $city).accessibilityIdentifier("tools-weather-city")
            TextField("Conditions", text: $condition).accessibilityIdentifier("tools-weather-condition")
            Stepper("Temperature: \(temperature) °C", value: $temperature, in: -80...80).accessibilityIdentifier("tools-weather-temp")
            Button("Save weather") { _ = attempt { try $0.setWeather(city: city, condition: condition, temperature: temperature) } }
                .accessibilityIdentifier("tools-set-weather")
            TextField("Event title", text: $eventTitle).accessibilityIdentifier("tools-event-title")
            TextField("Event time", text: $eventTime).accessibilityIdentifier("tools-event-time")
            TextField("Event location", text: $eventLocation).accessibilityIdentifier("tools-event-location")
            Button("Add event") {
                if attempt({ try $0.addEvent(title: eventTitle, time: eventTime, location: eventLocation) }) {
                    eventTitle = ""; eventTime = ""; eventLocation = ""
                }
            }.accessibilityIdentifier("tools-add-event")
            ForEach(Array(store.tools.events.enumerated()), id: \.offset) { index, event in
                HStack {
                    Text([event.time, event.title, event.location].filter { !$0.isEmpty }.joined(separator: " · "))
                    Spacer()
                    Button("Delete", role: .destructive) { store.updateTools { $0.events.remove(at: index) } }
                        .accessibilityLabel("Delete \(event.title)").accessibilityIdentifier("tools-remove-event-\(index)")
                }
            }
            Button("Refresh sample data") {
                store.updateTools { $0.weather = .sample; $0.events = SampleEvent.samples }
                fill(); error = nil
            }.accessibilityIdentifier("action-tools-mock-refresh-briefing")
            Text(briefing).accessibilityIdentifier("tools-weather-summary")
            Button("Show on glasses") { showOnGlasses(client, title: "Today's briefing", body: briefing) }
                .accessibilityIdentifier("action-tools-mock-show-briefing")
            SavedToolsStatus(store: store)
            if let error = error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("Weather and events are sample data, saved on this phone.").font(.footnote).foregroundStyle(.secondary)
        }
        .onAppear(perform: fill)
    }
}

/// What the SDK knows about the list on the glasses.
struct WhitelistStatus {
    let transfer: String
    let checksum: String
    let check: String

    init(json: String) {
        let state = (try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any]) ?? [:]
        let error = (state["settingsError"] as? String).flatMap { $0.isEmpty ? nil : " (\($0))" } ?? ""
        transfer = "Transfer: \((state["fileService"] as? [String: Any])?["status"] as? String ?? "none yet")\(error)"
        checksum = "List checksum: \((state["whitelistCrc"] as? NSNumber).map { "0x" + String($0.uint32Value, radix: 16) } ?? "none yet")"
        // The glasses answer 1 or 3 when they need the file, and the SDK then sends it again.
        let answer = switch (state["whitelistStatus"] as? NSNumber)?.int64Value {
        case nil: "not done yet"
        case 1: "the glasses had no list, so it was sent again"
        case 2: "the lists match"
        case 3: "the lists differed, so it was sent again"
        case let code?: "answered with code \(code)"
        }
        check = "Check on the glasses: \(answer)"
    }
}

struct WhitelistSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var store: LocalFeatureStore
    let emulator: Bool
    @State private var appID = ""
    @State private var appName = ""
    @State private var error: String?
    private var ready: Bool { client.snapshot.ready(.g2Right) }

    /// The list is saved first, so it survives a failed transfer.
    private func change(_ edit: (inout ToolsValues) throws -> Void) -> Bool {
        do { try store.updateTools(edit); error = nil }
        catch { self.error = error.localizedDescription; return false }
        if ready { send() }
        return true
    }
    private func send() {
        var fields = allowedKindFields(store.tools.allowedKinds)
        fields["apps"] = store.tools.allowedApps.map { ["id": $0.id, "name": $0.name] }
        fields["whitelistDisabled"] = store.tools.whitelistDisabled
        perform(client, "action.glassapps.g2-push-notification-settings", fields)
    }
    private func kind(_ key: WritableKeyPath<AllowedKinds, Bool>) -> Binding<Bool> {
        Binding(get: { store.tools.allowedKinds[keyPath: key] }, set: { value in store.updateTools { $0.allowedKinds[keyPath: key] = value } })
    }

    var body: some View {
        let status = WhitelistStatus(json: client.notificationSnapshotJSON())
        Section {
            Text(status.transfer).accessibilityIdentifier("tools-file-status")
            Text(status.checksum).accessibilityIdentifier("tools-whitelist-crc")
            Text(status.check).accessibilityIdentifier("tools-whitelist-status")
            Button("Check the list on the glasses") {
                // Unchanged settings make the SDK compare the lists and upload only when the glasses need it.
                perform(client, "action.tools.update-notification-prefs", preferenceFields(store.tools.prefs, emulator: emulator))
            }.disabled(!ready).accessibilityIdentifier("tools-request-whitelist-info")
            if !ready { Text("Connect the right lens to check or send the list.").font(.caption).foregroundStyle(.secondary) }
        } header: { Text("Allowed apps on the glasses") }
        Section {
            Toggle("Apps enabled", isOn: kind(\.apps))
            Toggle("Calendar", isOn: kind(\.calendar))
            Toggle("Calls", isOn: kind(\.calls))
            Toggle("Messages", isOn: kind(\.messages))
            Toggle("iOS Mail", isOn: kind(\.mail))
            TextField("App identifier", text: $appID).textInputAutocapitalization(.never).autocorrectionDisabled()
                .accessibilityIdentifier("tools-whitelist-id-input")
            TextField("Display name (optional)", text: $appName).accessibilityIdentifier("tools-whitelist-name-input")
            Button("Add app") {
                if change({ try $0.allow(id: appID, name: appName) }) { appID = ""; appName = "" }
            }.accessibilityIdentifier("tools-whitelist-add")
            ForEach(Array(store.tools.allowedApps.enumerated()), id: \.element.id) { index, app in
                HStack {
                    VStack(alignment: .leading) { Text(app.name); Text(app.id).font(.caption).foregroundStyle(.secondary) }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier(index == 0 ? "action-tools-g2-whitelist-apps" : "tools-whitelist-app-\(app.id)")
                    Spacer()
                    Button("Remove", role: .destructive) { _ = change { $0.allowedApps.removeAll { $0.id == app.id } } }
                        .accessibilityLabel("Remove \(app.name)").accessibilityIdentifier("tools-whitelist-remove-\(app.id)")
                }
            }
            Button("Reset to defaults") { _ = change { $0.allowedApps = AllowedApp.defaults } }
                .accessibilityIdentifier("action-tools-g2-reset-whitelist-apps")
            Button("Send settings to glasses", action: send).disabled(!ready)
                .accessibilityIdentifier("action-glassapps-g2-push-notification-settings")
            Toggle("Turn off the filter on the glasses", isOn: Binding(get: { store.tools.whitelistDisabled }, set: { value in store.updateTools { $0.whitelistDisabled = value } }))
                .accessibilityIdentifier("whitelist-disabled")
            Button("Send filter state") {
                perform(client, "action.glassapps.g2-set-whitelist-disabled", ["disabled": store.tools.whitelistDisabled])
            }.accessibilityIdentifier("action-glassapps-g2-set-whitelist-disabled")
            SavedToolsStatus(store: store)
            if let error = error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("The list is saved on this phone. A change is sent when the right lens is ready. iOS cannot read other apps’ notifications.")
                .font(.footnote).foregroundStyle(.secondary)
        } header: { Text("Allowed apps") }
    }
}
