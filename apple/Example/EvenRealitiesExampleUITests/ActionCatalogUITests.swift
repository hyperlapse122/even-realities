import XCTest

/// Every action of the original app has a control on its screen, or a reason for the ones that only Android has.
/// Some controls exist only after something is found, saved or sent, so each test first brings the app to that state.
final class ActionCatalogUITests: FirmwareUITestCase {
    private struct Route: Decodable {
        struct Action: Decodable { let testID: String }
        let path: String
        let actions: [Action]
    }

    private func routes() throws -> [Route] {
        let file = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("EvenRealitiesExample/routes.json")
        let all = try JSONDecoder().decode([Route].self, from: Data(contentsOf: file))
        XCTAssertEqual(all.flatMap(\.actions).count, 154)
        return all.filter { !$0.actions.isEmpty }
    }

    /// The actions of the open screen without a control. A row for one item of a list ends with the item's name.
    private func missing(_ route: Route, in app: XCUIApplication, seen earlier: Set<String> = []) -> [String] {
        func left(_ seen: Set<String>) -> [String] {
            Set(route.actions.map(\.testID)).filter { id in !seen.union(earlier).contains { $0 == id || $0.hasPrefix(id + "-") } }.sorted()
        }
        return left(identifiers(in: app) { left($0).isEmpty })
    }

    private func check(_ path: String, in app: XCUIApplication, seen: Set<String> = [], prepare: () -> Void = {}) throws -> [String] {
        let route = try XCTUnwrap(routes().first { $0.path == path })
        go(path, in: app)
        prepare()
        return missing(route, in: app, seen: seen)
    }

    func testConnectionTalkAndGearScreensHaveEveryAction() async throws {
        let (app, _) = try await launchWithHost()
        scan(in: app)
        until("the ring is found") { self.reveal("action-devices-connect-ring", in: app) != nil }
        var left = try missing(XCTUnwrap(routes().first { $0.path == "/more/devices" }), in: app)
        // The Bluetooth request shows only while access is missing, which DeviceStatusTextTests cover without a phone.
        left.removeAll { $0 == "action-devices-required-permissions" }
        connectFound(Array(Self.rows.keys), in: app)
        left += try check("/ai", in: app) {
            self.tap("action-ai-g2-even-ai-send-agent-menu", in: app)
            self.tap("action-ai-g2-even-ai-send-demo-skill", in: app)
        }
        for path in ["/more/status", "/more/console"] { left += try check(path, in: app) }
        for route in try routes() where route.path.hasPrefix("/more/settings/") { left += try check(route.path, in: app) }
        XCTAssertEqual(left, [])
    }

    func testToolScreensHaveEveryAction() throws {
        let app = XCUIApplication()
        app.launch()
        go("/more/tools/notifications", in: app)
        type("Sample", into: "tools-notif-message", in: app)
        tap("action-tools-send-sample-notification", in: app)
        var left: [String] = []
        for route in try routes() where route.path.hasPrefix("/more/tools/") {
            var found = try check(route.path, in: app) {
                if route.path.hasSuffix("notes") { self.type("Bring milk", into: "note-body", in: app); self.tap("action-tools-mock-add-note", in: app) }
                if route.path.hasSuffix("quicklist") { self.type("Milk", into: "quicklist-draft", in: app); self.tap("action-tools-mock-add-quick-item", in: app) }
            }
            if route.path == "/more/tools/bridge" {
                XCTAssertEqual(Set(found), ["action-tools-start-ble-bridge", "action-tools-stop-ble-bridge"])
                XCTAssertTrue(text("tools-bridge-state", in: app).contains("Stopped"))
                XCTAssertTrue(text("tools-bridge-unavailable", in: app).hasPrefix("The ADB BLE bridge needs Android."))
                found = []
            }
            left += found
        }
        XCTAssertEqual(left, [])
    }

    func testLibraryScreensHaveEveryAction() throws {
        let app = XCUIApplication()
        app.launch()
        var left: [String] = []
        for route in try routes() where route.path.hasPrefix("/apps/") {
            left += try check(route.path, in: app) {
                if route.path.hasSuffix("quicklist") { self.type("Bread", into: "quicklist-draft", in: app); self.tap("action-glassapps-g2-quicklist-add", in: app) }
            }
        }
        XCTAssertEqual(left, [])
    }
}
