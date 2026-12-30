import EvenExampleData
import EvenRealities
import EvenRealitiesCore
import XCTest
@testable import EvenRealitiesExample

@MainActor
final class ToolsScreenTests: XCTestCase {
    func testWhitelistStatusReadsTheSDKState() {
        let fresh = WhitelistStatus(json: CompanionSession().notificationSnapshotJson())
        XCTAssertEqual(fresh.transfer, "Transfer: none yet")
        XCTAssertEqual(fresh.checksum, "List checksum: none yet")
        XCTAssertEqual(fresh.check, "Check on the glasses: not done yet")
        let failed = WhitelistStatus(json: #"{"whitelistCrc":4275878552,"whitelistStatus":2,"fileService":{"status":"START failed"},"settingsError":"timeout"}"#)
        XCTAssertEqual(failed.transfer, "Transfer: START failed (timeout)")
        XCTAssertEqual(failed.checksum, "List checksum: 0xfedcba98")
        XCTAssertEqual(failed.check, "Check on the glasses: the lists match")
        func check(_ code: Int) -> String { WhitelistStatus(json: "{\"whitelistStatus\":\(code)}").check }
        XCTAssertEqual(check(1), "Check on the glasses: the glasses had no list, so it was sent again")
        XCTAssertEqual(check(3), "Check on the glasses: the lists differed, so it was sent again")
        XCTAssertEqual(check(8), "Check on the glasses: answered with code 8")
    }

    func testANewSessionReceivesTheSavedAppsAndPreferences() async throws {
        let client = EvenRealitiesClient(transport: startupTransport(
            selection: selectConnectionFromEnvironment(url: "ws://127.0.0.1:1/", token: "token", persisted: nil),
            hardware: { fatalError("Bluetooth must stay off") }))
        var tools = ToolsValues()
        tools.allowedApps.removeAll { $0.id == "com.kakao.talk" }
        try tools.allow(id: "app.added", name: "Added")
        tools.prefs.durationSec = 21
        restoreAllowedApps(tools, to: client)
        let fields = try JSONSerialization.data(withJSONObject: preferenceFields(tools.prefs, emulator: true))
        client.performAction("action.tools.update-notification-prefs", payload: String(decoding: fields, as: UTF8.self))
        XCTAssertNil(client.error)
        let json = client.notificationSnapshotJSON()
        XCTAssertTrue(json.contains("app.added"), json)
        XCTAssertFalse(json.contains("com.kakao.talk"), json)
        XCTAssertTrue(json.contains("\"durationSec\":21"), json)
        await client.close()
    }

    func testPresetsAreFourCompleteSamples() {
        XCTAssertEqual(NotificationPreset.all.map(\.app), ["Delivery", "KakaoTalk", "Calendar", "Weather"])
        XCTAssertEqual(Set(NotificationPreset.all.map(\.id)).count, 4)
        XCTAssertTrue(NotificationPreset.all.allSatisfy { !$0.title.isEmpty && !$0.message.isEmpty })
    }
}
