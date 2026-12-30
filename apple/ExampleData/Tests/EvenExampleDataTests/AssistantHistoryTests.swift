import XCTest
import EvenExampleData

@MainActor
final class AssistantHistoryTests: XCTestCase {
    func testTurnsPersistAndKeepStableIdsAfterDeletion() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appendingPathComponent("history.json")
        let history = AssistantHistory(url: url)
        XCTAssertNil(history.append(question: " ", answer: "Answer", now: 10))
        let first = try XCTUnwrap(history.append(question: " First ", answer: " Reply ", now: 10))
        let second = try XCTUnwrap(history.append(question: "Second", answer: "Other", now: 11))
        XCTAssertEqual(first.question, "First")
        XCTAssertEqual(second.id, first.id + 1)
        let restored = AssistantHistory(url: url)
        XCTAssertEqual(restored.turns, [first, second])
        restored.remove(id: first.id)
        XCTAssertEqual(AssistantHistory(url: url).turns, [second])
        restored.remove(id: second.id)
        XCTAssertEqual(restored.append(question: "Third", answer: "Next")?.id, second.id + 1)
    }

    func testCorruptHistoryIsNotOverwrittenByAppend() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let invalid = Data("not json".utf8)
        try invalid.write(to: url)
        let history = AssistantHistory(url: url)
        XCTAssertNotNil(history.error)
        XCTAssertNil(history.append(question: "Q", answer: "A"))
        XCTAssertEqual(try Data(contentsOf: url), invalid)
        history.clear()
        XCTAssertNotNil(history.append(question: "Q", answer: "A"))
    }
}
