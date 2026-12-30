import XCTest
import EvenRealitiesTesting

/// The app on a simulator against a private host that runs the original firmware. No reply is made up.
@MainActor
class FirmwareUITestCase: XCTestCase {
    static let rows = ["G2_RIGHT": "action-devices-connect-g2", "G2_LEFT": "action-devices-connect-g2-left", "R1": "action-devices-connect-ring"]

    struct Frame { let sequence: Double; let peer: String; let characteristic: String; let sent: Bool; let hex: String }

    /// Starts the devices again and opens the app with its connection fixed to the host, which also works in a Release build.
    /// The firmware keeps state between connections, and its Bluetooth buffers run out after many of them.
    func launchWithHost(environment extra: [String: String] = [:]) async throws -> (XCUIApplication, EmulatorControl) {
        let environment = ProcessInfo.processInfo.environment
        guard let bridgeURL = environment["EVEN_UI_BRIDGE_URL"], !bridgeURL.isEmpty,
              let bridgeToken = environment["EVEN_UI_BRIDGE_TOKEN"], !bridgeToken.isEmpty,
              let controlURL = environment["EVEN_TEST_CONTROL_URL"].flatMap(URL.init(string:)),
              let controlToken = environment["EVEN_TEST_CONTROL_TOKEN"], !controlToken.isEmpty else {
            throw XCTSkip("Provide a private firmware host and bridge/control credentials to run device integration.")
        }
        continueAfterFailure = false
        let app = XCUIApplication(), control = EmulatorControl(url: controlURL, token: controlToken)
        app.terminate()
        _ = try await control.command("reset")
        app.launchEnvironment = extra.merging(["EVEN_UI_TEST": "1"]) { $1 }
        app.launch(emulator: bridgeURL, code: bridgeToken)
        return (app, control)
    }

    /// Opens Devices against the host and connects the named devices. Glasses take part with both lenses:
    /// when only the right one is connected, the firmware of the left one resets its radio after a while, which ends the link.
    func launchWithReadyDevices(_ roles: [String] = ["G2_RIGHT", "G2_LEFT", "R1"], environment: [String: String] = [:]) async throws -> (XCUIApplication, EmulatorControl) {
        let (app, control) = try await launchWithHost(environment: environment)
        connect(roles, in: app)
        return (app, control)
    }

    /// Starts a search on the Devices screen.
    func scan(in app: XCUIApplication) {
        go("/more/devices", in: app)
        until("the emulator is selected") { self.text("connection-kind", in: app).contains("Firmware emulator") }
        tap("action-devices-start-scan", in: app)
    }

    func connect(_ roles: [String], in app: XCUIApplication) {
        scan(in: app)
        connectFound(roles, in: app)
    }

    func connectFound(_ roles: [String], in app: XCUIApplication) {
        for role in roles { tap(Self.rows[role]!, in: app, timeout: 60) }
        for role in roles { waitForReady(role, in: app) }
    }

    /// The SDK gives up after three requests of ten seconds of device time each, and this then presses again, as a user would.
    /// On a busy computer the devices run at a fifteenth of real time, so those requests alone can take eight minutes.
    func waitForReady(_ role: String, in app: XCUIApplication) {
        until("\(role) is ready", 900) {
            let phase = self.phase(role, in: app)
            if phase == "failed" { self.tap(Self.rows[role]!, in: app) }
            return phase == "ready"
        }
    }

    func phase(_ role: String, in app: XCUIApplication) -> String { text("phase-\(role)", in: app).lowercased() }

    func element(_ id: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: id).firstMatch
    }

    /// Scrolls the open screen until the element is on it. A list builds only the rows near the visible ones.
    @discardableResult
    func reveal(_ id: String, in app: XCUIApplication) -> XCUIElement? {
        reveal(element(id, in: app), in: app) { $0.identifier == id }
    }

    /// Scrolls to a row by the words on it.
    func revealButton(_ label: String, in app: XCUIApplication) -> XCUIElement? {
        reveal(app.buttons[label].firstMatch, in: app) { $0.elementType == .button && $0.label == label }
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication, matches: (XCUIElementSnapshot) -> Bool) -> XCUIElement? {
        var down = true, turned = false, before = ""
        for _ in 0..<40 {
            guard let root = try? app.snapshot() else { return nil }
            let nodes = flat(root)
            let top = nodes.first { $0.elementType == .navigationBar }?.frame.maxY ?? 0
            let bottom = nodes.first { $0.elementType == .tabBar }?.frame.minY ?? root.frame.maxY
            if let found = nodes.first(where: matches) {
                if found.frame.midY > top && found.frame.midY < bottom { return element }
                scroll(by: found.frame.midY - (top + bottom) / 2, in: app)
                continue
            }
            let now = nodes.map { "\($0.label)\($0.frame.minY)" }.joined()
            if now == before {
                if turned { return nil }
                turned = true; down = false
            }
            before = now
            drag(up: down, in: app)
        }
        return nil
    }

    /// The identifiers on the open screen, read down to its end and then up to its start until there are enough of them.
    func identifiers(in app: XCUIApplication, enough: (Set<String>) -> Bool) -> Set<String> {
        var seen = Set<String>(), before = "", down = true
        for _ in 0..<80 {
            guard let root = try? app.snapshot() else { break }
            let nodes = flat(root), now = nodes.map { "\($0.label)\($0.frame.minY)" }.joined()
            seen.formUnion(nodes.map(\.identifier))
            if enough(seen) || (now == before && !down) { break }
            if now == before { down = false }
            before = now
            drag(up: down, in: app)
        }
        return seen
    }

    private func flat(_ node: XCUIElementSnapshot) -> [XCUIElementSnapshot] { [node] + node.children.flatMap(flat) }

    private func drag(up: Bool, in app: XCUIApplication) { scroll(by: up ? 450 : -450, in: app) }

    /// Moves the content by a distance in points. The hold at the end leaves no momentum that could skip a row.
    private func scroll(by distance: CGFloat, in app: XCUIApplication) {
        let step = min(abs(distance), 450) * (distance < 0 ? -1 : 1)
        let middle = app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.52))
        middle.withOffset(CGVector(dx: 0, dy: step / 2))
            .press(forDuration: 0.01, thenDragTo: middle.withOffset(CGVector(dx: 0, dy: -step / 2)), withVelocity: 1000, thenHoldForDuration: 0.3)
    }

    /// The text of an element, or nothing when the open screen does not have it.
    func text(_ id: String, in app: XCUIApplication) -> String {
        guard let found = reveal(id, in: app) else { return "" }
        return [found.label, found.value as? String ?? ""].filter { !$0.isEmpty }.joined(separator: " ")
    }

    func tap(_ id: String, in app: XCUIApplication, timeout: TimeInterval = 30) {
        until("\(id) can be pressed", timeout) { self.reveal(id, in: app)?.isEnabled == true }
        element(id, in: app).tap()
    }

    /// Types into a field, then moves the list a little, which puts away the keyboard that covers the tabs.
    func type(_ value: String, into id: String, in app: XCUIApplication) {
        guard let field = reveal(id, in: app) else { return XCTFail("Missing \(id)") }
        field.tap(); field.typeText(value)
        let above = app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.4))
        above.press(forDuration: 0.01, thenDragTo: above.withOffset(CGVector(dx: 0, dy: -60)), withVelocity: 1000, thenHoldForDuration: 0.1)
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 10), "The keyboard still covers the tabs")
    }

    func until(_ what: String, _ seconds: TimeInterval = 60, file: StaticString = #filePath, line: UInt = #line, _ condition: () -> Bool) {
        let end = Date().addingTimeInterval(seconds)
        while !condition() {
            guard Date() < end else {
                XCTFail("Timed out: \(what). At \(Date()) on screen: \(XCUIApplication().staticTexts.allElementsBoundByIndex.map(\.label))", file: file, line: line)
                return
            }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
    }

    /// Opens a screen from anywhere, through the tabs and rows a user would press.
    func go(_ path: String, in app: XCUIApplication) {
        let parts = path.split(separator: "/").map(String.init)
        let tab = app.tabBars.buttons[["ai": "Talk", "apps": "Library"][parts[0]] ?? "Gear"]
        tab.tap()
        if parts.count > 1 && !app.navigationBars[tab.label].exists { tab.tap() }
        guard parts.count > 1 else { return }
        XCTAssertTrue(app.navigationBars[tab.label].waitForExistence(timeout: 10))
        if parts[0] == "more" { tap("tab-\(parts[1])", in: app) }
        if path == "/more/devices" {
            XCTAssertTrue(app.navigationBars["Devices"].waitForExistence(timeout: 10))
            // A fixed connection says so before the screen shows the device controls.
            if app.buttons["connection-close"].exists { app.closeLockNotice() }
        }
        if parts[0] == "apps" || parts.count > 2 {
            let title = parts.last!.split(separator: "-").map(\.capitalized).joined(separator: " ")
            guard let row = revealButton(title, in: app) else { return XCTFail("No row for \(path)") }
            row.tap()
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 10), "Wrong screen for \(path)")
        }
    }

    /// Keeps the screen and its accessibility tree with the test results.
    func capture(_ app: XCUIApplication, name: String) {
        let evidence = XCTAttachment(screenshot: app.screenshot())
        evidence.name = name
        evidence.lifetime = .keepAlways
        add(evidence)
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = name + "-tree"
        tree.lifetime = .keepAlways
        add(tree)
    }

    // MARK: What the firmware received and sent

    func frames(_ control: EmulatorControl, since: Double = 0) async throws -> [Frame] {
        guard case .array(let events) = try await control.command("events", params: ["since": .number(since), "limit": .number(100_000)]) else { return [] }
        return events.compactMap { entry in
            guard case .object(let event) = entry, case .number(let sequence)? = event["seq"], case .string(let kind)? = event["kind"],
                  case .object(let data)? = event["data"], kind == "wire_in" || kind == "wire_out",
                  case .string(let peer)? = data["peer"], case .string(let characteristic)? = data["characteristic"], case .string(let hex)? = data["hex"] else { return nil }
            return Frame(sequence: sequence, peer: peer, characteristic: characteristic, sent: kind == "wire_in", hex: hex.lowercased())
        }
    }

    /// Presses until the device receives a frame that fits: a request that starts while another runs is refused.
    @discardableResult
    func press(_ id: String, in app: XCUIApplication, _ control: EmulatorControl, reaches peer: String = "g2_r", where fits: (String) -> Bool) async throws -> [String] {
        let since = try await mark(control)
        for _ in 0..<6 {
            tap(id, in: app)
            let end = Date().addingTimeInterval(15)
            while Date() < end {
                let seen = try await writes(control, peer, since: since)
                if seen.contains(where: fits) { return seen }
                try await Task.sleep(nanoseconds: 300_000_000)
            }
        }
        XCTFail("\(id) did not reach \(peer)")
        return []
    }

    func mark(_ control: EmulatorControl) async throws -> Double { try await frames(control).map(\.sequence).max() ?? 0 }

    /// Hex of each frame that the phone wrote and the firmware received.
    func writes(_ control: EmulatorControl, _ peer: String, since: Double) async throws -> [String] {
        try await frames(control, since: since).filter { $0.sent && $0.peer == peer }.map(\.hex)
    }

    func untilFrames(_ what: String, _ control: EmulatorControl, since: Double, seconds: TimeInterval = 60, _ condition: ([Frame]) -> Bool) async throws {
        let end = Date().addingTimeInterval(seconds)
        while true {
            let seen = try await frames(control, since: since)
            if condition(seen) { return }
            guard Date() < end else { return XCTFail("Timed out: \(what). Frames: \(seen.map { "\($0.peer) \($0.sent ? "in" : "out") \($0.hex.prefix(80))" })") }
            try await Task.sleep(nanoseconds: 300_000_000)
        }
    }
}
