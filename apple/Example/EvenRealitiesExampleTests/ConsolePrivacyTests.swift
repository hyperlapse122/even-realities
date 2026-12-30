import XCTest
import EvenRealitiesCore
@testable import EvenRealitiesExample

final class ConsolePrivacyTests: XCTestCase {
    @MainActor func testEventSummaryDoesNotExposeAuthPayloadOrConnectionMetadata() {
        let secret = "test-auth-token-123"
        let events = [
            ProtocolEvent(role: .g2Right, generation: 1, characteristic: secret, service: 128, payload: Data(secret.utf8), receivedAtMs: 1),
            ProtocolEvent(role: .r1, generation: 2, characteristic: secret, service: nil, payload: Data(secret.utf8), receivedAtMs: 2)
        ]
        let summary = consoleEventSummary(events: events)
        XCTAssertTrue(summary.contains("Total: 2"))
        XCTAssertFalse(summary.contains(secret))
        XCTAssertFalse(summary.contains(Data(secret.utf8).base64EncodedString()))
        XCTAssertFalse(summary.contains(Data(secret.utf8).map { String(format: "%02x", $0) }.joined()))
    }
    func testSettingsLabelsRemainVisibleWithoutRawPayload() {
        for label in ["G2_BRIGHTNESS_TX", "G2_SILENT_TX", "G2_WEAR_TX", "G2_SETTING_INFO_RX"] {
            let entry = SessionDiagnostic(label: label, role: .g2Right, generation: 1, hex: "secret-raw-hex", byteCount: 10, fragmentCount: 1)
            let text = consoleDiagnosticText(entry)
            XCTAssertTrue(text.contains(label))
            XCTAssertTrue(text.contains("[redacted]"))
            XCTAssertFalse(text.contains("secret-raw-hex"))
        }
    }

}
