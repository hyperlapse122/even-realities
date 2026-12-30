import XCTest

/// Drives the app with real touches for `tools/parity/live.py`, which owns every assertion.
///
/// A target is an accessibility identifier, or what a person reads, such as a button's words or a
/// field's label: `text=…` for all of it, `has=…` for a part. `tab=…` is a tab by its name.
/// Only a loopback address is accepted, so a physical phone cannot be driven by mistake.
@MainActor
final class MatrixDriverTests: XCTestCase {
    private struct Command: Decodable {
        let seq: Int64
        let op: String
        let target: String?
        let screen: String?
        let text: String?
        let value: Double?
    }

    private struct Failure: Error {
        let reason: String
        init(_ reason: String) { self.reason = reason }
    }

    private let app = XCUIApplication()
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    func testRunsUntilDone() async throws {
        guard let address = ProcessInfo.processInfo.environment["EVEN_MATRIX_DRIVER"] else {
            throw XCTSkip("tools/parity/live.py starts this test")
        }
        guard let base = URLComponents(string: address), base.scheme == "http", base.host == "127.0.0.1",
              base.path.range(of: "^/[a-zA-Z0-9_-]{32}$", options: .regularExpression) != nil, let url = base.url else {
            throw Failure("Only the driver channel on this computer is accepted")
        }
        // The system parts of the app, such as the file dialog, follow this too.
        app.launchArguments += ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        skipIdleWaits()
        var last: Int64 = 0
        let deadline = ContinuousClock.now + .seconds(8 * 3600)
        while ContinuousClock.now < deadline {
            guard let command = try await next(url) else { continue }
            guard command.seq > last else { throw Failure("Out of order") }
            last = command.seq
            var answer: [String: Any]
            do {
                answer = try perform(command)
                answer["ok"] = true
            } catch {
                answer = ["ok": false, "error": (error as? Failure)?.reason ?? String(describing: Swift.type(of: error))]
            }
            answer["seq"] = command.seq
            try await post(url, answer)
            if command.op == "done" { return }
        }
        XCTFail("Driver deadline expired")
    }

    /// The app shows progress and live counters, so XCTest's wait for a still app costs seconds per gesture.
    /// The driver looks twice before each touch instead. Without this private method the waits simply stay.
    private func skipIdleWaits() {
        let name = NSSelectorFromString("waitForQuiescenceIncludingAnimationsIdle:usingActivity:isPreEvent:")
        guard let type = NSClassFromString("XCUIApplicationProcess"), let method = class_getInstanceMethod(type, name) else { return }
        let nothing: @convention(block) (AnyObject, Bool, Bool, Bool) -> Void = { _, _, _, _ in }
        method_setImplementation(method, imp_implementationWithBlock(nothing))
    }

    // MARK: Channel

    private func next(_ base: URL) async throws -> Command? {
        let (data, response) = try await URLSession.shared.data(for: URLRequest(url: base.appendingPathComponent("next"), timeoutInterval: 30))
        switch (response as? HTTPURLResponse)?.statusCode {
        case 204: return nil
        case 200: return try JSONDecoder().decode(Command.self, from: data)
        default: throw Failure("Driver channel refused the request")
        }
    }

    private func post(_ base: URL, _ body: [String: Any]) async throws {
        var request = URLRequest(url: base.appendingPathComponent("result"), timeoutInterval: 30)
        request.httpMethod = "POST"
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (_, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw Failure("Driver channel refused the result") }
    }

    // MARK: One look at the accessibility tree

    @MainActor
    private struct Look {
        @MainActor struct Node {
            let element: XCUIElementSnapshot
            let parent: Int?
            var frame: CGRect { element.frame }
            var type: XCUIElement.ElementType { element.elementType }
        }
        private(set) var nodes: [Node] = []

        init(_ root: XCUIElementSnapshot) { add(root, parent: nil) }

        private mutating func add(_ element: XCUIElementSnapshot, parent: Int?) {
            nodes.append(Node(element: element, parent: parent))
            let index = nodes.count - 1
            for child in element.children { add(child, parent: index) }
        }

        func find(_ target: String) -> Int? {
            // SwiftUI does not pass an identifier on to a tab.
            if target.hasPrefix("tab=") {
                guard let bar = first(.tabBar) else { return nil }
                return descendants(bar).first { nodes[$0].type == .button && nodes[$0].element.label == target.dropFirst(4) }
            }
            return nodes.indices.first { index in
                let element = nodes[index].element
                guard element.frame.width > 0, element.frame.height > 0 else { return false }
                if target.hasPrefix("text=") { return words(element).contains(String(target.dropFirst(5))) }
                if target.hasPrefix("has=") { return words(element).contains { $0.contains(target.dropFirst(4)) } }
                return element.identifier == target
            }
        }

        func words(_ element: XCUIElementSnapshot) -> [String] {
            guard element.elementType != .secureTextField else { return [element.label, element.placeholderValue ?? ""] }
            return [element.label, element.value as? String ?? "", element.placeholderValue ?? ""]
        }

        func ancestors(_ index: Int) -> [Int] {
            Array(sequence(first: index) { self.nodes[$0].parent })
        }

        func descendants(_ index: Int) -> [Int] {
            nodes.indices.filter { $0 != index && ancestors($0).contains(index) }
        }

        func first(_ type: XCUIElement.ElementType) -> Int? { nodes.indices.first { nodes[$0].type == type } }

        /// What is left of the page between the bars, the status line and the keyboard.
        func viewport(_ page: Int) -> CGRect {
            var area = nodes[page].frame.intersection(nodes[0].frame)
            if let bar = first(.navigationBar) {
                let top = max(area.minY, nodes[bar].frame.maxY)
                area = CGRect(x: area.minX, y: top, width: area.width, height: max(0, area.maxY - top))
            }
            let keyboard = first(.keyboard)
            for cover in [first(.tabBar), keyboard, find("action-status")].compactMap({ $0 }) {
                // The suggestion bar stands on the keyboard, outside its frame.
                let top = nodes[cover].frame.minY - (cover == keyboard ? 56 : 0)
                if top > area.minY { area.size.height = min(area.height, top - area.minY) }
            }
            return area
        }

        func shows(_ node: Int, on page: Int) -> Bool {
            let area = viewport(page), middle = nodes[node].frame.midY
            return area.minY + 4 <= middle && middle <= area.maxY - 4
        }

        /// What tells the rows on the screen apart. A tall row counts while any part of it shows.
        func shown(on page: Int) -> Set<String> {
            let area = viewport(page)
            return Set(nodes.indices.compactMap { index in
                let element = nodes[index].element, name = element.identifier.isEmpty ? element.label : element.identifier
                return !name.isEmpty && !name.hasPrefix("Vertical scroll bar") && index != page && ancestors(index).contains(page) && element.frame.intersects(area) ? name : nil
            })
        }

        func layout(_ page: Int) -> [String] {
            nodes[page].element.children.map { "\($0.frame)" }
        }
    }

    private func look() throws -> Look { Look(try app.snapshot()) }

    /// The current viewport, on to the end of the page, then through it from its top.
    private func locate(_ target: String, screen: String?, touch: Bool) throws -> (Look, Int)? {
        var view = try look()
        guard let screen, let first = view.find("screen-\(screen)") else { return view.find(target).map { (view, $0) } }
        var page = first
        if touch, typed {
            // Right after typing the tree can still miss the keyboard, and a touch would land on one of its keys.
            typed = false
            if app.keyboards.firstMatch.waitForExistence(timeout: 2) { try dismissKeyboard() }
            view = try look()
            guard let now = view.find("screen-\(screen)") else { return nil }
            page = now
        }
        // A field with the keyboard keeps a made-up place in the tree while it is scrolled away. Letting go of it ends that.
        if touch, view.first(.keyboard) != nil, view.find(target).map({ view.ancestors($0).contains(page) && !view.shows($0, on: page) }) ?? true {
            try dismissKeyboard()
            view = try look()
            guard let now = view.find("screen-\(screen)") else { return nil }
            page = now
        }
        var forward = true
        // A row that is off the screen can stand at a stale place in the tree. Two moves toward it show whether it does.
        var chances = 2
        reach = 0.7
        for _ in 0..<120 {
            if let node = view.find(target), chances > 0 || !view.ancestors(node).contains(page) || view.shows(node, on: page) {
                let area = view.viewport(page), frame = view.nodes[node].frame
                let inPage = view.ancestors(node).contains(page)
                if !touch || !inPage || view.shows(node, on: page) {
                    guard touch, inPage else { return (view, node) }
                    // A touch on a page that still moves only stops it.
                    let again = try look()
                    if let still = again.find(target), again.nodes[still].frame == frame, again.find("screen-\(screen)").map({ again.shows(still, on: $0) }) == true { return (again, still) }
                    view = again
                    guard let now = view.find("screen-\(screen)") else { return nil }
                    page = now
                    continue
                }
                // In the tree, but under a bar or the keyboard. Bring it to the middle.
                chances -= 1
                let distance = min(max(frame.midY - area.midY, -area.height * 0.7), area.height * 0.7)
                guard let moved = try scroll(view, page: page, by: distance) else { throw Failure("Covered element at \(frame) in \(area)") }
                (view, page) = moved
            } else if let moved = try scroll(view, page: page, by: view.viewport(page).height * (forward ? reach : -reach)) {
                (view, page) = moved
            } else if forward {
                forward = false
            } else {
                return nil
            }
        }
        return nil
    }

    /// The last command typed, so the keyboard may still be there.
    private var typed = false

    /// The part of the viewport that one move covers while looking for an element.
    private var reach: CGFloat = 0.7

    /// Moves the page by less than it shows. Nil at the end of the page.
    private func scroll(_ view: Look, page: Int, by distance: CGFloat) throws -> (Look, Int)? {
        guard var now = try drag(view, page: page, by: distance) else { return nil }
        // A busy computer can turn the drag into a fling, which jumps over rows.
        let before = view.shown(on: page)
        for _ in 0..<4 where now.0.shown(on: now.1).isDisjoint(with: before) {
            // Going back alone can end where it began, so the next moves are shorter too.
            reach = max(reach * 0.6, 0.2)
            guard let back = try drag(now.0, page: now.1, by: -distance / 2) else { break }
            now = back
        }
        return now
    }

    /// Drags the page by its margin and holds at the end, so it does not keep moving. Nil if it stays.
    private func drag(_ view: Look, page: Int, by distance: CGFloat) throws -> (Look, Int)? {
        let area = view.viewport(page), identifier = view.nodes[page].element.identifier
        guard area.height > 40 else { return nil }
        let from = CGPoint(x: area.minX + 6, y: distance > 0 ? area.maxY - 12 : area.minY + 12)
        let to = CGPoint(x: from.x, y: min(max(from.y - distance, area.minY + 4), area.maxY - 4))
        // A page that is just being redrawn can swallow a drag, so one drag without effect is not the end yet.
        for _ in 0..<2 {
            at(from).press(forDuration: 0.02, thenDragTo: at(to), withVelocity: 1000, thenHoldForDuration: 0.4)
            var moved = try look()
            guard var again = moved.find(identifier) else { return nil }
            // Past its end a page springs back.
            for _ in 0..<20 {
                let before = moved.layout(again)
                moved = try look()
                guard let now = moved.find(identifier) else { return nil }
                again = now
                if moved.layout(again) == before { break }
            }
            if moved.layout(again) != view.layout(page) { return (moved, again) }
        }
        return nil
    }

    private func at(_ point: CGPoint) -> XCUICoordinate {
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: point.x, dy: point.y))
    }

    // MARK: Commands

    private static let controls: Set<XCUIElement.ElementType> = [.button, .switch, .toggle, .slider, .textField, .secureTextField, .textView, .link, .stepper]
    private static let fields: Set<XCUIElement.ElementType> = [.textField, .secureTextField, .textView]

    private func perform(_ command: Command) throws -> [String: Any] {
        switch command.op {
        case "done": return [:]
        case "back": try back(); return [:]
        case "screenshot": return ["png": try screenshot()]
        case "tree":
            guard try look().find("bridge-token") == nil else { throw Failure("The pairing form is open") }
            return ["tree": app.debugDescription]
        case "pick": try pickNewestPhoto(); return [:]
        default: break
        }
        guard let target = command.target else { throw Failure("Missing target") }
        // A system question covers the app, but the app's own tree does not show it.
        if command.op != "read" { while allowSystemAlert() {} }
        if command.op == "tap", target.hasPrefix("tab=") { try dismissKeyboard() }
        if command.op != "read" { try declineToSavePassword() }
        var found = try locate(target, screen: command.screen, touch: command.op != "read")
        if found == nil, try declineToSavePassword() {
            found = try locate(target, screen: command.screen, touch: command.op != "read")
        }
        guard var (view, index) = found else {
            if let choice = systemChoice(target) {
                guard command.op != "read" else { return ["text": choice.label, "enabled": choice.isEnabled] }
                guard command.op == "tap" else { throw Failure("Not a text field") }
                guard choice.isEnabled else { throw Failure("Disabled element") }
                choice.tap()
                // An earlier run can have left a file with this name, and then the dialog asks once more.
                let replace = app.buttons["Replace"], name = app.textFields["DOCPicker.filenameTextField"]
                let deadline = ContinuousClock.now + .seconds(20)
                while name.exists || replace.exists, ContinuousClock.now < deadline {
                    if replace.exists { replace.tap() }
                }
                guard !name.exists else { throw Failure("The system dialog stays open") }
                return [:]
            }
            if command.op == "read" { return ["text": NSNull()] }
            throw Failure("Missing element")
        }
        if command.op == "read" { return read(view, index) }
        let control = control(view, index)
        guard view.nodes[control].element.isEnabled else { throw Failure("Disabled element") }
        switch command.op {
        case "tap":
            touch(view, control)
            if !target.hasPrefix("tab=") { try touchAgainIfOpen(view, control, target, command.screen) }
        case "type":
            typed = true
            try type(command.text ?? "", view, index, target, command.screen)
        case "slide":
            lastSlide = nil
            guard let value = command.value else { throw Failure("Missing value") }
            for _ in 0..<40 {
                if try step(view, index, toward: value) { return [:] }
                guard let next = try locate(target, screen: command.screen, touch: true) else { break }
                (view, index) = next
            }
            throw Failure("Value not reached")
        default: throw Failure("Unknown operation")
        }
        return [:]
    }

    /// The file dialog runs in a process of its own, and a look at the app can miss some of its buttons. A query finds them.
    private func systemChoice(_ target: String) -> XCUIElement? {
        guard target.hasPrefix("text="), app.textFields["DOCPicker.filenameTextField"].exists else { return nil }
        let choice = app.buttons.matching(NSPredicate(format: "label == %@", String(target.dropFirst(5)))).firstMatch
        return choice.exists ? choice : nil
    }

    private func control(_ view: Look, _ index: Int) -> Int {
        view.ancestors(index).prefix(4).first { Self.controls.contains(view.nodes[$0].type) } ?? index
    }

    private func touch(_ view: Look, _ index: Int) {
        let node = view.nodes[index]
        // A switch spans its row, but only the knob's end answers a touch.
        let knob = node.type == .switch && node.frame.width > 100
        at(CGPoint(x: knob ? node.frame.maxX - 34 : node.frame.midX, y: node.frame.midY)).tap()
    }

    /// A dialog or menu that is still appearing ignores a touch. A choice in it closes it, so one that stays needs another touch.
    private func touchAgainIfOpen(_ first: Look, _ index: Int, _ target: String, _ screen: String?) throws {
        func isOver(_ view: Look, _ node: Int) -> Bool {
            guard let screen else { return false }
            // An open dialog can take the page behind it out of the tree.
            guard let page = view.find("screen-\(screen)") else { return true }
            return !view.ancestors(node).contains(page)
        }
        guard isOver(first, index) else { return }
        for attempt in 0..<3 {
            let deadline = ContinuousClock.now + .seconds(4)
            var view = try look()
            while let node = view.find(target), isOver(view, node), ContinuousClock.now < deadline { view = try look() }
            guard let node = view.find(target), isOver(view, node), attempt < 2 else { return }
            touch(view, control(view, node))
        }
    }

    private func read(_ view: Look, _ index: Int) -> [String: Any] {
        let control = control(view, index), element = view.nodes[control].element
        guard view.nodes[index].type != .secureTextField else { return ["text": NSNull(), "enabled": element.isEnabled] }
        var said: [String] = []
        for node in [index] + view.descendants(index) where view.nodes[node].type != .secureTextField {
            let snapshot = view.nodes[node].element
            var words = [snapshot.label]
            if ![.switch, .toggle].contains(snapshot.elementType) { words.append(snapshot.value as? String ?? "") }
            for word in words where !word.isEmpty && !said.contains(word) { said.append(word) }
        }
        if [.switch, .toggle].contains(element.elementType) { said.append(element.value as? String == "1" ? "[on]" : "[off]") }
        return ["text": said.joined(separator: " "), "enabled": element.isEnabled]
    }

    private func type(_ text: String, _ view: Look, _ index: Int, _ target: String, _ screen: String?) throws {
        guard let field = ([index] + view.descendants(index) + view.ancestors(index).prefix(3)).first(where: { Self.fields.contains(view.nodes[$0].type) }) else {
            throw Failure("Not a text field")
        }
        let node = view.nodes[field], secure = node.type == .secureTextField
        at(CGPoint(x: node.frame.maxX - 6, y: node.frame.midY)).tap()
        guard app.keyboards.firstMatch.waitForExistence(timeout: 5) else { throw Failure("No keyboard") }
        for _ in 0..<3 {
            app.typeKey("a", modifierFlags: .command)
            app.typeText(text.isEmpty ? XCUIKeyboardKey.delete.rawValue : text)
            if secure { return }
            guard let (now, found) = try locate(target, screen: screen, touch: false) else { break }
            if now.words(now.nodes[found].element).contains(text) || now.descendants(found).contains(where: { now.words(now.nodes[$0].element).contains(text) }) { return }
        }
        throw Failure("Text not entered")
    }

    /// One touch closer to the value. True when it shows the value.
    private func step(_ view: Look, _ index: Int, toward value: Double) throws -> Bool {
        let node = view.nodes[index]
        if let slider = ([index] + view.descendants(index)).first(where: { view.nodes[$0].type == .slider }) {
            let element = view.nodes[slider].element
            guard let shown = number(element.value as? String ?? "") else { throw Failure("No slider value") }
            if shown == value { return true }
            // Drags the knob from where it is. The first points of a drag do not move it, so the next one adds what was lost.
            let frame = element.frame, inset: CGFloat = 19
            let perUnit = (frame.width - 2 * inset) / 100
            if let last = lastSlide { slideLoss = max(0, min(30, abs(last.asked) - abs(CGFloat(shown - last.from) * perUnit))) }
            let away = CGFloat(value - shown) * perUnit
            let asked = away + (away < 0 ? -slideLoss : slideLoss)
            lastSlide = (shown, asked)
            let from = CGPoint(x: frame.minX + inset + CGFloat(shown) * perUnit, y: frame.midY)
            at(from).press(forDuration: 0.1, thenDragTo: at(CGPoint(x: from.x + asked, y: from.y)), withVelocity: 120, thenHoldForDuration: 0.2)
            return false
        }
        let nearby = view.descendants(index) + (node.parent.map { view.descendants($0) } ?? [])
        guard let shown = ([index] + nearby).lazy.compactMap({ self.number(view.nodes[$0].element.label) ?? self.number(view.nodes[$0].element.value as? String ?? "") }).first else {
            throw Failure("No stepper value")
        }
        if shown == value { return true }
        let name = shown < value ? "Increment" : "Decrement"
        guard let button = nearby.first(where: { view.nodes[$0].type == .button && view.nodes[$0].element.label.hasSuffix(name) }) else { throw Failure("Not a slider or stepper") }
        touch(view, button)
        return false
    }

    private var lastSlide: (from: Double, asked: CGFloat)?
    private var slideLoss: CGFloat = 0

    private func number(_ words: String) -> Double? {
        words.range(of: "-?[0-9]+(\\.[0-9]+)?", options: .regularExpression).flatMap { Double(words[$0]) }
    }

    /// Pulls the page down past the keyboard, as a person does.
    private func dismissKeyboard() throws {
        for _ in 0..<2 {
            let view = try look()
            guard let keyboard = view.first(.keyboard), view.nodes[keyboard].frame.minY < view.nodes[0].frame.maxY else { return }
            let window = view.nodes[0].frame, top = view.nodes[keyboard].frame.minY
            // The status line stands on the keyboard and does not scroll.
            let status = view.find("action-status").map { view.nodes[$0].frame.minY } ?? top
            at(CGPoint(x: 6, y: min(top - 60, status - 16))).press(forDuration: 0.02, thenDragTo: at(CGPoint(x: 6, y: window.maxY - 8)), withVelocity: 1000, thenHoldForDuration: 0.05)
            if app.keyboards.firstMatch.waitForNonExistence(timeout: 2) { return }
        }
        throw Failure("The keyboard stays open")
    }

    private func back() throws {
        let view = try look()
        if let cancel = view.find("text=Cancel") { return touch(view, cancel) }
        // The area around an open menu closes it. With nothing to leave there is nothing to do.
        let menu = app.otherElements["PopoverDismissRegion"], previous = app.navigationBars.buttons.firstMatch
        if menu.exists { menu.tap() } else if previous.exists { previous.tap() }
    }

    /// Never the pairing form, even though its code is masked.
    private func screenshot() throws -> String {
        for _ in 0..<12 {
            let view = try look()
            let window = view.nodes[0].frame
            let form = ["bridge-url", "bridge-token"].compactMap(view.find).filter { view.nodes[$0].frame.intersects(window) }
            guard let field = form.first else {
                return XCUIScreen.main.screenshot().pngRepresentation.base64EncodedString()
            }
            guard let page = view.ancestors(field).first(where: { view.nodes[$0].element.identifier.hasPrefix("screen-") }),
                  try scroll(view, page: page, by: 320) != nil else { break }
        }
        throw Failure("The pairing form is open")
    }

    /// The system lists the newest photo first.
    private func pickNewestPhoto() throws {
        let grid = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier == %@ OR label == %@", "PXGGridLayout-Group", "PXGGridLayout-Group")).firstMatch
        let photo = grid.images.firstMatch
        guard photo.waitForExistence(timeout: 20) else { throw Failure("No photo in the picker") }
        photo.tap()
        guard grid.waitForNonExistence(timeout: 20) else { throw Failure("The photo picker stayed open") }
    }

    /// iOS takes the pairing code for a password and offers to save it, some time after the form closes.
    @discardableResult
    private func declineToSavePassword() throws -> Bool {
        let view = try look()
        guard view.first(.sheet) != nil, let decline = view.find("text=Not Now") ?? view.find("text=지금 안 함") else { return false }
        touch(view, decline)
        return app.sheets.firstMatch.waitForNonExistence(timeout: 5)
    }

    private func allowSystemAlert() -> Bool {
        let alert = springboard.alerts.firstMatch
        guard alert.exists else { return false }
        for name in ["Allow", "OK", "Allow While Using App", "허용", "확인", "앱을 사용하는 동안 허용"] where alert.buttons[name].exists {
            alert.buttons[name].tap()
            return true
        }
        return false
    }
}
