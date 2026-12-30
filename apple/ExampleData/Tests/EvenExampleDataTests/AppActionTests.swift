import EvenExampleData
import Foundation
import XCTest

/// Compares the app's source with the original action inventory. The app itself needs Xcode to run.
final class AppActionTests: XCTestCase {
    private struct Action: Decodable, Hashable { let id: String; let testID: String; let tab: String }
    private struct Route: Decodable { let path: String; let actions: [Action] }
    private struct Inventory: Decodable { let actions: [Action] }

    private static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    private static let app = root.appendingPathComponent("apple/Example/EvenRealitiesExample")

    private func original() throws -> [Action] {
        try JSONDecoder().decode(Inventory.self, from: Data(contentsOf: Self.root.appendingPathComponent("docs/migration/parity/actions.json"))).actions
    }
    private func routes() throws -> [Route] {
        try JSONDecoder().decode([Route].self, from: Data(contentsOf: Self.app.appendingPathComponent("routes.json")))
    }
    private func source() throws -> String {
        try FileManager.default.contentsOfDirectory(at: Self.app, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "swift" }.map { try String(contentsOf: $0, encoding: .utf8) }.joined(separator: "\n")
    }

    func testTwelveAppSectionsOwnEveryAppActionOnce() throws {
        let sections = try routes().filter { $0.path.hasPrefix("/apps/") }
        XCTAssertEqual(sections.count, 12)
        XCTAssertTrue(sections.allSatisfy { !$0.actions.isEmpty })
        let owned = sections.flatMap(\.actions).map(\.id).filter { $0.hasPrefix("action.glassapps.") }
        XCTAssertEqual(owned.sorted(), try original().filter { $0.tab == "glassapps" }.map(\.id).sorted())
        let screen = try source()
        for section in sections { XCTAssertTrue(screen.contains("destination.path == \"\(section.path)\""), section.path) }
        for action in sections.flatMap(\.actions) { XCTAssertEqual(action.testID, action.id.replacingOccurrences(of: ".", with: "-")) }
    }

    /// Either the generic action row draws the action, or its own control carries the identifier.
    func testEveryAiAndAppActionHasAnIdentifiedControl() throws {
        let source = try source()
        let rows = try XCTUnwrap(source.range(of: "destination.actions.filter"))
        let excluded = source[rows.lowerBound...].prefix(while: { $0 != "\n" })
        let owned = source.range(of: "enum GlassFeatureActions").map { source[$0.lowerBound...].prefix(while: { $0 != "}" }) } ?? ""
        let actions = try original().filter { ["ai", "glassapps"].contains($0.tab) } + [
            "g2-even-hub-show", "g2-even-hub-close", "ring-read-config", "ring-start-hrv", "ring-time-sync",
        ].map { Action(id: "action.console.\($0)", testID: "action-console-\($0)", tab: "console") }
        XCTAssertEqual(actions.filter { $0.tab == "ai" }.count, 18)
        let missing = actions.filter { action in
            let generic = !excluded.contains("\"\(action.id)\"") && !owned.contains("\"\(action.id)\"") && !action.id.hasPrefix("action.ai.g2-even-ai-")
            return !generic && !source.contains(action.testID)
        }
        XCTAssertEqual(missing.map(\.id), [])
    }

    func testLimitsAreShownNextToTheirActions() throws {
        let text = appActionConstraints.values.joined(separator: "\n")
        for word in ["2.5.0.14", "DashboardExt", "MAC", "picker", "firmware bundle"] { XCTAssertTrue(text.contains(word), word) }
        let source = try source()
        let known = Set(try original().map(\.id))
        for id in appActionConstraints.keys {
            XCTAssertTrue(known.contains(id), id)
            XCTAssertTrue(source.contains("ActionConstraint(id: \"\(id)\")") || id == "action.glassapps.g2-retry-ring-bind", id)
        }
        XCTAssertTrue(source.contains("ActionConstraint(id: action.id)"))
    }

    func testScreensDefaultToAppleInferenceAndSpeech() throws {
        let source = try source()
        for (key, name) in [("inferenceProvider", "inference"), ("aiSpeechSource", "speech")] {
            let stored = source.components(separatedBy: "AppStorage(\"\(key)\")").dropFirst().map { $0.prefix { $0 != "\n" } }
            XCTAssertFalse(stored.isEmpty)
            XCTAssertTrue(stored.allSatisfy { $0.hasSuffix("= \"apple\"") }, name)
            let read = source.components(separatedBy: "string(forKey: \"\(key)\")").dropFirst()
            XCTAssertTrue(read.allSatisfy { $0.hasPrefix(" ?? \"apple\"") }, name)
        }
    }
}
