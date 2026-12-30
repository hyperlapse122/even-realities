import Foundation
import Combine

public struct LocalNotification: Codable, Identifiable, Equatable {
    public let id: Int64
    public let timeMs: Int64
    public let appName: String
    public let title: String
    public let subtitle: String
    public let message: String
}

@MainActor
public final class NotificationHistory: ObservableObject {
    private struct Store: Codable { var entries: [LocalNotification]; var lastID: Int64 }
    @Published public private(set) var entries: [LocalNotification] = []
    @Published public private(set) var error: String?
    private let url: URL
    private var writable = true
    private var lastID: Int64 = 0
    public var lastNotificationID: Int64 { lastID }
    public convenience init(filename: String) {
        self.init(url: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(filename))
    }
    public init(url: URL) {
        self.url = url
        do {
            let store = try JSONDecoder().decode(Store.self, from: Data(contentsOf: url))
            entries = store.entries; lastID = store.lastID
        }
        catch let failure as NSError where failure.domain == NSCocoaErrorDomain && failure.code == NSFileReadNoSuchFileError {}
        catch { writable = false; self.error = "Could not load notifications: \(error.localizedDescription)" }
    }
    @discardableResult public func add(appName: String, title: String, subtitle: String, message: String, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> LocalNotification? {
        guard writable else { return nil }
        let name = appName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, !message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { error = "Enter an app and message."; return nil }
        let maxID = max(lastID, entries.map(\.id).max() ?? 0)
        guard maxID < Int64.max else { error = "No notification IDs remain."; return nil }
        let item = LocalNotification(id: max(1, nowMs, maxID + 1), timeMs: max(0, nowMs), appName: name, title: title, subtitle: subtitle, message: message)
        guard save(Array(([item] + entries).prefix(12)), lastID: item.id) else { return nil }
        return item
    }
    public func remove(_ id: Int64) { _ = save(entries.filter { $0.id != id }) }
    public func clear() { _ = save([]) }
    private func save(_ items: [LocalNotification], lastID nextID: Int64? = nil) -> Bool {
        guard writable else { return false }
        do {
            let id = nextID ?? lastID
            try JSONEncoder().encode(Store(entries: items, lastID: id)).write(to: url, options: [.atomic, .completeFileProtection])
            lastID = id; entries = items; error = nil; return true
        } catch { self.error = "Could not save notifications: \(error.localizedDescription)"; return false }
    }
}
