import XCTest

/// These UI cases intentionally use local sample data. Firmware traffic is
/// validated independently by the bridge tests; a tapped button is not proof of delivery.
final class NativeFlowsUITests: FirmwareUITestCase {
    func testBuildLockedConnectionHidesSelectionAndCloseOpensDevices() {
        let app = XCUIApplication()
        app.launch(emulator: "not-a-valid-bridge-url", code: "local-test-token")
        let connect = app.descendants(matching: .any).matching(identifier: "home-connection").firstMatch
        XCTAssertTrue(connect.waitForExistence(timeout: 10)); connect.tap()
        let locked = element("connection-locked", in: app)
        XCTAssertTrue(locked.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["use-emulator"].exists)
        XCTAssertFalse(app.buttons["Find local emulators"].exists)
        let close = app.buttons["connection-close"]
        XCTAssertTrue(close.waitForExistence(timeout: 5)); close.tap()
        XCTAssertTrue(app.navigationBars["Devices"].exists)
        XCTAssertNotNil(reveal("action-devices-start-scan", in: app))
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
            capture(app, name: "screen-\(id)")
            app.navigationBars.buttons.firstMatch.tap()
        }
        for (tab, name) in [("Talk", "ai"), ("Library", "apps")] {
            app.tabBars.buttons[tab].tap()
            XCTAssertTrue(app.tabBars.buttons[tab].isSelected)
            capture(app, name: "screen-\(name)")
        }
    }

    func testNoteSurvivesRestartAndCanBeDeleted() throws {
        let app = XCUIApplication()
        app.launch()
        go("/apps/note", in: app)
        let title = "Automated note \(UUID().uuidString.prefix(8))"
        let body = "Local persistence verification"
        let titleField = app.textFields["Title"]
        XCTAssertTrue(titleField.waitForExistence(timeout: 10))
        titleField.tap(); titleField.typeText(title)
        let note = element("note-body", in: app)
        XCTAssertTrue(note.waitForExistence(timeout: 5))
        note.tap(); note.typeText(body)
        app.buttons["Add note"].tap()
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        go("/apps/note", in: app)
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
        go("/more/tools/notifications", in: app)
        let message = "UI sample \(UUID().uuidString.prefix(8))"
        let field = element("tools-notif-message", in: app)
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap(); field.typeText(message)
        let send = app.buttons["Send sample notification"]
        if !send.isHittable { app.swipeUp() }
        send.tap()
        XCTAssertTrue(app.staticTexts["Saved locally. Check SDK status for delivery."].waitForExistence(timeout: 5))
        app.terminate(); app.launch()
        go("/more/tools/recent-notifications", in: app)
        XCTAssertTrue(app.staticTexts[message].waitForExistence(timeout: 10))
        let row = app.cells.containing(.staticText, identifier: message).firstMatch
        XCTAssertTrue(row.buttons["Dismiss"].waitForExistence(timeout: 5))
        row.buttons["Dismiss"].tap()
        XCTAssertFalse(app.staticTexts[message].exists)
        capture(app, name: "sample-dismissed")
    }

    func testQuicklistToggleSurvivesRestart() throws {
        let app = XCUIApplication(); app.launch()
        go("/apps/quicklist", in: app)
        let name = "UI item \(UUID().uuidString.prefix(8))"
        type(name, into: "quicklist-draft", in: app)
        tap("action-glassapps-g2-quicklist-add", in: app)
        let item = app.buttons[name]
        XCTAssertNotNil(revealButton(name, in: app)); item.tap()
        app.terminate(); app.launch(); go("/apps/quicklist", in: app)
        XCTAssertNotNil(revealButton(name, in: app))
        XCTAssertEqual(app.buttons[name].value as? String, "Completed")
        let row = app.cells.containing(.button, identifier: name).firstMatch
        XCTAssertTrue(row.buttons["Delete"].waitForExistence(timeout: 5)); row.buttons["Delete"].tap()
        XCTAssertFalse(app.buttons[name].exists)
        capture(app, name: "quicklist-removed")
    }
}
