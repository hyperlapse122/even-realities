import Foundation
import SwiftUI
import UniformTypeIdentifiers
import EvenRealities
import EvenRealitiesCore

@MainActor
final class GoMoreFeatures: ObservableObject {
    @Published private(set) var count: UInt32 = 0
    @Published private(set) var summary = "No RAW analysis yet."
    @Published private(set) var error: String?
    @Published private(set) var syntheticJSON: String?
    @Published private(set) var syntheticNights: [String] = []
    @Published private(set) var presentation: HealthHistory?
    /// Grows with every stored frame, also after the store reaches its limit.
    @Published private(set) var received = 0
    /// Oldest first.
    @Published private(set) var sports: [String] = []
    var canRetryPersistence: Bool { writable && needsRetry }
    private let source: HealthSource
    private let storage: EvenRealitiesCore.AppStorage?
    private var writable = true
    private var needsRetry = false

    convenience init(storage: EvenRealitiesCore.AppStorage?, filename: String, source: HealthSource) {
        let directory = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        self.init(storage: storage, legacy: directory.appendingPathComponent(filename), directory: directory, source: source)
    }
    convenience init(url: URL, source: String = "test") {
        let directory = url.appendingPathExtension("storage")
        let storage = try? EvenRealitiesCore.AppStorage(directory: directory.path)
        self.init(storage: storage, legacy: url, directory: directory, source: source == "renode" ? .renode : .hardware)
    }
    private init(storage: EvenRealitiesCore.AppStorage?, legacy: URL, directory: URL, source: HealthSource) {
        self.storage = storage
        self.source = source
        do {
            guard let storage else { throw CocoaError(.fileWriteUnknown) }
            try Self.migrateLegacy(legacy, directory: directory, source: source)
            try storage.initializeHealth(source: source)
            count = try storage.healthCount(source: source)
        } catch { writable = false; self.error = "Could not load RAW history: \(error.localizedDescription)" }
    }

    func accept(_ event: ProtocolEvent) {
        guard writable, let storage, event.role == .r1 else { return }
        let frame: GoMoreFrame
        do {
            let offset = Int32(TimeZone.current.secondsFromGMT() / 60)
            frame = try goMoreFrameFromWire(data: event.payload, epochMs: event.receivedAtMs, offsetMinutes: offset)
        } catch { self.error = "Could not decode R1 RAW frame: \(error.localizedDescription)"; return }
        guard frame.moduleWire == 2 || frame.moduleWire == 3 else { return }
        do {
            try storage.appendHealth(source: source, frame: frame)
            count = try storage.healthCount(source: source); needsRetry = false; error = nil; received += 1
        } catch {
            count = (try? storage.healthCount(source: source)) ?? count
            needsRetry = true
            self.error = "RAW frame retained in memory but not saved: \(error.localizedDescription)"
        }
    }
    func analyze(ring: LinkSnapshot? = nil) {
        do {
            let frames = try frames()
            let health = try observed()
            presentation = try presentR1Health(health: health, rawCount: count, frames: frames, ring: ring)
            sports = health.sportSessions.map { goMoreSportLine(sport: $0) }
            summary = health.summary; error = nil
        }
        catch { self.error = "Could not analyze RAW history: \(error.localizedDescription)" }
    }
    /// Refreshes the readings without replacing the result of an analysis.
    func present(ring: LinkSnapshot?) {
        do { presentation = try presentR1Health(health: observed(), rawCount: count, frames: frames(), ring: ring) }
        catch { self.error = "Could not read RAW history: \(error.localizedDescription)" }
    }
    func syntheticDemo(seed: String) {
        do {
            let now = Int64(Date().timeIntervalSince1970 * 1000)
            let frames = try frames(), offset = Int32(TimeZone.current.secondsFromGMT() / 60)
            syntheticJSON = goMoreSyntheticDemoJson(nowSec: now / 1000, seed: seed, frames: frames, offsetMinutes: offset, generatedAtMs: now)
            syntheticNights = goMoreSyntheticDemo(nowSec: now / 1000, seed: seed, frames: frames, offsetMinutes: offset).sleepNights.map { goMoreSleepLine(night: $0) }
            error = nil
        } catch { self.error = "Could not create synthetic demo: \(error.localizedDescription)" }
    }
    func rawExport() -> String? {
        do {
            guard writable, let value = try storage?.exportHealth(source: source) else { return nil }
            error = nil
            return value.text
        }
        catch { self.error = "Could not export RAW history: \(error.localizedDescription)"; return nil }
    }
    func readyExport() -> String? {
        do { let health = try observed(); let value = try goMoreObservedReadyJson(health: health, generatedAtMs: Int64(Date().timeIntervalSince1970 * 1000)); error = nil; return value }
        catch { self.error = "Could not export observed health: \(error.localizedDescription)"; return nil }
    }
    func clear() {
        guard writable, let storage else { return }
        do { try storage.clearHealth(source: source); count = 0; needsRetry = false; error = nil; syntheticJSON = nil; syntheticNights = []; sports = []; presentation = nil; summary = "RAW cleared." }
        catch { self.error = "Could not clear RAW history: \(error.localizedDescription)" }
    }
    private func observed() throws -> GoMoreObservedHealth {
        goMoreObservedHealth(nowSec: Int64(Date().timeIntervalSince1970), frames: try frames(),
                             offsetMinutes: Int32(TimeZone.current.secondsFromGMT() / 60), source: source == .renode ? "R1 frames from Renode emulator" : "R1 observed frames · hardware")
    }
    private func frames() throws -> [GoMoreFrame] {
        guard writable, let storage else { throw CocoaError(.fileReadUnknown) }
        return try storage.healthFrames(source: source, limit: 2000)
    }
    func retryPersistence() {
        guard writable, let storage else { return }
        do { try storage.initializeHealth(source: source); count = try storage.healthCount(source: source); needsRetry = false; error = nil }
        catch { self.error = "Could not save RAW history: \(error.localizedDescription)" }
    }
    private static func migrateLegacy(_ legacy: URL, directory: URL, source: HealthSource) throws {
        let manager = FileManager.default
        let name = source == .renode ? "go_more_raw.renode.tsv" : "go_more_raw.hardware.tsv"
        let current = directory.appendingPathComponent(name)
        let marker = directory.appendingPathComponent(name + ".ios-migrated")
        if manager.fileExists(atPath: legacy.path) && !manager.fileExists(atPath: marker.path) {
            if !manager.fileExists(atPath: current.path) {
                let original = try String(contentsOf: legacy, encoding: .utf8)
                let lines = original.split(whereSeparator: \.isNewline)
                guard lines.allSatisfy({ goMoreParseFrame(line: String($0)) != nil }) else { throw CocoaError(.fileReadCorruptFile) }
                let retained = lines.compactMap { goMoreParseFrame(line: String($0)) }.filter { $0.moduleWire == 2 || $0.moduleWire == 3 }
                let text = retained.map { goMoreFormatFrame(frame: $0) }.joined(separator: "\n") + (retained.isEmpty ? "" : "\n")
                try Data(text.utf8).write(to: current, options: [.atomic, .completeFileProtection])
            }
            try Data("1".utf8).write(to: marker, options: [.atomic, .completeFileProtection])
        }
        if manager.fileExists(atPath: current.path) {
            let text = try String(contentsOf: current, encoding: .utf8)
            guard text.split(whereSeparator: \.isNewline).allSatisfy({ goMoreParseFrame(line: String($0)) != nil }) else { throw CocoaError(.fileReadCorruptFile) }
        }
    }
}

private struct HealthExportDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.plainText, .json] }
    var text: String
    init(_ text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws { text = String(decoding: configuration.file.regularFileContents ?? Data(), as: UTF8.self) }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: Data(text.utf8)) }
}

func r1OperationText(_ state: R1ActionStatus) -> String {
    switch state.phase {
    case .idle: return "No R1 operation in progress."
    case .pending: return "R1 operation pending."
    case .submitted: return "R1 write submitted; waiting for device acknowledgement."
    case .succeeded: return "R1 operation acknowledged."
    case .failed, .cancelled:
        return "R1 operation failed: " + (state.error ?? (state.phase == .cancelled ? "Cancelled" : "Unknown error"))
    }
}

struct GoMoreSection: View {
    @ObservedObject var health: GoMoreFeatures
    @ObservedObject var client: EvenRealitiesClient
    @State private var document = HealthExportDocument("")
    @State private var exportType: UTType = .plainText
    @State private var exporting = false
    @State private var exportingDemo = false
    @State private var confirmClear = false
    @State private var exportError: String?
    @State private var operation: String?
    @State private var demoSeed = "even-realities"
    @State private var exportName = "r1-observed-health"
    var body: some View {
        Section("R1 RAW analysis") {
            Text(r1OperationText(client.snapshot.r1Action)).accessibilityIdentifier("r1-operation-status")
            LabeledContent("Retained frames", value: "\(health.count) / 2000").accessibilityIdentifier("health-retained-frames")
            Button("Analyze observed RAW") { health.analyze(ring: client.snapshot.links.first { $0.role == .r1 }) }.accessibilityIdentifier("action-glassapps-r1-health-analyze-raw")
            Text(health.summary).accessibilityIdentifier("health-summary")
            if let result = health.presentation {
                LabeledContent("Vitals", value: result.vitals)
                LabeledContent("RAW", value: result.rawStats)
                LabeledContent("Heart rate", value: result.heartRate)
                LabeledContent("HRV", value: result.hrv)
                LabeledContent("Skin temperature", value: result.skinTemperature)
                LabeledContent("Oxygen", value: result.oxygen)
                InfoRow("Latest activity", health.sports.last, id: "health-latest-sport")
                if health.sports.count > 1 { InfoRow("Earlier activities", health.sports.dropLast().suffix(5).reversed().joined(separator: "\n"), id: "health-sports") }
                InfoRow("Sleep nights from the ring", "Not reported. The ring sends sleep data without nightly totals.", id: "health-sleep-nights")
                LabeledContent("Source", value: result.source)
                LabeledContent("Pairing", value: result.pairing)
                LabeledContent("Time sync", value: result.timeSync)
                if !result.recentFrames.isEmpty { DisclosureGroup("Recent frames") { ForEach(result.recentFrames.indices, id: \.self) { Text(result.recentFrames[$0]) } } }
            }
            Button("Export RAW TSV") { if let text = health.rawExport() { document = HealthExportDocument(text); exportType = .plainText; exportName = "r1-raw"; exporting = true } }
                .disabled(health.count == 0).accessibilityIdentifier("action-glassapps-go-more-raw-export")
            Button("Export observed health JSON") { if let text = health.readyExport() { document = HealthExportDocument(text); exportType = .json; exportName = "r1-observed-health"; exporting = true } }
                .disabled(health.count == 0).accessibilityIdentifier("action-glassapps-go-more-ready-export")
            Button("Clear RAW history", role: .destructive) { confirmClear = true }.disabled(health.count == 0).accessibilityIdentifier("action-glassapps-go-more-raw-clear")
            if let error = health.error { Text(error).foregroundStyle(.red) }
            if health.canRetryPersistence { Button("Retry saving RAW history") { health.retryPersistence() } }
            if let operation { Text(operation).accessibilityIdentifier("health-operation") }
            if let exportError { Text(exportError).foregroundStyle(.red) }
            Text("Observed sleep frames are retained; the original observed analysis does not aggregate sleep nights. Hardware and emulator data are stored separately; exports contain sensitive health data.").font(.footnote).foregroundStyle(.secondary)
        }
        .fileExporter(isPresented: $exporting, document: document, contentType: exportType, defaultFilename: exportName, onCompletion: exported)
        .confirmationDialog("Clear RAW history on this phone?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Clear history", role: .destructive) { health.clear(); operation = health.error == nil ? "RAW cleared." : nil }
        }
        Section("Synthetic health demo") {
            Text("Example data includes generated sleep and activity and can include retained RAW frames. It is not a measurement.").font(.footnote).foregroundStyle(.secondary)
            TextField("Demo seed", text: $demoSeed)
            Button("Generate synthetic demo") { health.syntheticDemo(seed: demoSeed) }
            if !health.syntheticNights.isEmpty {
                InfoRow("Synthetic sleep nights, not measured", health.syntheticNights.joined(separator: "\n"), id: "health-demo-nights")
            }
            if let json = health.syntheticJSON {
                DisclosureGroup("View synthetic demo JSON") { Text(json).textSelection(.enabled).font(.caption.monospaced()) }
                Button("Export synthetic demo JSON") { document = HealthExportDocument(json); exportType = .json; exportName = "r1-synthetic-demo"; exportingDemo = true }
                    .fileExporter(isPresented: $exportingDemo, document: document, contentType: exportType, defaultFilename: exportName, onCompletion: exported)
            }
        }
    }

    private func exported(_ result: Result<URL, Error>) {
        switch result {
        case .success: operation = "Exported to the selected file."; exportError = nil
        case .failure(let error): operation = nil; exportError = error.localizedDescription
        }
        document = HealthExportDocument("")
    }
}
