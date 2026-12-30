import XCTest
@testable import EvenRealitiesExample

final class TranscriptionControlsPolicyTests: XCTestCase {
    func testCloseFailureKeepsControlsAndConfirmedCloseDisablesThem() {
        let waiting = TranscriptionControlsPolicy(active: true, pending: true, closeFailed: false, connected: true)
        XCTAssertTrue(waiting.visible)
        XCTAssertFalse(waiting.enabled)
        let failed = TranscriptionControlsPolicy(active: true, pending: false, closeFailed: true, connected: true)
        XCTAssertTrue(failed.visible)
        XCTAssertTrue(failed.enabled)
        XCTAssertTrue(failed.showCloseFailure)
        let confirmed = TranscriptionControlsPolicy(active: false, pending: false, closeFailed: false, connected: true)
        XCTAssertTrue(confirmed.visible)
        XCTAssertFalse(confirmed.enabled)
        XCTAssertFalse(confirmed.showCloseFailure)
    }

    func testDisconnectedActiveSessionCannotSendControls() {
        let policy = TranscriptionControlsPolicy(active: true, pending: false, closeFailed: false, connected: false)
        XCTAssertTrue(policy.visible)
        XCTAssertFalse(policy.enabled)
    }
}
