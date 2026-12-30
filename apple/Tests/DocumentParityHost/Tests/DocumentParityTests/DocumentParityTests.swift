import EvenExampleData
import EvenRealities
import Foundation
import XCTest

@MainActor
final class DocumentParityTests: XCTestCase {
    func testToolsNotesAndQuicklistRestoreThroughTheFeature() async throws {
        try withDirectory { directory in
            do {
                let storage = try AppStorage(directory: directory.path)
                let tools = store(storage, .toolsSettings, in: directory)
                XCTAssertEqual(tools.storageStatus, .missing)
                XCTAssertNil(tools.error)
                tools.addNote(title: " Kept ", body: " across restarts ")
                tools.addItem("Call home", nowMs: 4_323_283_200_000)
                tools.toggleItem(try XCTUnwrap(tools.items.first).id)
                XCTAssertNil(try storage.readDocument(document: .g2AppsData))
            }
            let reopened = try AppStorage(directory: directory.path)
            let tools = store(reopened, .toolsSettings, in: directory)
            XCTAssertEqual(tools.storageStatus, .loaded)
            XCTAssertNil(tools.error)
            XCTAssertEqual(tools.notes.first?.title, "Kept")
            XCTAssertEqual(tools.notes.first?.body, "across restarts")
            XCTAssertEqual(tools.items.first?.title, "Call home")
            XCTAssertEqual(tools.items.first?.done, true)
            XCTAssertEqual(tools.items.first?.timestamp, 4_323_283_200_000)
        }
    }

    func testG2QuicklistRestoresThroughTheFeature() async throws {
        try withDirectory { directory in
            let id: UUID
            do {
                let storage = try AppStorage(directory: directory.path)
                let apps = store(storage, .g2AppsData, in: directory)
                apps.addItem("Buy lenses")
                id = try XCTUnwrap(apps.items.first).id
            }
            let reopened = try AppStorage(directory: directory.path)
            let apps = store(reopened, .g2AppsData, in: directory)
            XCTAssertNil(apps.error)
            XCTAssertEqual(apps.items.first?.id, id)
            XCTAssertEqual(apps.items.first?.title, "Buy lenses")
            XCTAssertNil(try reopened.readDocument(document: .toolsSettings))
        }
    }

    func testG2CorruptionBlocksLegacyFallbackAndPreservesTheDocument() async throws {
        try withDirectory { directory in
            let storage = try AppStorage(directory: directory.path)
            let legacy = LocalFeatureStore(url: directory.appendingPathComponent("g2_apps_data.native.json"))
            legacy.addItem("Already on disk")
            let file = directory.appendingPathComponent("g2_apps_data.json")
            let raw = Data("not json".utf8)
            try raw.write(to: file)
            let apps = store(storage, .g2AppsData, in: directory)
            XCTAssertEqual(apps.storageStatus, .corrupt)
            XCTAssertTrue(apps.error?.contains("Parsing g2_apps_data.json failed") == true)
            XCTAssertTrue(apps.items.isEmpty)
            apps.addItem("Must not overwrite")
            XCTAssertEqual(try Data(contentsOf: file), raw)
        }
    }

    func testToolsDistinguishesMalformedUnsupportedAndUnreadableDocuments() async throws {
        try withDirectory { directory in
            let storage = try AppStorage(directory: directory.path)
            let file = directory.appendingPathComponent("tools_settings.json")
            for text in ["{broken", "[]", #"{"version":2,"notes":[],"items":[]}"#,
                         #"{"version":1,"notes":[],"items":[{"id":1,"title":"bad","done":false}]}"#] {
                let raw = Data(text.utf8)
                try raw.write(to: file)
                let tools = store(storage, .toolsSettings, in: directory)
                XCTAssertEqual(tools.storageStatus, .corrupt, text)
                XCTAssertTrue(tools.error?.contains("Parsing tools_settings.json failed") == true)
                tools.addNote(title: "Ignore", body: "Invalid storage")
                XCTAssertEqual(try Data(contentsOf: file), raw)
            }
            try FileManager.default.removeItem(at: file)
            try FileManager.default.createDirectory(at: file, withIntermediateDirectories: false)
            let tools = store(storage, .toolsSettings, in: directory)
            XCTAssertEqual(tools.storageStatus, .error)
            XCTAssertTrue(tools.error?.contains("Reading tools_settings.json failed") == true)
        }
    }

    func testToolsReportsWriteFailureWithoutReplacingTheSavedNoteAndAllowsRetry() async throws {
        try withDirectory { directory in
            let storage = try AppStorage(directory: directory.path)
            let tools = store(storage, .toolsSettings, in: directory)
            tools.addNote(title: "Saved", body: "original")
            let blocked = directory.appendingPathComponent("tools_settings.json.tmp")
            try FileManager.default.createDirectory(at: blocked, withIntermediateDirectories: false)
            var noteUpdates = 0
            tools.onNotesChanged = { _ in noteUpdates += 1 }
            tools.addNote(title: "Lost", body: "draft")
            XCTAssertEqual(tools.storageStatus, .error)
            XCTAssertTrue(tools.error?.contains("Writing tools_settings.json failed") == true)
            XCTAssertEqual(tools.notes.map(\.title), ["Saved"])
            XCTAssertEqual(store(storage, .toolsSettings, in: directory).notes.map(\.title), ["Saved"])
            XCTAssertEqual(noteUpdates, 0)
            try FileManager.default.removeItem(at: blocked)
            tools.addNote(title: "Retry", body: "draft")
            XCTAssertEqual(tools.storageStatus, .loaded)
            XCTAssertNil(tools.error)
            XCTAssertEqual(noteUpdates, 1)
        }
    }

    func testToolsMigratesLegacyFileOnTheFirstSuccessfulEdit() async throws {
        try withDirectory { directory in
            let legacy = LocalFeatureStore(url: directory.appendingPathComponent("tools_settings.native.json"))
            legacy.addNote(title: "Earlier", body: "Saved before migration")
            legacy.addItem("Buy milk")
            legacy.toggleItem(try XCTUnwrap(legacy.items.first).id)
            let storage = try AppStorage(directory: directory.path)
            let tools = store(storage, .toolsSettings, in: directory)
            XCTAssertEqual(tools.notes.first?.id, legacy.notes.first?.id)
            XCTAssertEqual(tools.items.first?.id, legacy.items.first?.id)
            tools.addNote(title: "New", body: "after upgrade")
            let reopened = store(try AppStorage(directory: directory.path), .toolsSettings, in: directory)
            XCTAssertEqual(reopened.notes.map(\.title), ["New", "Earlier"])
            XCTAssertEqual(reopened.items.first?.title, "Buy milk")
            XCTAssertEqual(reopened.items.first?.done, true)
        }
    }

    private func store(_ storage: AppStorage, _ document: AppDocument, in directory: URL) -> LocalFeatureStore {
        let name = document == .toolsSettings ? "tools_settings" : "g2_apps_data"
        return LocalFeatureStore(document: "\(name).json", legacyURL: directory.appendingPathComponent("\(name).native.json"),
                                 read: { try storage.readDocument(document: document) },
                                 write: { try storage.writeDocument(document: document, text: $0) },
                                 isCorrupt: { error in
                                     if let native = error as? StorageError, case .InvalidJson = native { return true }
                                     return false
                                 })
    }

    private func withDirectory(_ action: (URL) throws -> Void) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try action(directory)
    }
}
