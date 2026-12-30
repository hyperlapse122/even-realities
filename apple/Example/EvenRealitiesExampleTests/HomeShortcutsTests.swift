import XCTest
@testable import EvenRealitiesExample

final class HomeShortcutsTests: XCTestCase {
    func testHomeConnectionStatusReflectsReadyPeers() {
        XCTAssertEqual(HomeShortcuts.connectionStatus(readyCount: 0), "Connect your G2 glasses and R1 ring to begin.")
        XCTAssertEqual(HomeShortcuts.connectionStatus(readyCount: 2), "2 of 3 devices ready.")
        XCTAssertEqual(HomeShortcuts.connectionStatus(readyCount: 3), "3 of 3 devices ready.")
    }

    func testOriginalHomeSectionsExposeEveryShortcutAndDestination() {
        let groups = HomeShortcuts.groups
        XCTAssertEqual(groups.map(\.id), ["Devices", "Voice and notes", "Send to your lenses"])
        XCTAssertEqual(groups.map { $0.shortcuts.count }, [3, 5, 3])
        let actual = Dictionary(uniqueKeysWithValues: groups.flatMap(\.shortcuts).map { ($0.id, $0.target) })
        XCTAssertEqual(actual, [
            "home-devices": .connection,
            "home-status": .destination("/more/status"),
            "home-display": .destination("/more/settings/brightness"),
            "home-talk": .destination("/ai"),
            "home-transcribe": .destination("/apps/transcribe"),
            "home-conversate": .destination("/apps/conversate"),
            "home-note": .destination("/apps/note"),
            "home-translate": .destination("/apps/translate"),
            "home-image-hub": .destination("/apps/image-hub"),
            "home-notify": .destination("/more/tools/notifications"),
            "home-send": .destination("/more/tools/send-text"),
        ])
        XCTAssertEqual(groups.flatMap(\.shortcuts).count, Set(actual.keys).count)
    }
}
