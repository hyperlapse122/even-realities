import XCTest
import EvenRealitiesTesting

/// These UI cases intentionally use local sample data. Firmware traffic is
/// validated independently by the bridge tests; a tapped button is not proof of delivery.
final class NativeFlowsUITests: XCTestCase {
    func testBuildLockedConnectionHidesSelectionAndCloseOpensDevices() {
        let app = XCUIApplication()
        app.launchEnvironment["EVEN_EMULATOR_WS_URL"] = "not-a-valid-bridge-url"
        app.launchEnvironment["EVEN_EMULATOR_TOKEN"] = "local-test-token"
        app.launch()
        let connect = app.descendants(matching: .any).matching(identifier: "home-connection").firstMatch
        XCTAssertTrue(connect.waitForExistence(timeout: 10)); connect.tap()
        let locked = app.descendants(matching: .any).matching(identifier: "connection-locked").firstMatch
        XCTAssertTrue(locked.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["use-emulator"].exists)
        XCTAssertFalse(app.buttons["Find local emulators"].exists)
        let close = app.buttons["connection-close"]
        XCTAssertTrue(close.waitForExistence(timeout: 5)); close.tap()
        XCTAssertTrue(app.navigationBars["Devices"].exists)
        XCTAssertTrue(app.buttons["action-devices-start-scan"].exists)
        XCTAssertFalse(app.buttons["use-emulator"].exists)
        XCTAssertFalse(app.buttons["Find local emulators"].exists)
    }

    func testHomeShortcutsNavigateToTheirOwnScreens() {
        let app = XCUIApplication()
        app.launch()
        let shortcuts: [(String, String)] = [
            ("home-devices", "Devices"), ("home-status", "Status"), ("home-display", "Brightness"),
            ("home-talk", "Ai"), ("home-transcribe", "Transcribe"), ("home-conversate", "Conversate"),
            ("home-note", "Note"), ("home-translate", "Translate"), ("home-image-hub", "Image Hub"),
            ("home-notify", "Notifications"), ("home-send", "Send Text")
        ]
        for (id, title) in shortcuts {
            let link = app.descendants(matching: .any).matching(identifier: id).firstMatch
            for _ in 0..<8 where !link.isHittable { app.swipeUp() }
            XCTAssertTrue(link.waitForExistence(timeout: 5), "Missing accessible shortcut \(id)")
            guard link.isHittable else { XCTFail("Shortcut not reachable: \(id)"); return }
            link.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5), "Wrong destination for \(id)")
            app.navigationBars.buttons.firstMatch.tap()
            XCTAssertTrue(app.navigationBars["My glasses"].waitForExistence(timeout: 5))
        }
    }

    func testGearRowsHaveOriginalAccessibilityLabels() {
        let app = XCUIApplication()
        app.launch()
        app.tabBars.buttons["Gear"].tap()
        for (id, title) in [("devices", "Devices"), ("status", "Status"), ("settings", "Settings"),
                            ("tools", "Tools"), ("console", "Console"), ("info", "Info"), ("diagnostics", "Diagnostics")] {
            let row = app.descendants(matching: .any).matching(identifier: "tab-\(id)").firstMatch
            for _ in 0..<5 where !row.isHittable { app.swipeUp() }
            XCTAssertTrue(row.waitForExistence(timeout: 5), "Missing Gear row \(id)")
            guard row.isHittable else { XCTFail("Gear row is not reachable: \(id)"); return }
            XCTAssertEqual(row.label, "\(title) tab")
            row.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            app.navigationBars.buttons.firstMatch.tap()
        }
    }

    @MainActor
    func testFirmwareDevicesAndObservedTraffic() async throws {
        let environment = ProcessInfo.processInfo.environment
        guard let bridgeURL = environment["EVEN_UI_BRIDGE_URL"], !bridgeURL.isEmpty,
              let bridgeToken = environment["EVEN_UI_BRIDGE_TOKEN"], !bridgeToken.isEmpty,
              let controlAddress = environment["EVEN_TEST_CONTROL_URL"], let controlURL = URL(string: controlAddress),
              let controlToken = environment["EVEN_TEST_CONTROL_TOKEN"], !controlToken.isEmpty else {
            throw XCTSkip("Provide a private firmware host and bridge/control credentials to run device integration.")
        }
        let app = XCUIApplication()
        app.launchEnvironment["EVEN_UI_TEST"] = "1"
        app.launchEnvironment["EVEN_UI_BRIDGE_URL"] = bridgeURL
        app.launchEnvironment["EVEN_UI_BRIDGE_TOKEN"] = bridgeToken
        app.launch()
        let connectDevices = app.cells["Connect devices"]
        XCTAssertTrue(connectDevices.waitForExistence(timeout: 10)); connectDevices.tap()
        let scan = app.buttons["action-devices-start-scan"]
        if !scan.isHittable { app.swipeUp() }
        XCTAssertTrue(scan.waitForExistence(timeout: 10)); scan.tap()
        let right = app.buttons["action-devices-connect-g2"]
        let left = app.buttons["action-devices-connect-g2-left"]
        let ring = app.buttons["action-devices-connect-ring"]
        XCTAssertTrue(right.waitForExistence(timeout: 30))
        XCTAssertTrue(left.waitForExistence(timeout: 30))
        XCTAssertTrue(ring.waitForExistence(timeout: 30))
        if !right.isHittable { app.swipeUp() }; right.tap()
        if !left.isHittable { app.swipeUp() }; left.tap()
        if !ring.isHittable { app.swipeUp() }; ring.tap()
        let ready = app.staticTexts.matching(identifier: "ready")
        let predicate = NSPredicate { _, _ in ready.count == 3 }
        await fulfillment(of: [expectation(for: predicate, evaluatedWith: nil)], timeout: 90)
        XCTAssertEqual(ready.count, 3)
        // The device list is scrolled below the token/address fields before capture.
        if app.secureTextFields["bridge-token"].isHittable { app.swipeUp() }
        if !app.secureTextFields["bridge-token"].isHittable && !app.textFields["bridge-url"].isHittable {
            capture(app, name: "firmware-devices-ready")
        }
        let control = EmulatorControl(url: controlURL, token: controlToken)
        guard case .array(let events) = try await control.command("events", params: ["limit": .number(100_000)]) else { return XCTFail("Missing firmware events") }
        let kinds = Set(events.compactMap { entry -> String? in
            guard case .object(let fields) = entry, case .string(let device) = fields["device"], case .string(let kind) = fields["kind"] else { return nil }
            return "\(device)/\(kind)"
        })
        for kind in ["g2/wire_in", "g2/wire_out", "r1/wire_in", "r1/wire_out"] { XCTAssertTrue(kinds.contains(kind), "Missing \(kind)") }
    }

    func testNoteSurvivesRestartAndCanBeDeleted() throws {
        let app = XCUIApplication()
        app.launch()
        openNote(app)
        let title = "Automated note \(UUID().uuidString.prefix(8))"
        let body = "Local persistence verification"
        let titleField = app.textFields["Title"]
        XCTAssertTrue(titleField.waitForExistence(timeout: 10))
        titleField.tap(); titleField.typeText(title)
        let note = app.textViews["Note"]
        XCTAssertTrue(note.waitForExistence(timeout: 5))
        note.tap(); note.typeText(body)
        app.buttons["Add note"].tap()
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        openNote(app)
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
        let row = app.cells.containing(.staticText, identifier: title).firstMatch
        XCTAssertTrue(row.buttons["Delete"].waitForExistence(timeout: 5))
        row.buttons["Delete"].tap()
        XCTAssertFalse(app.staticTexts[title].exists)
        capture(app, name: "note-removed")
    }

    func testSampleNotificationPersistsOfflineAndCanBeDismissed() throws {
        let app = XCUIApplication()
        app.launch()
        openNotifications(app)
        let message = "UI sample \(UUID().uuidString.prefix(8))"
        let field = app.textViews["Message"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap(); field.typeText(message)
        let send = app.buttons["Send sample notification"]
        if !send.isHittable { app.swipeUp() }
        send.tap()
        XCTAssertTrue(app.staticTexts["Saved locally. Check SDK status for delivery."].waitForExistence(timeout: 5))
        app.terminate(); app.launch()
        openRecentNotifications(app)
        XCTAssertTrue(app.staticTexts[message].waitForExistence(timeout: 10))
        let row = app.cells.containing(.staticText, identifier: message).firstMatch
        XCTAssertTrue(row.buttons["Dismiss"].waitForExistence(timeout: 5))
        row.buttons["Dismiss"].tap()
        XCTAssertFalse(app.staticTexts[message].exists)
        capture(app, name: "sample-dismissed")
    }

    func testQuicklistToggleSurvivesRestart() throws {
        let app = XCUIApplication(); app.launch()
        openQuicklist(app)
        let name = "UI item \(UUID().uuidString.prefix(8))"
        let field = app.textFields["New item"]
        XCTAssertTrue(field.waitForExistence(timeout: 10)); field.tap(); field.typeText(name)
        let add = app.buttons["Add item"]
        if !add.isHittable { app.swipeUp() }; add.tap()
        let item = app.buttons[name]
        XCTAssertTrue(item.waitForExistence(timeout: 5)); item.tap()
        app.terminate(); app.launch(); openQuicklist(app)
        XCTAssertTrue(app.buttons[name].waitForExistence(timeout: 10))
        XCTAssertEqual(app.buttons[name].value as? String, "Completed")
        let row = app.cells.containing(.button, identifier: name).firstMatch
        XCTAssertTrue(row.buttons["Delete"].waitForExistence(timeout: 5)); row.buttons["Delete"].tap()
        XCTAssertFalse(app.buttons[name].exists)
        capture(app, name: "quicklist-removed")
    }

    private func openNote(_ app: XCUIApplication) {
        let item = app.descendants(matching: .any).matching(identifier: "home-note").firstMatch
        if !item.isHittable { app.swipeUp() }
        XCTAssertTrue(item.waitForExistence(timeout: 10)); item.tap()
    }
    private func openQuicklist(_ app: XCUIApplication) {
        app.tabBars.buttons["Library"].tap()
        let item = app.cells["Quicklist"]
        XCTAssertTrue(item.waitForExistence(timeout: 10)); item.tap()
    }
    private func openTools(_ app: XCUIApplication) {
        let gear = app.tabBars.buttons["Gear"]
        XCTAssertTrue(gear.waitForExistence(timeout: 10)); gear.tap()
        let tools = app.descendants(matching: .any).matching(identifier: "tab-tools").firstMatch
        XCTAssertTrue(tools.waitForExistence(timeout: 5)); tools.tap()
    }
    private func openNotifications(_ app: XCUIApplication) {
        openTools(app)
        let item = app.cells["Notifications"]
        XCTAssertTrue(item.waitForExistence(timeout: 5)); item.tap()
    }
    private func openRecentNotifications(_ app: XCUIApplication) {
        openTools(app)
        let item = app.cells["Recent Notifications"]
        XCTAssertTrue(item.waitForExistence(timeout: 5)); item.tap()
    }
    private func capture(_ app: XCUIApplication, name: String) {
        let evidence = XCTAttachment(screenshot: app.screenshot())
        evidence.name = name
        evidence.lifetime = .keepAlways
        add(evidence)
    }
}
