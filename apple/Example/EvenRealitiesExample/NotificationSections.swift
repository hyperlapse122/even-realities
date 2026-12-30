import SwiftUI
import EvenRealities
import EvenExampleData

struct NotificationSampleSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var history: NotificationHistory
    let emulator: Bool
    @State private var appName = "Message"
    @State private var title = ""
    @State private var message = ""
    @State private var status = ""
    @SwiftUI.AppStorage("notificationEnabled") private var enabled = true
    @SwiftUI.AppStorage("notificationAutoDisplay") private var autoDisplay = true
    @SwiftUI.AppStorage("notificationDuration") private var duration = 8
    var body: some View {
        Section("Send sample to glasses") {
            TextField("App name", text: $appName)
            TextField("Title", text: $title)
            TextField("Message", text: $message, axis: .vertical)
            Button("Send sample notification") {
                guard let saved = history.add(appName: appName, title: title, subtitle: "", message: message) else { return }
                let fields: [String: Any] = ["id": saved.id, "timeMs": saved.timeMs, "appName": saved.appName,
                    "title": saved.title, "subtitle": saved.subtitle, "message": saved.message,
                    "emulator": emulator, "autoDisplay": enabled && autoDisplay, "durationSec": duration]
                guard let data = try? JSONSerialization.data(withJSONObject: fields), let payload = String(data: data, encoding: .utf8) else { return }
                client.performAction("action.tools.send-sample-notification", payload: payload)
                status = "Saved locally. Check SDK status for delivery."
            }.accessibilityIdentifier("action-tools-send-sample-notification")
            if !status.isEmpty { Text(status) }
            if let id = client.snapshot.notificationId { LabeledContent("SDK notification \(id)", value: client.snapshot.notificationStatus) }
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
