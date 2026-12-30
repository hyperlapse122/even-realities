import XCTest

extension XCUIApplication {
    /// Lists create a row only near the visible area, and a full swipe can jump past one. Scroll in short steps that
    /// stay above the keyboard, down first and then back up, or only up.
    func reveal(_ element: XCUIElement, steps: Int = 60, up: Bool = false) {
        for down in up ? [false] : [true, false] {
            for _ in 0..<steps {
                if element.exists && element.isHittable { return }
                scroll(down: down)
            }
        }
    }

    /// A drag, unlike a swipe, does not carry on after the finger lifts. It stays in the margin beside the rows, because a
    /// drag that starts on a text editor scrolls the text and leaves the list where it is.
    func scroll(down: Bool, by part: Double = 0.2) {
        let start = coordinate(withNormalizedOffset: CGVector(dx: 0.98, dy: down ? 0.25 + part : 0.25))
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: (down ? -part : part) * frame.height)))
    }

    /// Fixes the connection at launch, as a build for one emulator does. This also works in a Release build and saves nothing.
    func launch(emulator address: String, code: String) {
        launchEnvironment["EVEN_EMULATOR_WS_URL"] = address
        launchEnvironment["EVEN_EMULATOR_TOKEN"] = code
        launch()
    }

    /// Devices says that the connection is fixed before it shows the device controls.
    func closeLockNotice() {
        let close = buttons["connection-close"]
        XCTAssertTrue(close.waitForExistence(timeout: 10))
        close.tap()
        XCTAssertTrue(close.waitForNonExistence(timeout: 5))
    }
}
