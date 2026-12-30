import Foundation

/// Example-app text and pagination. Firmware packet encoding remains in Rust.
public struct TelepromptScript: Equatable, Identifiable {
    public let id: String
    public let title: String
    public let body: String
    public init(id: String, title: String, body: String) {
        self.id = id; self.title = title; self.body = body
    }

    public static func custom(title: String, body: String) -> TelepromptScript {
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let body = body.trimmingCharacters(in: .whitespacesAndNewlines)
        return TelepromptScript(id: "custom", title: title.isEmpty ? "Custom script" : title,
                                body: body.isEmpty ? "No teleprompt content to display." : body)
    }

    public var pages: [TelepromptPage] {
        let lines = body.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n").components(separatedBy: "\n")
        return stride(from: 0, to: lines.count, by: 4).enumerated().map { index, start in
            let pageLines = Array(lines[start..<min(start + 4, lines.count)])
            return TelepromptPage(key: "teleprompt:\(id):page:\(index)", text: pageLines.joined(separator: "\n"), lineCount: pageLines.count)
        }
    }
}

public struct TelepromptPage: Equatable {
    public let key: String
    public let text: String
    public let lineCount: Int
}
