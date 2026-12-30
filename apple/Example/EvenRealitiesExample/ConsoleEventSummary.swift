import Foundation
import EvenRealitiesCore

/// Only counts leave the console; raw device events can contain credentials.
func consoleEventSummary(events: [ProtocolEvent]) -> String {
    let counts = Dictionary(grouping: events, by: { String(describing: $0.role) }).mapValues(\.count)
    let lines = counts.keys.sorted().map { "\($0): \(counts[$0] ?? 0) events" }
    return (["EvenRealities event summary", "Total: \(events.count)"] + lines).joined(separator: "\n")
}

/// Display summaries only; the shared diagnostic hex is never exposed here.
func consoleDiagnosticText(_ entry: SessionDiagnostic) -> String {
    "\(entry.label) · \(String(describing: entry.role)) · [redacted] · \(entry.byteCount) bytes"
}
