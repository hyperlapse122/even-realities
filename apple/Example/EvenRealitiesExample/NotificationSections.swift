import SwiftUI
import EvenRealities
import EvenExampleData

struct NotificationPreset: Identifiable {
    let id: String
    let app: String
    let title: String
    let message: String
    static let all = [
        NotificationPreset(id: "tools-quick-notif-delivery", app: "Delivery", title: "Shipment started", message: "Your order has started shipping."),
        NotificationPreset(id: "tools-quick-notif-kakao", app: "KakaoTalk", title: "Alex Kim", message: "Are you free this evening?"),
        NotificationPreset(id: "tools-quick-notif-calendar", app: "Calendar", title: "Design review 10:00", message: "Starts at 10:00 in meeting room A."),
        NotificationPreset(id: "tools-quick-notif-weather", app: "Weather", title: "Clear today 22°C", message: "It will be cool this evening."),
    ]
}

func sampleNotificationFields(_ saved: LocalNotification, tools: ToolsValues, emulator: Bool) -> [String: Any] {
    var fields = preferenceFields(tools.prefs, emulator: emulator)
    fields.merge(["id": saved.id, "timeMs": saved.timeMs, "appName": saved.appName, "title": saved.title, "subtitle": saved.subtitle,
                  "message": saved.message, "preferences": allowedKindFields(tools.allowedKinds),
                  "apps": tools.allowedApps.map { ["id": $0.id, "name": $0.name] }]) { $1 }
    return fields
}

struct NotificationSampleSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var store: LocalFeatureStore
    @ObservedObject var history: NotificationHistory
    let emulator: Bool
    @State private var appName = "Message"
    @State private var title = ""
    @State private var message = ""
    @State private var status = ""

    private func send(app: String, title: String, message: String) {
        guard let saved = history.add(appName: app, title: title, subtitle: "", message: message),
              let data = try? JSONSerialization.data(withJSONObject: sampleNotificationFields(saved, tools: store.tools, emulator: emulator)) else { return }
        client.performAction("action.tools.send-sample-notification", payload: String(decoding: data, as: UTF8.self))
        status = "Saved locally. Check SDK status for delivery."
    }

    var body: some View {
        Section("Send sample to glasses") {
            TextField("App name", text: $appName).accessibilityIdentifier("tools-notif-app")
            TextField("Title", text: $title).accessibilityIdentifier("tools-notif-title")
            TextField("Message", text: $message, axis: .vertical).accessibilityIdentifier("tools-notif-message")
            Button("Send sample notification") { send(app: appName, title: title, message: message) }
                .accessibilityIdentifier("action-tools-send-sample-notification")
            ForEach(NotificationPreset.all) { preset in
                Button("Send \(preset.app) sample") { send(app: preset.app, title: preset.title, message: preset.message) }
                    .accessibilityIdentifier(preset.id)
            }
            if !status.isEmpty { Text(status).accessibilityIdentifier("tools-notif-delivery") }
            if let id = client.snapshot.notificationId { LabeledContent("SDK notification \(id)", value: client.snapshot.notificationStatus).accessibilityIdentifier("tools-notif-status") }
            if let error = history.error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("iOS cannot read notifications from other apps. This action sends only the sample entered here.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct RecentNotificationsSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var history: NotificationHistory
    var body: some View {
        Section("Recent sample notifications") {
            if history.entries.isEmpty { Text("No saved sample notifications.").foregroundStyle(.secondary) }
            ForEach(history.entries) { entry in
                VStack(alignment: .leading) {
                    Text(entry.appName).font(.headline)
                    if !entry.title.isEmpty { Text(entry.title) }
                    Text(entry.message)
                    Button("Dismiss") {
                        history.remove(entry.id)
                        guard history.error == nil else { return }
                        client.performAction("action.tools.dismiss-notification", payload: "{\"id\":\(entry.id)}")
                    }.accessibilityIdentifier("action-tools-dismiss-notification")
                }
            }
            Button("Clear saved list", role: .destructive) {
                history.clear()
                if history.error == nil { client.performAction("action.tools.clear-recent-notifications") }
            }.disabled(history.entries.isEmpty).accessibilityIdentifier("action-tools-clear-recent-notifications")
            if let error = history.error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("This list contains only samples saved by this app. Device dismissal is a request until confirmed.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}
