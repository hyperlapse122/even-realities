import XCTest
@testable import EvenExampleData

@MainActor final class NotificationHistoryTests: XCTestCase {
    func testRetainsNewestTwelveAndRestores() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let history = NotificationHistory(url: url)
        for i in 0..<15 { XCTAssertNotNil(history.add(appName: "Message", title: "", subtitle: "", message: "\(i)", nowMs: 100)) }
        XCTAssertEqual(history.entries.count, 12)
        XCTAssertEqual(Set(history.entries.map(\.id)).count, 12)
        XCTAssertEqual(NotificationHistory(url: url).entries, history.entries)
        history.remove(history.entries[0].id)
        XCTAssertEqual(NotificationHistory(url: url).entries.count, 11)
        history.clear()
        XCTAssertTrue(NotificationHistory(url: url).entries.isEmpty)
        let next = NotificationHistory(url: url)
        XCTAssertEqual(next.add(appName: "Message", title: "", subtitle: "", message: "new", nowMs: 100)?.id, 115)
    }
    func testCorruptHistoryIsNotOverwritten() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let bytes = Data("broken".utf8); try bytes.write(to: url)
        let history = NotificationHistory(url: url)
        XCTAssertNil(history.add(appName: "Message", title: "", subtitle: "", message: "Hello"))
        XCTAssertNotNil(history.error)
        XCTAssertEqual(try Data(contentsOf: url), bytes)
    }
}
