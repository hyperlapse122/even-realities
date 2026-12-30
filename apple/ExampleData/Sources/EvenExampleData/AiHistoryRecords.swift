import Foundation

/// One conversation from a glasses history page.
public struct AiHistoryRecord: Identifiable, Equatable {
    public let stableID: Int64
    public let createdAt: Int64
    public let time: String?
    public let topic: String?
    public let topicID: Int64?
    public let anchorID: Int64?
    public let askID: Int64?
    public let replyID: Int64?
    public let question: String?
    public let reply: String?
    public let skillInstance: Int64?
    public let skill: String?
    public let agent: String?
    public let direction: String
    public var id: String { "\(stableID):\(createdAt)" }

    private static let skills = ["None", "Brightness", "Translate", "Notifications", "Teleprompt", "Navigation", "Conversation",
                                 "Quicklist", "Auto brightness", "Note", "Calendar", "EvenHub", "Terminal", "Even AI"]

    /// Newest first. A record that arrives again replaces the earlier copy.
    public static func list(packets: [String]) -> [AiHistoryRecord] {
        var records: [String: AiHistoryRecord] = [:]
        for packet in packets {
            guard let root = try? JSONSerialization.jsonObject(with: Data(packet.utf8)) as? [String: Any],
                  let page = (root["history"] as? [String: Any])?["pageItem"] as? [String: Any],
                  let record = AiHistoryRecord(page: page) else { continue }
            records[record.id] = record
        }
        return records.values.sorted { ($0.createdAt, $0.stableID) > ($1.createdAt, $1.stableID) }
    }

    private init?(page: [String: Any]) {
        guard let record = page["record"] as? [String: Any] else { return nil }
        func object(_ key: String) -> [String: Any]? { record[key] as? [String: Any] }
        func text(_ value: Any?) -> String? { (value as? String).flatMap { $0.isEmpty ? nil : $0 } }
        func positive(_ value: Any?) -> Int64? { (value as? NSNumber).flatMap { $0.int64Value > 0 ? $0.int64Value : nil } }
        let head = page["topic"] as? [String: Any]
        createdAt = (record["createdAtUtcS"] as? NSNumber)?.int64Value ?? 0
        askID = positive(object("ask")?["id"])
        replyID = positive(object("reply")?["id"])
        stableID = replyID ?? askID.map { $0 + 1 } ?? createdAt
        time = text(head?["timeText"])
        topic = text(head?["title"])
        topicID = positive(head?["topicId"])
        anchorID = positive(head?["anchorId"])
        question = text(object("ask")?["text"]) ?? text(object("prompt")?["text"])
        reply = text(object("reply")?["text"])
        skillInstance = positive(object("skill")?["skillInstanceId"])
        skill = object("skill").map { info in
            let id = (info["skillId"] as? NSNumber)?.intValue ?? 0
            return Self.skills.indices.contains(id) ? Self.skills[id] : "Skill \(id)"
        }
        agent = text(object("agentSwitchInfo")?["primaryText"])
        let code = (page["direction"] as? NSNumber)?.intValue ?? 0
        direction = [1: "Latest", 2: "Older", 3: "Newer"][code] ?? "Code \(code)"
    }
}
