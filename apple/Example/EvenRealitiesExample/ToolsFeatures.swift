import SwiftUI
import EvenRealities

struct NotificationPreferencesSection: View {
    @SwiftUI.AppStorage("notificationEnabled") private var enabled = true
    @SwiftUI.AppStorage("notificationAutoDisplay") private var autoDisplay = true
    @SwiftUI.AppStorage("notificationDuration") private var duration = 8
    @SwiftUI.AppStorage("notificationAvoidDisturb") private var avoidDisturb = false

    var body: some View {
        Section("Notification preferences on this phone") {
            Toggle("Enabled", isOn: $enabled)
            Toggle("Display automatically", isOn: $autoDisplay)
            Stepper("Display duration: \(duration) seconds", value: $duration, in: 3...30)
            Toggle("Avoid disturbing", isOn: $avoidDisturb)
            Text("These preferences are stored locally. Syncing them to the glasses is not yet available. iOS cannot read notifications from other apps.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        .accessibilityIdentifier("action-tools-update-notification-prefs")
    }
}

struct SendTextSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var title = ""
    @State private var bodyText = ""
    var body: some View {
        Section("Send text to glasses") {
            TextField("Title", text: $title)
            TextField("Text", text: $bodyText, axis: .vertical).lineLimit(2...6)
            Button("Show on glasses") { showOnGlasses(client, title: title, body: bodyText) }
                .disabled(bodyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("action-tools-send-text-to-glasses")
            if let error = client.error { Text(error).foregroundStyle(.red) }
        }
    }
}

struct MockTranslateSection: View {
    @SwiftUI.AppStorage("mockTranslationInput") private var input = ""
    @SwiftUI.AppStorage("mockTranslationTarget") private var target = "ja"
    @SwiftUI.AppStorage("mockTranslationOutput") private var output = ""
    @State private var error: String?
    var body: some View {
        Section("Sample translation") {
            TextField("Text", text: $input, axis: .vertical)
            TextField("Target language code", text: $target).textInputAutocapitalization(.never)
            Button("Translate") {
                let language = target.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                guard !language.isEmpty else { error = "Enter a target language."; return }
                output = mockTranslate(text: input, targetLang: language)
                error = nil
            }.accessibilityIdentifier("action-tools-mock-translate")
            if !output.isEmpty { Text(output).textSelection(.enabled) }
            if let error { Text(error).foregroundStyle(.red) }
            Text("This uses sample translations, not an AI model.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct MockBriefingSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @SwiftUI.AppStorage("mockWeatherCity") private var city = "Seoul"
    @SwiftUI.AppStorage("mockWeatherCondition") private var condition = "Sunny"
    @SwiftUI.AppStorage("mockWeatherTemperature") private var temperature = 22
    @SwiftUI.AppStorage("mockBriefingEvents") private var encodedEvents = "[]"
    @State private var draftCity = ""
    @State private var draftCondition = ""
    @State private var draftTemperature = 22
    @State private var error: String?
    @State private var eventTitle = ""
    @State private var eventTime = ""
    private var events: [BriefingEvent] { (try? JSONDecoder().decode([BriefingEvent].self, from: Data(encodedEvents.utf8))) ?? [] }
    private var briefing: String {
        mockBriefingText(weather: MockWeather(city: city, condition: condition, tempC: Int32(clamping: temperature)),
                         events: events.map { MockCalendarEvent(title: $0.title, time: $0.time) })
    }
    private func save(_ events: [BriefingEvent]) {
        if let data = try? JSONEncoder().encode(events), let json = String(data: data, encoding: .utf8) { encodedEvents = json }
    }
    var body: some View {
        Section("Sample briefing") {
            TextField("City", text: $draftCity)
            TextField("Conditions", text: $draftCondition)
            Stepper("Temperature: \(draftTemperature) °C", value: $draftTemperature, in: -80...80)
            Button("Save weather") {
                let newCity = draftCity.trimmingCharacters(in: .whitespacesAndNewlines)
                let newCondition = draftCondition.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !newCity.isEmpty && !newCondition.isEmpty else { error = "Weather city and condition are required."; return }
                city = newCity; condition = newCondition; temperature = draftTemperature; error = nil
            }
            TextField("Event title", text: $eventTitle)
            TextField("Event time", text: $eventTime)
            Button("Add event") {
                let title = eventTitle.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !title.isEmpty else { return }
                save(events + [BriefingEvent(title: title, time: eventTime.trimmingCharacters(in: .whitespacesAndNewlines))])
                eventTitle = ""; eventTime = ""
            }
            ForEach(Array(events.enumerated()), id: \.offset) { index, event in
                HStack { Text("\(event.time) \(event.title)"); Spacer(); Button("Delete", role: .destructive) { var next = events; next.remove(at: index); save(next) } }
            }
            Button("Refresh sample data") {
                city = "Seoul"; condition = "Sunny"; temperature = 22
                draftCity = city; draftCondition = condition; draftTemperature = temperature; error = nil
                save([BriefingEvent(title: "Design review", time: "10:00-11:00"), BriefingEvent(title: "Lunch walk", time: "12:30-13:00"), BriefingEvent(title: "Development meeting", time: "15:00-16:00")])
            }.accessibilityIdentifier("action-tools-mock-refresh-briefing")
            Text(briefing)
            Button("Show on glasses") { showOnGlasses(client, title: "Today's briefing", body: briefing) }
                .accessibilityIdentifier("action-tools-mock-show-briefing")
            if let error = error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("Weather and events are sample data, saved on this phone.").font(.footnote).foregroundStyle(.secondary)
        }
        .onAppear { draftCity = city; draftCondition = condition; draftTemperature = temperature }
    }
}

private struct BriefingEvent: Codable { let title: String; let time: String }

struct WhitelistSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @SwiftUI.AppStorage("whitelistApps") private var stored = ""
    @SwiftUI.AppStorage("whitelistCalendar") private var calendar = true
    @SwiftUI.AppStorage("whitelistCall") private var call = true
    @SwiftUI.AppStorage("whitelistMessage") private var message = true
    @SwiftUI.AppStorage("whitelistMail") private var mail = true
    @SwiftUI.AppStorage("whitelistEnabled") private var enabled = true
    @State private var appID = ""
    @State private var appName = ""
    @State private var error: String?
    private let defaults = [WhitelistEntry(id: "com.android.even_calendar", name: "Calendar"), WhitelistEntry(id: "com.android.even_phone", name: "Phone"), WhitelistEntry(id: "com.android.even_sms", name: "Messages"), WhitelistEntry(id: "com.google.android.gm", name: "Gmail"), WhitelistEntry(id: "com.kakao.talk", name: "KakaoTalk"), WhitelistEntry(id: "dev.h82.evenrealities.example", name: "EvenRealities")]
    private var apps: [WhitelistEntry] { stored.isEmpty ? defaults : ((try? JSONDecoder().decode([WhitelistEntry].self, from: Data(stored.utf8))) ?? []) }
    private var ready: Bool { client.snapshot.links.contains { $0.role == .g2Right && $0.phase == .ready } }
    private func save(_ entries: [WhitelistEntry]) {
        if let data = try? JSONEncoder().encode(entries), let json = String(data: data, encoding: .utf8) { stored = json }
        if ready { send(entries) }
    }
    private func send(_ entries: [WhitelistEntry]) {
        let fields: [String: Any] = ["apps": entries.map { ["id": $0.id, "name": $0.name] }, "calendar": calendar, "call": call, "message": message, "iosMail": mail, "enabled": enabled]
        guard let data = try? JSONSerialization.data(withJSONObject: fields), let json = String(data: data, encoding: .utf8) else { return }
        client.performAction("action.glassapps.g2-push-notification-settings", payload: json)
    }
    var body: some View {
        Section("Allowed apps") {
            Toggle("Apps enabled", isOn: $enabled)
            Toggle("Calendar", isOn: $calendar)
            Toggle("Calls", isOn: $call)
            Toggle("Messages", isOn: $message)
            Toggle("iOS Mail", isOn: $mail)
            TextField("App identifier", text: $appID).textInputAutocapitalization(.never).autocorrectionDisabled()
            TextField("Display name (optional)", text: $appName)
            Button("Add app") {
                let id = appID.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !id.isEmpty else { error = "Enter an app identifier."; return }
                guard !apps.contains(where: { $0.id == id }) else { error = "This app is already listed."; return }
                guard apps.count < 60 else { error = "The list is limited to 60 apps."; return }
                let name = appName.trimmingCharacters(in: .whitespacesAndNewlines)
                save(apps + [WhitelistEntry(id: id, name: name.isEmpty ? id : name)])
                appID = ""; appName = ""; error = nil
            }
            ForEach(apps) { app in
                HStack { VStack(alignment: .leading) { Text(app.name); Text(app.id).font(.caption).foregroundStyle(.secondary) }; Spacer(); Button("Remove", role: .destructive) { save(apps.filter { $0.id != app.id }) } }
            }
            Button("Reset to defaults") { save(defaults); error = nil }
                .accessibilityIdentifier("action-tools-g2-reset-whitelist-apps")
            Button("Send settings to glasses") { send(apps) }.disabled(!ready)
            if let error = error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("The list is stored on this phone. Changes request a transfer when the right lens is ready; a request does not confirm acceptance. iOS cannot read other apps’ notifications.")
                .font(.footnote).foregroundStyle(.secondary)
        }.accessibilityIdentifier("action-tools-g2-whitelist-apps")
    }
}

private struct WhitelistEntry: Codable, Identifiable { let id: String; let name: String }
