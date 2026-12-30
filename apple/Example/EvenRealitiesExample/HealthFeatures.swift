import Foundation
import SwiftUI
import EvenRealities

struct HealthRecord: Codable, Identifiable {
    let id: UUID
    let time: Date
    let metric: String
    let summary: String
    let values: [String: UInt64]
}

@MainActor
final class HealthFeatures: ObservableObject {
    @Published private(set) var records: [HealthRecord] = []
    @Published private(set) var error: String?
    private let url: URL
    private var writable = true
    private var savedRecords: [HealthRecord] = []
    private let metrics: Set<String> = ["heartRate", "spo2", "temperature", "hrv", "activity", "sleep", "sportCtrl", "sportRunData", "vivo", "sportState"]

    init(filename: String) {
        url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(filename)
        do { records = try JSONDecoder().decode([HealthRecord].self, from: Data(contentsOf: url)); savedRecords = records }
        catch let failure as NSError where failure.domain == NSCocoaErrorDomain && failure.code == NSFileReadNoSuchFileError {}
        catch { writable = false; self.error = "Could not load health history: \(error.localizedDescription)" }
    }

    func accept(_ event: ProtocolEvent) {
        guard writable else { return }
        guard event.role == .r1, let summary = try? decodeR1Health(frame: event.payload, allowHeuristics: false), metrics.contains(summary.metric) else { return }
        records.append(HealthRecord(id: UUID(), time: Date(), metric: summary.metric, summary: summary.summary, values: summary.values))
        if records.count > 1000 { records.removeFirst(records.count - 1000) }
        save()
    }

    func clear() { guard writable else { return }; records.removeAll(); save() }

    private func save() {
        do { try JSONEncoder().encode(records).write(to: url, options: [.atomic, .completeFileProtection]); savedRecords = records; error = nil }
        catch { records = savedRecords; self.error = "Could not save health history: \(error.localizedDescription)" }
    }
}

struct HealthSection: View {
    @ObservedObject var health: HealthFeatures
    @State private var confirmClear = false

    var body: some View {
        Section("Health history on this phone") {
            if health.records.isEmpty { Text("No health frames received yet.").foregroundStyle(.secondary) }
            ForEach(health.records.suffix(30).reversed()) { record in
                VStack(alignment: .leading) {
                    Text(record.metric).font(.headline)
                    Text(record.summary).font(.subheadline)
                    Text(record.time, style: .date).font(.caption).foregroundStyle(.secondary)
                }
            }
            if !health.records.isEmpty { Button("Clear health history", role: .destructive) { confirmClear = true } }
            if let error = health.error { Text(error).foregroundStyle(.red) }
            Text("These device records are not medical advice. Hardware and emulator histories are kept separately.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        .confirmationDialog("Clear health history on this phone?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Clear history", role: .destructive) { health.clear() }
        }
    }
}
