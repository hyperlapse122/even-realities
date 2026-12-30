import EvenRealitiesCore
import XCTest
@testable import EvenRealitiesExample

final class ConsoleLogTests: XCTestCase {
    private var lines: [ConsoleLine] {
        func entry(_ label: String, _ role: DeviceRole) -> SessionDiagnostic {
            SessionDiagnostic(label: label, role: role, generation: 1, hex: "c0ffee", byteCount: 20, fragmentCount: 1)
        }
        func event(_ role: DeviceRole, _ characteristic: String, _ service: UInt8?, _ time: Int64) -> ProtocolEvent {
            ProtocolEvent(role: role, generation: 1, characteristic: characteristic, service: service, payload: Data("hello".utf8), receivedAtMs: time)
        }
        return consoleLines(
            events: [event(.g2Right, "00002760-08c2-11e1-9073-0e8ac72e5402", 9, 1000), event(.r1, "bae80013-4f05-4503-8e65-3af1f7329d1f", nil, 2000)],
            diagnostics: [entry("G2_AUTH_TX", .g2Right), entry("G2_AUTH_RX", .g2Right), entry("LINK_CLOSED", .r1)],
            timeZone: TimeZone(secondsFromGMT: 0)!)
    }

    func testDirectionAndTextNarrowTheLog() {
        XCTAssertEqual(matchingLines(lines, query: "", direction: nil).count, 5)
        XCTAssertEqual(matchingLines(lines, query: "", direction: .tx).map { $0.summary.prefix(10) }, ["G2_AUTH_TX"])
        XCTAssertEqual(matchingLines(lines, query: "", direction: .rx).count, 3)
        XCTAssertEqual(matchingLines(lines, query: "", direction: .sys).map { $0.summary.prefix(11) }, ["LINK_CLOSED"])
        XCTAssertEqual(matchingLines(lines, query: " g2_auth ", direction: nil).count, 2)
        XCTAssertEqual(matchingLines(lines, query: "g2_auth", direction: .rx).count, 1)
        XCTAssertEqual(matchingLines(lines, query: "g2_auth", direction: .sys), [])
    }

    func testReceivedLinesAreNewestFirstAndNameTheirSource() {
        let received = matchingLines(lines, query: "00:00:0", direction: .rx).map(\.summary)
        XCTAssertEqual(received.count, 2)
        XCTAssertTrue(received[0].hasSuffix(" · 0013 · 5 bytes · 00:00:02.000"), received[0])
        XCTAssertTrue(received[1].hasSuffix(" · 5402 · service 9 · 5 bytes · 00:00:01.000"), received[1])
    }

    func testPayloadsAreNeitherShownNorSearchable() {
        XCTAssertEqual(lines.filter { $0.summary.contains("[redacted]") }.count, 3)
        for query in ["c0ffee", "hello", "68656c6c6f"] { XCTAssertEqual(matchingLines(lines, query: query, direction: nil), []) }
    }

    func testOnlyTheNewestMatchesAreListed() {
        let many = (0..<200).map { ConsoleLine(direction: .rx, summary: "line \($0)") }
        let shown = matchingLines(many, query: "", direction: nil)
        XCTAssertEqual(shown.count, 120)
        XCTAssertEqual(shown.first?.summary, "line 0")
    }
}
