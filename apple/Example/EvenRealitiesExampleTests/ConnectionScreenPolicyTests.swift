import XCTest
@testable import EvenRealitiesExample

final class ConnectionScreenPolicyTests: XCTestCase {
    func testUnlockedShowsSelectionAndDevices() {
        let policy = ConnectionScreenPolicy(locked: false, dismissedLock: false)
        XCTAssertFalse(policy.showsLock)
        XCTAssertTrue(policy.showsChoices)
        XCTAssertTrue(policy.showsDevices)
    }
    func testLockedCloseShowsDevicesWithoutSourceSelection() {
        let before = ConnectionScreenPolicy(locked: true, dismissedLock: false)
        XCTAssertTrue(before.showsLock)
        XCTAssertFalse(before.showsChoices)
        XCTAssertFalse(before.showsDevices)
        let after = ConnectionScreenPolicy(locked: true, dismissedLock: true)
        XCTAssertFalse(after.showsLock)
        XCTAssertFalse(after.showsChoices)
        XCTAssertTrue(after.showsDevices)
    }
    func testPickedInstanceFollowsRefreshFallsBackWhenLostAndStopsAfterEdit() {
        var draft = ConnectionDraft(address: "previous")
        draft.pick(id: "studio", url: "ws://192.168.1.20:47811/emu")
        XCTAssertEqual(draft.resolve(["studio": "ws://192.168.1.21:47811/emu"]).address, "ws://192.168.1.21:47811/emu")
        XCTAssertEqual(draft.resolve([:]).address, "ws://192.168.1.20:47811/emu")
        XCTAssertEqual(draft.resolve([:]).label, "studio")
        XCTAssertFalse(draft.canConnect([:]))
        XCTAssertTrue(draft.canConnect(["studio": "ws://192.168.1.22:47811/emu"]))
        draft.edit("192.168.1.44:47811")
        XCTAssertEqual(draft.resolve(["studio": "ws://192.168.1.22:47811/emu"]).address, "192.168.1.44:47811")
        XCTAssertNil(draft.resolve([:]).label)
        XCTAssertTrue(draft.canConnect([:]))
    }
}
