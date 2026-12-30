import Foundation
import Combine

public struct LocalNote: Codable, Identifiable {
    public let id: UUID
    public var title: String
    public var body: String
}

public struct LocalItem: Codable, Identifiable {
    public let id: UUID
    public var title: String
    public var done: Bool
    public let timestamp: UInt64

    public var wireID: UInt32 { UInt32(id.uuidString.prefix(8), radix: 16) ?? 0 }

    init(id: UUID, title: String, done: Bool, timestamp: UInt64) {
        self.id = id; self.title = title; self.done = done; self.timestamp = timestamp
    }

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        id = try values.decode(UUID.self, forKey: .id)
        title = try values.decode(String.self, forKey: .title)
        done = try values.decode(Bool.self, forKey: .done)
        let stored = try values.decodeIfPresent(UInt64.self, forKey: .timestamp) ?? 0
        // Versions of this example stored contemporary Unix seconds; migrate those values to milliseconds.
        timestamp = (1_000_000_000...9_999_999_999).contains(stored) ? stored * 1000 : stored
    }
}

private struct LocalData: Codable {
    var version: Int?
    var notes: [LocalNote]
    var items: [LocalItem]
}

@MainActor
public final class LocalFeatureStore: ObservableObject {
    public enum StorageStatus: Equatable {
        case missing, loaded, corrupt, error
    }

    @Published public private(set) var notes: [LocalNote] = []
    @Published public private(set) var items: [LocalItem] = []
    @Published public private(set) var tools = ToolsValues()
    @Published public private(set) var error: String?
    @Published public private(set) var storageStatus: StorageStatus = .missing
    public var onNotesChanged: (([LocalNote]) -> Void)?
    public var onItemsChanged: (([LocalItem]) -> Void)?
    private let write: (Data) throws -> Void
    private let filename: String
    private let version: Int?
    private let keepsTools: Bool
    private var canWrite = true
    private var savedNotes: [LocalNote] = []
    private var savedItems: [LocalItem] = []

    public convenience init(filename: String) {
        self.init(url: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(filename))
    }

    public convenience init(url: URL) {
        self.init(filename: url.lastPathComponent, version: nil, legacyURL: nil, keepsTools: false, legacyTools: { nil },
                  read: { try Self.readFile(url) },
                  write: { try $0.write(to: url, options: [.atomic, .completeFileProtection]) },
                  isCorrupt: { _ in false })
    }

    /// `legacyTools` reads the tool choices of an earlier build. A document that keeps no tool choices passes nil.
    public convenience init(document filename: String, legacyURL: URL, legacyTools: (() -> ToolsValues?)? = nil,
                            read: () throws -> String?, write: @escaping (String) throws -> Void,
                            isCorrupt: (Error) -> Bool) {
        self.init(filename: filename, version: 1, legacyURL: legacyURL, keepsTools: legacyTools != nil, legacyTools: legacyTools ?? { nil },
                  read: { try read().map { Data($0.utf8) } },
                  write: { try write(String(decoding: $0, as: UTF8.self)) },
                  isCorrupt: isCorrupt)
    }

    private init(filename: String, version: Int?, legacyURL: URL?, keepsTools: Bool, legacyTools: () -> ToolsValues?,
                 read: () throws -> Data?, write: @escaping (Data) throws -> Void,
                 isCorrupt: (Error) -> Bool) {
        self.filename = filename
        self.write = write
        self.version = version
        self.keepsTools = keepsTools
        let data: Data
        let fromDocument: Bool
        do {
            if let raw = try read() {
                data = raw
                fromDocument = true
            } else if let legacyURL, let raw = try Self.readFile(legacyURL) {
                data = raw
                fromDocument = false
            } else {
                if keepsTools { tools = legacyTools() ?? ToolsValues() }
                return
            }
        } catch {
            let corrupt = isCorrupt(error)
            storageStatus = corrupt ? .corrupt : .error
            let action = corrupt ? "Parsing" : "Reading"
            self.error = "\(action) \(filename) failed: \(error.localizedDescription)"
            canWrite = false
            return
        }
        do {
            let stored = try JSONDecoder().decode(LocalData.self, from: data)
            if fromDocument, let version, stored.version != version {
                throw DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "Unsupported document version"))
            }
            notes = stored.notes
            items = stored.items
            savedNotes = stored.notes
            savedItems = stored.items
            if keepsTools, let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] {
                tools = ToolsValues(json: object, fallback: legacyTools() ?? ToolsValues())
            }
            storageStatus = .loaded
        } catch {
            storageStatus = .corrupt
            self.error = "Parsing \(filename) failed: \(error)"
            canWrite = false
        }
    }

    private static func readFile(_ url: URL) throws -> Data? {
        do {
            return try Data(contentsOf: url)
        } catch let failure as NSError where failure.domain == NSCocoaErrorDomain && failure.code == NSFileReadNoSuchFileError {
            return nil
        }
    }

    public func addNote(title: String, body: String) {
        guard canWrite else { return }
        let clean = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { error = "Enter note content."; return }
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        notes.insert(LocalNote(id: UUID(), title: trimmedTitle.isEmpty ? "Untitled" : trimmedTitle, body: clean), at: 0)
        save()
    }

    public func deleteNote(_ id: UUID) { guard canWrite else { return }; notes.removeAll { $0.id == id }; save() }

    public func editNote(_ id: UUID, title: String, body: String) {
        guard canWrite else { return }
        let clean = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { error = "Enter note content."; return }
        guard let index = notes.firstIndex(where: { $0.id == id }) else { return }
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        notes[index].title = name.isEmpty ? "Untitled" : name
        notes[index].body = clean
        save()
    }

    public func addItem(_ title: String, nowMs: UInt64 = UInt64(Date().timeIntervalSince1970 * 1000)) {
        guard canWrite else { return }
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { error = "Enter an item first."; return }
        var item = LocalItem(id: UUID(), title: title, done: false, timestamp: nowMs)
        while item.wireID == 0 || items.contains(where: { $0.wireID == item.wireID }) {
            item = LocalItem(id: UUID(), title: title, done: false, timestamp: nowMs)
        }
        items.append(item)
        save()
    }

    public func toggleItem(_ id: UUID) {
        guard canWrite else { return }
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        items[index].done.toggle()
        save()
    }

    public func deleteItem(_ id: UUID) { guard canWrite else { return }; items.removeAll { $0.id == id }; save() }

    public func renameItem(_ id: UUID, title: String) {
        guard canWrite else { return }
        let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { error = "Enter an item first."; return }
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        items[index].title = name
        save()
    }

    /// A choice that cannot be saved still applies until the app closes. False when it was not saved.
    @discardableResult
    public func updateTools(_ change: (inout ToolsValues) throws -> Void) rethrows -> Bool {
        var next = tools
        try change(&next)
        tools = next
        guard canWrite else { return false }
        return save()
    }

    /// What the tools screens say about the saved file.
    public var storageText: String {
        switch storageStatus {
        case .missing: "Saved tools: nothing saved yet, showing defaults"
        case .loaded: "Saved tools: loaded"
        case .corrupt: "Saved tools: the saved file is damaged, so defaults are shown and changes last until the app closes"
        case .error: "Saved tools: \(error ?? "unknown storage error")"
        }
    }

    private func encoded() throws -> Data {
        let data = try JSONEncoder().encode(LocalData(version: version, notes: notes, items: items))
        guard keepsTools, let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { return data }
        return try JSONSerialization.data(withJSONObject: object.merging(tools.json) { $1 })
    }

    @discardableResult
    private func save() -> Bool {
        do {
            let data = try encoded()
            try write(data)
            savedNotes = notes
            savedItems = items
            error = nil
            storageStatus = .loaded
            onNotesChanged?(notes)
            onItemsChanged?(items)
            return true
        } catch {
            notes = savedNotes
            items = savedItems
            storageStatus = .error
            self.error = "Writing \(filename) failed: \(error.localizedDescription)"
            return false
        }
    }
}

