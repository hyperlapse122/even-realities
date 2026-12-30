import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Client for the inference bridge that the user runs on their computer.
@MainActor
public struct HostInference {
    public typealias Send = (URLRequest) async throws -> (Data, HTTPURLResponse)

    private let baseURL: URL
    private let send: Send

    public init(baseURL: URL = URL(string: "http://127.0.0.1:17865")!, send: @escaping Send) {
        self.baseURL = baseURL
        self.send = send
    }

    public func generate(_ request: InferenceRequest) async throws -> String {
        try await text("generate", ["instruction": request.instruction, "text": request.text])
    }

    public func transcribe(_ pcm: Data, language: String) async throws -> String {
        try await text("transcribe", ["pcm": pcm.base64EncodedString(), "language": language])
    }

    private func text(_ path: String, _ body: [String: String]) async throws -> String {
        var request = URLRequest(url: baseURL.appendingPathComponent(path))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONEncoder().encode(body)
        let data: Data, response: HTTPURLResponse
        do { (data, response) = try await send(request) } catch {
            try Task.checkCancellation()
            throw SpeechProviderFailure("Could not reach the local inference bridge on port \(baseURL.port ?? 80).")
        }
        try Task.checkCancellation()
        let reply = try? JSONDecoder().decode(Reply.self, from: data)
        guard (200..<300).contains(response.statusCode) else {
            if reply?.code == "ERR_MODEL_UNAVAILABLE" { throw ModelUnavailable("The Mac Apple Intelligence model is unavailable.") }
            throw SpeechProviderFailure("The local inference bridge returned HTTP \(response.statusCode).")
        }
        let text = reply?.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !text.isEmpty else { throw SpeechProviderFailure("The local inference bridge returned no text.") }
        return text
    }

    private struct Reply: Decodable {
        let text: String?
        let code: String?
    }
}
