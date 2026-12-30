import XCTest
@testable import EvenRealitiesExample

final class FirmwareResetTests: XCTestCase {
    @MainActor func testResetCancelsBothAcquisitionsAndR1BeforeClearingG2() {
        let coordinator = FirmwareResetCoordinator()
        var calls: [String] = []
        coordinator.cancelG2Acquisition = { calls.append("g2 acquisition") }
        coordinator.cancelR1Acquisition = { calls.append("r1 acquisition") }
        coordinator.resetR1 = { calls.append("r1") }
        coordinator.reset { calls.append("g2") }
        XCTAssertEqual(calls, ["g2 acquisition", "r1 acquisition", "r1", "g2"])
    }

    func testResetFencesOldCallbackWithoutFencingNewJob() {
        var epoch = FirmwareJobEpoch()
        let old = epoch.next()
        _ = epoch.next() // reset
        let new = epoch.next()
        XCTAssertFalse(epoch.isCurrent(old))
        XCTAssertTrue(epoch.isCurrent(new))
    }
}
