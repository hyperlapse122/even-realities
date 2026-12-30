import XCTest

/// The connection form against a real firmware bridge.
final class ConnectionSwitchUITests: XCTestCase {
    private var app: XCUIApplication!
    private var address = ""
    private var code = ""

    override func setUpWithError() throws {
        continueAfterFailure = false
        let environment = ProcessInfo.processInfo.environment
        guard let url = environment["EVEN_UI_BRIDGE_URL"], !url.isEmpty,
              let token = environment["EVEN_UI_BRIDGE_TOKEN"], !token.isEmpty else {
            throw XCTSkip("Provide a private firmware host to run the connection form.")
        }
        (address, code) = (url, token)
        app = XCUIApplication()
        openDevices()
        useBluetooth()
    }

    /// Leaves the simulator as other tests expect it: on Bluetooth, with no saved emulator.
    override func tearDown() {
        guard app != nil else { return }
        openDevices()
        useBluetooth()
    }

    func testRejectedCodeShowsWhyAndKeepsBluetooth() {
        fill(address, code: "ABCD2345")
        app.buttons["use-emulator"].tap()
        let reason = app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] 'pairing code' AND label CONTAINS[c] 'reject'")).firstMatch
        XCTAssertTrue(reason.waitForExistence(timeout: 20), app.debugDescription)
        XCTAssertTrue(app.navigationBars["Devices"].exists)
        XCTAssertTrue(uses("Bluetooth", within: 5))
        openDevices()
        XCTAssertTrue(uses("Bluetooth"), "A rejected emulator was saved")
    }

    func testEmulatorIsRestoredWithItsFormAndCanBeLeft() {
        fill(address, code: code)
        app.buttons["use-emulator"].tap()
        XCTAssertTrue(uses("Firmware emulator"))
        openDevices()
        XCTAssertTrue(uses("Firmware emulator"), "The emulator was not restored")
        app.reveal(app.textFields["bridge-url"])
        XCTAssertEqual(app.textFields["bridge-url"].value as? String, address)
        app.reveal(app.secureTextFields["bridge-token"])
        XCTAssertEqual((app.secureTextFields["bridge-token"].value as? String)?.count, code.count, "The code can be retyped")
        XCTAssertTrue(app.buttons["use-emulator"].isEnabled)

        app.reveal(app.buttons["Use Bluetooth"], up: true)
        app.buttons["Use Bluetooth"].tap()
        XCTAssertTrue(uses("Bluetooth"))
        openDevices()
        XCTAssertTrue(uses("Bluetooth"), "The emulator came back after Bluetooth was chosen")
    }

    /// 192.0.2.1 is reserved for documentation, so that check never finishes by itself.
    func testLeavingTheFormDropsARunningCheck() {
        fill(address, code: code)
        app.buttons["use-emulator"].tap()
        XCTAssertTrue(uses("Firmware emulator"))
        for leave in ["back", "tab"] {
            fill("ws://192.0.2.1:47811/", code: nil)
            app.buttons["use-emulator"].tap()
            XCTAssertTrue(app.buttons["Cancel check"].waitForExistence(timeout: 5), leave)
            app.reveal(app.buttons["Use Bluetooth"], up: true)
            XCTAssertFalse(app.buttons["Use Bluetooth"].isEnabled, leave)
            if leave == "back" {
                app.navigationBars.buttons.firstMatch.tap()
                XCTAssertTrue(app.navigationBars["My glasses"].waitForExistence(timeout: 5))
                XCTAssertTrue(app.navigationBars["Devices"].waitForNonExistence(timeout: 5), "A tap during the transition is lost")
                let connection = app.descendants(matching: .any).matching(identifier: "home-connection").firstMatch
                declineSavingTheCode(over: connection)
                app.reveal(connection, up: true)
                connection.tap()
            } else {
                app.tabBars.buttons["Talk"].tap()
                XCTAssertTrue(app.tabBars.buttons["Talk"].isSelected)
                app.tabBars.buttons.firstMatch.tap()
            }
            XCTAssertTrue(app.navigationBars["Devices"].waitForExistence(timeout: 5), leave)
            XCTAssertTrue(uses("Firmware emulator"), leave)
            XCTAssertFalse(app.buttons["Cancel check"].exists, leave)
            XCTAssertTrue(app.buttons["Use Bluetooth"].isEnabled, leave)
        }
        openDevices()
        XCTAssertTrue(uses("Firmware emulator"))
        app.reveal(app.textFields["bridge-url"])
        XCTAssertEqual(app.textFields["bridge-url"].value as? String, address, "The dropped check was saved")
    }

    /// iOS takes the address and the hidden code for a login and may offer to save them when the form closes. Its sheet
    /// belongs to another process and is in no accessibility tree, so its Not Now button has only a place on the screen.
    /// Without the sheet, that place is an empty section header. The sheet can miss a tap, so this tries a few times.
    private func declineSavingTheCode(over control: XCUIElement) {
        let covered = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isHittable == false"), object: control)
        guard XCTWaiter.wait(for: [covered], timeout: 5) == .completed else { return }
        for _ in 0..<5 {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.33, dy: 0.614)).tap()
            let free = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isHittable == true"), object: control)
            if XCTWaiter.wait(for: [free], timeout: 4) == .completed { return }
        }
        XCTFail("The save sheet stayed")
    }

    private func openDevices() {
        app.terminate()
        app.launch()
        let connection = app.descendants(matching: .any).matching(identifier: "home-connection").firstMatch
        XCTAssertTrue(connection.waitForExistence(timeout: 10))
        connection.tap()
        XCTAssertTrue(app.navigationBars["Devices"].waitForExistence(timeout: 5))
    }

    private func useBluetooth() {
        let button = app.buttons["Use Bluetooth"]
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: button)
        XCTAssertEqual(XCTWaiter.wait(for: [enabled], timeout: 40), .completed)
        button.tap()
        XCTAssertTrue(uses("Bluetooth"))
    }

    /// The first row names the connection in use. A section of the form has the same name as the emulator.
    private func uses(_ name: String, within seconds: TimeInterval = 30) -> Bool {
        let row = app.descendants(matching: .any).matching(identifier: "connection-kind").firstMatch
        app.reveal(row, up: true)
        let named = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", "Current transport, \(name)"), object: row)
        let matches = XCTWaiter.wait(for: [named], timeout: seconds) == .completed
        if !matches { add(XCTAttachment(string: app.debugDescription)) }
        return matches
    }

    private func fill(_ url: String, code: String?) {
        replace(app.textFields["bridge-url"], with: url)
        if let code { replace(app.secureTextFields["bridge-token"], with: code) }
        app.reveal(app.buttons["use-emulator"])
    }

    private func replace(_ field: XCUIElement, with text: String) {
        app.reveal(field)
        field.tap()
        let current = field.value as? String ?? ""
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.98, dy: 0.5)).tap()
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count) + text)
    }
}
