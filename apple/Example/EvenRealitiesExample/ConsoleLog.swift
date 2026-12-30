import SwiftUI
import EvenRealities
import EvenRealitiesCore

/// RX covers everything received; TX covers the labelled session writes; SYS is anything without a direction.
enum LogDirection: String, CaseIterable { case tx = "TX", rx = "RX", sys = "SYS" }

/// One log line. It never holds payload bytes, so search cannot reveal them either.
struct ConsoleLine: Equatable {
    let direction: LogDirection
    let summary: String
    static let limit = 120
}

/// Newest first in each group.
func consoleLines(events: [ProtocolEvent], diagnostics: [SessionDiagnostic], timeZone: TimeZone = .current) -> [ConsoleLine] {
    let clock = DateFormatter()
    clock.locale = Locale(identifier: "en_US_POSIX")
    clock.timeZone = timeZone
    clock.dateFormat = "HH:mm:ss.SSS"
    return diagnostics.reversed().map { entry in
        let direction: LogDirection = entry.label.hasSuffix("_TX") ? .tx : entry.label.hasSuffix("_RX") ? .rx : .sys
        return ConsoleLine(direction: direction, summary: consoleDiagnosticText(entry))
    } + events.reversed().map { event in
        let service = event.service.map { " · service \($0)" } ?? ""
        let time = clock.string(from: Date(timeIntervalSince1970: Double(event.receivedAtMs) / 1000))
        return ConsoleLine(direction: .rx, summary: "\(DeviceRole(coreRole: event.role).title) · \(shortCharacteristic(event))\(service) · \(event.payload.count) bytes · \(time)")
    }
}

/// The part that tells the characteristics of one device apart. The ring varies the start of the UUID and the glasses its end.
private func shortCharacteristic(_ event: ProtocolEvent) -> String {
    String((event.role == .r1 ? event.characteristic.prefix { $0 != "-" } : event.characteristic[...]).suffix(4))
}

func matchingLines(_ lines: [ConsoleLine], query: String, direction: LogDirection?) -> [ConsoleLine] {
    let wanted = query.trimmingCharacters(in: .whitespacesAndNewlines)
    return Array(lines.lazy
        .filter { direction == nil || $0.direction == direction }
        .filter { wanted.isEmpty || $0.summary.range(of: wanted, options: .caseInsensitive) != nil }
        .prefix(ConsoleLine.limit))
}

struct ConsoleLogRows: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var query = ""
    @State private var direction: LogDirection?

    var body: some View {
        let all = consoleLines(events: client.events, diagnostics: client.diagnostics)
        let shown = matchingLines(all, query: query, direction: direction)
        TextField("Search events", text: $query)
            .textInputAutocapitalization(.never).autocorrectionDisabled().submitLabel(.done)
            .accessibilityIdentifier("console-log-query")
        ViewThatFits(in: .horizontal) {
            HStack { filters }
            VStack(alignment: .leading) { filters }
        }
        .buttonStyle(.bordered)
        if all.isEmpty { Text("No events recorded.").foregroundStyle(.secondary) }
        else if shown.isEmpty { Text("No events match this search.").foregroundStyle(.secondary).accessibilityIdentifier("console-log-no-match") }
        ForEach(Array(shown.enumerated()), id: \.offset) { _, line in
            Text("\(line.direction.rawValue) · \(line.summary)")
                .font(.caption.monospaced()).textSelection(.enabled).accessibilityIdentifier("console-log-line")
        }
    }

    private var filters: some View {
        ForEach([nil] + LogDirection.allCases.map(Optional.some), id: \.self) { choice in
            Button(choice?.rawValue ?? "All") { direction = choice }
                .tint(direction == choice ? .accentColor : .secondary)
                .accessibilityAddTraits(direction == choice ? .isSelected : [])
                .accessibilityIdentifier("console-log-direction-\(choice?.rawValue ?? "ALL")")
        }
    }
}
