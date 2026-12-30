import XCTest
import EvenExampleData

@MainActor
final class LocalFeatureStoreTests: XCTestCase {
    func testNotesAndQuicklistPersistAcrossStoreReload() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appendingPathComponent("library.json")
        let first = LocalFeatureStore(url: url)
        first.addNote(title: "", body: "  A note  ")
        first.addItem("  Buy milk  ")
        let note = try XCTUnwrap(first.notes.first)
        let item = try XCTUnwrap(first.items.first)
        first.toggleItem(item.id)
        let reloaded = LocalFeatureStore(url: url)
        XCTAssertEqual(reloaded.notes.first?.title, "Untitled")
        XCTAssertEqual(reloaded.notes.first?.body, "A note")
        XCTAssertEqual(reloaded.items.first?.title, "Buy milk")
        XCTAssertEqual(reloaded.items.first?.done, true)
        reloaded.editNote(note.id, title: "Edited", body: "Updated")
        reloaded.deleteItem(item.id)
        let again = LocalFeatureStore(url: url)
        XCTAssertEqual(again.notes.first?.title, "Edited")
        XCTAssertEqual(again.notes.first?.body, "Updated")
        XCTAssertTrue(again.items.isEmpty)
    }

    func testBlankInputsDoNotCreateItems() {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = LocalFeatureStore(url: url)
        store.addNote(title: "Title", body: " \n ")
        store.addItem(" ")
        XCTAssertTrue(store.notes.isEmpty)
        XCTAssertTrue(store.items.isEmpty)
    }

    func testQuicklistTimestampRetainsMillisecondsBeyond32Bits() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let store = LocalFeatureStore(url: url)
        let timestamp: UInt64 = 4_323_283_200_000
        store.addItem("Buy milk", nowMs: timestamp)
        XCTAssertEqual(store.items.first?.timestamp, timestamp)
        XCTAssertGreaterThan(timestamp, UInt64(UInt32.max))
        XCTAssertEqual(LocalFeatureStore(url: url).items.first?.timestamp, timestamp)
    }

    func testEarlierSecondBasedTimestampIsMigratedOnLoad() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let input: [String: Any] = ["notes": [], "items": [["id": UUID().uuidString, "title": "Legacy", "done": false, "timestamp": 1_700_000_000]]]
        try JSONSerialization.data(withJSONObject: input).write(to: url)
        XCTAssertEqual(LocalFeatureStore(url: url).items.first?.timestamp, 1_700_000_000_000)
    }

    func testCorruptStorageIsNotOverwrittenByAnEdit() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let original = Data("invalid saved data".utf8)
        try original.write(to: url)
        let store = LocalFeatureStore(url: url)
        XCTAssertNotNil(store.error)
        store.addNote(title: "Draft", body: "Must not overwrite")
        store.addItem("Must not overwrite")
        XCTAssertEqual(try Data(contentsOf: url), original)
        XCTAssertTrue(store.notes.isEmpty)
        XCTAssertTrue(store.items.isEmpty)
    }

    func testFailedWriteDoesNotPublishUnsavedNote() {
        let missingParent = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = LocalFeatureStore(url: missingParent.appendingPathComponent("notes.json"))
        var published = false
        store.onNotesChanged = { _ in published = true }
        store.addNote(title: "Draft", body: "unsaved")
        XCTAssertNotNil(store.error)
        XCTAssertTrue(store.notes.isEmpty)
        XCTAssertFalse(published)
    }

    func testItemsCallbackOnlyPublishesCommittedChanges() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = LocalFeatureStore(url: directory.appendingPathComponent("library.json"))
        var snapshots: [[String]] = []
        store.onItemsChanged = { snapshots.append($0.map(\.title)) }
        store.addItem("First")
        XCTAssertEqual(snapshots, [["First"]])
        try FileManager.default.removeItem(at: directory)
        try Data("not a directory".utf8).write(to: directory)
        store.addItem("Unsaved")
        XCTAssertEqual(snapshots, [["First"]])
        XCTAssertEqual(store.items.map(\.title), ["First"])
    }

    func testFailedQuicklistToggleRestoresSavedState() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = LocalFeatureStore(url: directory.appendingPathComponent("library.json"))
        store.addItem("Milk")
        let item = try XCTUnwrap(store.items.first)
        try FileManager.default.removeItem(at: directory)
        try Data("not a directory".utf8).write(to: directory)
        store.toggleItem(item.id)
        XCTAssertNotNil(store.error)
        XCTAssertEqual(store.items.first?.id, item.id)
        XCTAssertEqual(store.items.first?.done, false)
    }
}
