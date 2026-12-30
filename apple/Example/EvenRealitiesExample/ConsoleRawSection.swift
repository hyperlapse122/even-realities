import SwiftUI
import EvenRealities

struct ConsoleRawSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var hex = ""
    @State private var inputError: String?
    @State private var status: String?
    @State private var sending = false

    var body: some View {
        Section("Raw GATT") {
            TextField("Hexadecimal bytes", text: $hex, axis: .vertical)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .accessibilityIdentifier("console-raw-hex-input")
            Button("Send to G2") { send(role: .right) }.disabled(sending)
                .accessibilityIdentifier("action-console-g2-send-raw")
            Button("Send to R1") { send(role: .ring) }.disabled(sending)
                .accessibilityIdentifier("action-console-ring-send-raw")
            if let status { Text(status).accessibilityIdentifier("console-raw-status") }
            if let inputError { Text(inputError).foregroundStyle(.red) }
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("Send only frames intended for your device. Raw traffic may contain sensitive data.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        Section("Discovered GATT") {
            if client.discoveredGatt.isEmpty { Text("No service inventory is available.").foregroundStyle(.secondary) }
            ForEach([EvenRealities.DeviceRole.right, .left, .ring], id: \.self) { role in
                if let inventory = client.discoveredGatt[role] {
                    Text(role.title).font(.headline)
                    ForEach(inventory.keys.sorted(), id: \.self) { service in
                        Text(service).font(.caption.monospaced())
                        ForEach((inventory[service] ?? []).sorted(), id: \.self) { characteristic in
                            Text(characteristic).font(.caption2.monospaced()).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
        Section("Received events") {
            LabeledContent("Count", value: "\(client.events.count)")
                .accessibilityElement(children: .ignore).accessibilityLabel("Count").accessibilityValue("\(client.events.count)")
                .accessibilityIdentifier("console-event-count")
            Button("Clear events") { client.clearEvents() }
                .accessibilityIdentifier("action-console-clear-logs")
            ShareLink("Share event summary", item: eventSummary)
            Text("Payloads are omitted from this view.").font(.footnote).foregroundStyle(.secondary)
            ConsoleLogRows(client: client)
        }
    }

    private var eventSummary: String {
        consoleEventSummary(events: client.events)
    }

    private func send(role: EvenRealities.DeviceRole) {
        status = nil
        let data: Data
        do { data = try parseConsoleHex(input: hex) }
        catch {
            inputError = "Enter complete hexadecimal bytes separated by spaces, tabs, or line breaks."
            return
        }
        inputError = nil
        let characteristic = role == .ring ? "bae80012-4f05-4503-8e65-3af1f7329d1f" : "00002760-08c2-11e1-9073-0e8ac72e5401"
        sending = true
        Task {
            do {
                try await client.sendRawConfirmed(role: role, characteristic: characteristic, data: data)
                status = "Write confirmed by the transport."
            } catch { inputError = "The write failed: \(error.localizedDescription)" }
            sending = false
        }
    }
}
