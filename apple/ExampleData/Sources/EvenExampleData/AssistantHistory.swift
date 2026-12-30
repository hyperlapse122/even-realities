import Foundation
import Combine

public struct AssistantTurn: Codable, Identifiable, Equatable {
    public let id: UInt64
    public let turnId: UInt64
    public let createdAt: Int64
    public let question: String
    public let answer: String
}

private struct StoredHistory: Codable {
    let nextID: UInt64
    let turns: [AssistantTurn]
}

/// Local example-app history. It does not assert that a device accepted a turn.
@MainActor
public final class AssistantHistory: ObservableObject {
    @Published public private(set) var turns: [AssistantTurn] = []
    @Published public private(set) var error: String?
    private let url: URL
    private var loadFailed = false
    private var nextID: UInt64 = 1
    private let limit = 100

    public convenience init(filename: String) {
        self.init(url: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(filename))
    }

    public init(url: URL) {
        self.url = url
        do {
            let data = try Data(contentsOf: url)
            let stored = try JSONDecoder().decode(StoredHistory.self, from: data)
            guard stored.turns.count <= limit, stored.nextID > (stored.turns.map(\.id).max() ?? 0) else { throw CocoaError(.coderReadCorrupt) }
            turns = stored.turns
            nextID = stored.nextID
        } catch let failure as NSError where failure.domain == NSCocoaErrorDomain && failure.code == NSFileReadNoSuchFileError {
            turns = []
        } catch {
            turns = []
            loadFailed = true
            self.error = "Could not load conversation history: \(error.localizedDescription)"
        }
    }

    @discardableResult
    public func append(question: String, answer: String, now: Int64 = Int64(Date().timeIntervalSince1970)) -> AssistantTurn? {
        let question = question.trimmingCharacters(in: .whitespacesAndNewlines)
        let answer = answer.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !question.isEmpty, !answer.isEmpty else { error = "Both the question and reply are required."; return nil }
        guard !loadFailed else { return nil }
        guard nextID < UInt64.max else { error = "Conversation history IDs are exhausted."; return nil }
        let turn = AssistantTurn(id: nextID, turnId: nextID, createdAt: now, question: question, answer: answer)
        var next = turns + [turn]
        if next.count > limit { next.removeFirst(next.count - limit) }
        return persist(next, nextID: nextID + 1) ? turn : nil
    }

    public func remove(id: UInt64) { guard !loadFailed else { return }; _ = persist(turns.filter { $0.id != id }) }

    public func clear() {
        if persist([]) { loadFailed = false }
    }

    private func persist(_ next: [AssistantTurn], nextID: UInt64? = nil) -> Bool {
        do {
            let id = nextID ?? self.nextID
            try JSONEncoder().encode(StoredHistory(nextID: id, turns: next)).write(to: url, options: [.atomic, .completeFileProtection])
            turns = next
            self.nextID = id
            error = nil
            return true
        } catch {
            self.error = "Could not save conversation history: \(error.localizedDescription)"
            return false
        }
    }
}
