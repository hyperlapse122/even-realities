import SwiftUI
import EvenRealities
import EvenExampleData

/// Shown for a value that the device has not reported. It is not zero.
let notReported = "-"

func reportTime(_ milliseconds: Int64?) -> String {
    guard let milliseconds else { return notReported }
    return Date(timeIntervalSince1970: Double(milliseconds) / 1000).formatted(date: .numeric, time: .standard)
}

func sleepDuration(_ seconds: Int64) -> String {
    let parts = [(seconds / 3600, "h"), (seconds % 3600 / 60, "min"), (seconds % 60, "s")].filter { $0.0 > 0 }
    return parts.isEmpty ? "0 s" : parts.map { "\($0.0) \($0.1)" }.joined(separator: " ")
}

func widgetName(_ sequence: Int) -> String {
    [0: "News", 1: "Stocks", 2: "Schedule", 3: "Health", 4: "Quicklist", 6: "Note", 7: "Custom"][sequence] ?? "Widget \(sequence)"
}

/// Requests that a feature section already sends with its own fields.
enum GlassFeatureActions {
    static let owned: Set<String> = [
        "action.glassapps.g2-translate-control", "action.glassapps.g2-translate-mode-switch", "action.glassapps.g2-translate-send-result",
        "action.glassapps.g2-navigation-start", "action.glassapps.g2-even-hub-set-imu",
        "action.glassapps.g2-teleprompt-control", "action.glassapps.g2-set-whitelist-disabled",
    ]
}

/// The value sits under its label, so neither is cut at large text sizes. VoiceOver reads them as one item.
struct InfoRow: View {
    let label: String
    let value: String
    var id = ""
    init(_ label: String, _ value: String?, id: String = "") {
        self.label = label
        self.value = value.flatMap { $0.isEmpty ? nil : $0 } ?? notReported
        self.id = id
    }
    init(_ label: String, _ value: Int64?, id: String = "") { self.init(label, value.map(String.init), id: id) }
    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(value).textSelection(.enabled)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(id)
    }
}

struct GlassesDashboardReport: View {
    let status: GlassesStatusSnapshot
    var body: some View {
        InfoRow("Glasses state", status.dashboardState, id: "dashboard-glasses-state")
        InfoRow("Last sync", reportTime(status.dashboardAtMs), id: "dashboard-last-sync")
        InfoRow("Menu response", status.menuResponse, id: "dashboard-menu-response")
        InfoRow("Background app / foreground app", "\(status.backgroundAppId.map(String.init) ?? notReported) / \(status.foregroundAppId.map(String.init) ?? notReported)", id: "dashboard-sync-apps")
        InfoRow("Setup guide", status.onboarding, id: "dashboard-onboarding")
        if let code = status.onboardingError { InfoRow("Setup guide error", code, id: "dashboard-onboarding-error") }
    }
}

struct GlassesHealthSection: View {
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        let status = client.glassesStatus
        Section("Health values from the glasses") {
            InfoRow("Last update", reportTime(status.health.atMs), id: "glasses-health-time")
            if let single = status.health.single { metric(single) }
            ForEach(Array(status.health.multiple.enumerated()), id: \.offset) { metric($0.element) }
            if let highlight = status.health.highlight { InfoRow("Highlight", highlight) }
            if let grade = status.health.sleepGrade { InfoRow("Sleep grade", grade) }
            ForEach(Array(status.health.sleepSegments.enumerated()), id: \.offset) { index, segment in
                InfoRow(segment.label, sleepDuration(segment.durationSec), id: "sleep-segment-\(index)")
            }
            if let relay = status.health.ringRelay { InfoRow("Ring values through the glasses", relay, id: "glasses-ring-relay") }
        }
        Section {
            if let report = status.caseReport {
                InfoRow("Case battery", report.battery.map { "\($0)%" }, id: "glasses-case-battery")
                InfoRow("Charge code", report.chargeStatus, id: "glasses-case-charge")
                InfoRow("Lid code", report.lidStatus, id: "glasses-case-lid")
                InfoRow("In-case code", report.inCaseStatus, id: "glasses-case-in-case")
                if let code = report.errorCode { InfoRow("Case error", code) }
                InfoRow("Last update", reportTime(report.atMs), id: "glasses-case-time")
            } else {
                Text("The glasses have not reported their case.").foregroundStyle(.secondary).accessibilityIdentifier("glasses-case-empty")
            }
        } header: { Text("Glasses case") } footer: { Text("Codes are shown as the glasses send them.") }
        FileServiceSection(json: client.notificationSnapshotJSON())
    }
    private func metric(_ value: GlassesHealthMetric) -> some View {
        InfoRow(value.label, [value.value, value.average.map { "average \($0)" }, value.goal.map { "goal \($0)" }].compactMap { $0 }.joined(separator: " · "))
    }
}

struct FileServiceSection: View {
    let json: String
    var body: some View {
        if let state = try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any] {
            let file = state["fileService"] as? [String: Any]
            Section("File service and allowed apps") {
                InfoRow("File transfer", file?["status"] as? String ?? "Idle", id: "file-service-status")
                InfoRow("Recent file", (file?["lastFileName"] as? String).map { "\($0) (\((file?["lastSize"] as? NSNumber)?.int64Value ?? 0) bytes)" }, id: "file-service-file")
                if let error = file?["lastError"] as? String { InfoRow("File error", error) }
                InfoRow("Allowed apps checksum", (state["whitelistCrc"] as? NSNumber).map { "0x" + String($0.uint64Value, radix: 16) }, id: "whitelist-crc")
                InfoRow("Allowed apps check", WhitelistStatus(json: json).check, id: "whitelist-status")
                InfoRow("Allowed apps filter", state["whitelistDisabled"] as? Bool == true ? "Off" : "On", id: "whitelist-filter")
                if let error = state["settingsError"] as? String { InfoRow("Settings error", error) }
            }
        }
    }
}

func goMoreStateText(_ setup: GoMoreSetupSnapshot) -> String {
    switch setup.phase {
    case .idle: return setup.keyPreview == nil ? "Connect a ring to start" : "Local key ready. Connect a ring to activate it"
    case .readingSettings: return "Reading the ring settings"
    case .checkingStatus: return "Checking the ring key"
    case .waitingForKey: return "The ring needs a key"
    case .applyingKey: return "Sending the key to the ring"
    case .readingFirmware: return "Reading the ring firmware version"
    case .readingDaily: return "Requesting daily data"
    case .complete: return "Daily data requested. Values appear when the ring sends them"
    case .failed: return "Ring setup failed" + (setup.error.map { ": \($0)" } ?? "")
    }
}

struct GoMoreStatusSection: View {
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        let setup = client.gomoreSetup
        Section("GoMore on this ring") {
            InfoRow("Setup and sync", goMoreStateText(setup), id: "gomore-state")
            InfoRow("Local activation", setup.keyActive ? "Active" : "Not confirmed", id: "gomore-active")
            InfoRow("Key status from the ring", keyStatus(setup.keyStatus), id: "gomore-key-report")
            InfoRow("Key source", keySource(setup.keySource), id: "gomore-key-source")
            InfoRow("Key preview", setup.keyPreview, id: "gomore-key-preview")
            InfoRow("Health settings", setup.healthSettings ?? "Not read", id: "ring-health-settings")
            InfoRow("System settings", setup.systemSettings ?? "Not read", id: "ring-system-settings")
            if let error = setup.settingsError { InfoRow("Settings error", error, id: "ring-settings-error") }
        }
    }
    private func keyStatus(_ code: UInt32?) -> String {
        switch code { case nil: return "Not received"; case 0: return "Key set"; case 1: return "Key missing"; case let code?: return "Code \(code)" }
    }
    private func keySource(_ source: GoMoreKeySource?) -> String? {
        switch source { case .local: return "This phone, without an account"; case .manual: return "Entered by you"; case .ring: return "Already on the ring"; case nil: return nil }
    }
}

struct HubReport: View {
    let live: HubLiveReport
    let image: HubImageReport
    var body: some View {
        InfoRow("Image status", image.status, id: "hub-image-status")
        InfoRow("Image tiles", "\(image.tiles)", id: "hub-image-tiles")
        InfoRow("Last image reply", "field \(image.lastAckField.map { "\($0)" } ?? notReported) · code \(image.lastAckCode.map { "\($0)" } ?? notReported)", id: "hub-last-ack")
        InfoRow("Motion", live.motionEnabled ? "On" : "Off", id: "hub-motion")
        InfoRow("Latest motion (x, y, z)", live.motion.map { String(format: "%.3f, %.3f, %.3f", $0.x, $0.y, $0.z) }, id: "hub-motion-latest")
        InfoRow("Motion time", reportTime(live.motion?.atMs), id: "hub-motion-time")
        InfoRow("Glasses menu", live.menu.map { "Open · \($0.title)" } ?? "Closed", id: "hub-menu")
        InfoRow("Menu items", live.menu?.items.joined(separator: ", "), id: "hub-menu-items")
        InfoRow("Last event", live.lastEvent, id: "hub-last-event")
    }
}

private func listActionText(_ action: ActionProgress) -> String {
    let name = (action.actionId.split(separator: ".").last.map(String.init) ?? action.actionId).replacingOccurrences(of: "g2-", with: "")
    switch action.phase {
    case .idle: return "No list request yet"
    case .pending: return "\(name): waiting for the device"
    case .sent: return "\(name): sent to the device"
    case .confirmed: return "\(name): confirmed by the device"
    case .local: return "\(name): changed on this phone"
    case .failed: return "\(name): failed. \(action.error ?? "")"
    }
}

struct QuicklistReport: View {
    let report: GlassesQuicklistReport
    let action: ActionProgress
    var body: some View {
        InfoRow("Last request", request, id: "quicklist-result")
        if let status = report.status { InfoRow("From glasses", status, id: "quicklist-status") }
        if let event = report.lastEvent { InfoRow("Recent event", event, id: "quicklist-event") }
        if let speech = report.speech { InfoRow("Heard by the glasses", speech, id: "quicklist-speech") }
        if let result = report.result { InfoRow("Result", result, id: "quicklist-glasses-result") }
        if let error = report.error { InfoRow("Error", error, id: "quicklist-error") }
    }
    private var request: String { action.actionId.contains("quicklist") ? listActionText(action) : "No list request yet" }
}

struct AiSessionDetails: View {
    let json: String
    var body: some View {
        if let state = try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any] {
            InfoRow("Started by", state["triggerSource"] as? String, id: "ai-trigger")
            InfoRow("Session / turn / heartbeats", ["sessionId", "turnId", "heartbeatCount"].map { (state[$0] as? NSNumber)?.stringValue ?? notReported }.joined(separator: " / "), id: "ai-session-counters")
            if let error = state["error"] as? String, !error.isEmpty { InfoRow("Error", refusal(error), id: "ai-error") }
            if let event = state["skillEvent"] as? String { InfoRow("Last skill event", event, id: "ai-skill-event") }
            if let skills = state["skills"] as? [[String: Any]], !skills.isEmpty {
                InfoRow("Recent skills", skills.suffix(4).map(line).joined(separator: "\n"), id: "ai-skills")
            }
        }
    }
    /// The SDK reports a refusal as a code and its number, such as `evenai_response_error: 7`.
    private func refusal(_ error: String) -> String {
        for code in ["evenai_response_error: ", "g2_result_code: "] where error.hasPrefix(code) {
            return "The glasses rejected the last Even AI request (error \(error.dropFirst(code.count)))."
        }
        return error
    }
    private func line(_ skill: [String: Any]) -> String {
        let chosen = (skill["selectedActionIds"] as? [NSNumber] ?? []).map(\.stringValue).joined(separator: ", ")
        return "\(skill["skillName"] as? String ?? "Skill") #\((skill["instanceId"] as? NSNumber)?.stringValue ?? notReported) · "
            + (skill["active"] as? Bool == true ? "active" : "closed") + (chosen.isEmpty ? "" : " · choice \(chosen)")
    }
}

struct AiHistoryList: View {
    let packets: [String]
    @State private var selected: String?
    var body: some View {
        let records = AiHistoryRecord.list(packets: packets)
        if !records.isEmpty {
            Text("\(records.count) records received").accessibilityIdentifier("ai-history-count")
            ForEach(records.prefix(8)) { record in
                Button { selected = record.id } label: {
                    VStack(alignment: .leading) {
                        Text(record.topic ?? record.time ?? "Record #\(record.stableID)")
                        Text("Q: \(String((record.question ?? "").prefix(60)))\nA: \(String((record.reply ?? "").prefix(80)))").font(.caption).foregroundStyle(.secondary)
                    }
                }
                .accessibilityAddTraits(selected == record.id ? .isSelected : [])
                .accessibilityIdentifier("ai-history-record-\(record.stableID)")
            }
            if let record = records.first(where: { $0.id == selected }) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Selected conversation").font(.headline).accessibilityAddTraits(.isHeader)
                    ForEach(details(record), id: \.0) { InfoRow($0.0, $0.1) }
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("ai-history-selected")
            } else {
                Text("Select a conversation to see its details.").foregroundStyle(.secondary).accessibilityIdentifier("ai-history-select-hint")
            }
        }
    }
    private func details(_ record: AiHistoryRecord) -> [(String, String?)] {
        func number(_ value: Int64?) -> String? { value.map(String.init) }
        return [
            ("Stable ID", number(record.stableID)), ("Created", reportTime(record.createdAt > 0 ? record.createdAt * 1000 : nil)),
            ("Time", record.time), ("Topic", record.topic), ("Ask ID", number(record.askID)), ("Reply ID", number(record.replyID)),
            ("Skill instance", number(record.skillInstance)), ("Skill", record.skill), ("Agent", record.agent), ("Direction", record.direction),
            ("Topic ID / anchor", "\(number(record.topicID) ?? notReported) / \(number(record.anchorID) ?? notReported)"),
            ("Question", record.question), ("Reply", record.reply),
        ]
    }
}
