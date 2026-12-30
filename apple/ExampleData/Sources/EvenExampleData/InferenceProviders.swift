import Foundation

public enum InferenceProvider: String {
    case apple, host, mock

    /// Apple is the default. An unknown saved value is an error, not a silent mock.
    public init(selection: String?) throws {
        guard let selection else { self = .apple; return }
        guard let provider = Self(rawValue: selection) else { throw SpeechProviderFailure("Select an inference provider in settings.") }
        self = provider
    }
}

public struct InferenceRequest: Equatable {
    public let text: String
    public let instruction: String

    public init(text: String, instruction: String) {
        self.text = text
        self.instruction = instruction
    }

    public static func answer(_ question: String) -> Self {
        Self(text: question, instruction: "Answer the user's question concisely.")
    }

    public static func translate(_ text: String, to language: String) -> Self {
        Self(text: "Target language: \(language)\nText: \(text)",
             instruction: "Translate the supplied text into the requested language. Return only the translation.")
    }

    public static func summarize(_ turns: [String]) -> Self {
        Self(text: turns.joined(separator: "\n"),
             instruction: "Summarize the supplied transcript in a few concise sentences. Return only the summary.")
    }
}

public struct ModelUnavailable: LocalizedError, Equatable {
    public let reason: String
    public var errorDescription: String? { reason }

    public init(_ reason: String) { self.reason = reason }
}

public enum InferenceResult: Equatable {
    case answer(String)
    case demo(String)
    case fallback(sample: String, reason: String)
}

@MainActor
public struct InferenceProviders {
    public typealias Generate = (InferenceRequest) async throws -> String

    private let appleAvailability: () async -> ModelUnavailable?
    private let apple: Generate
    private let host: Generate

    public init(appleAvailability: @escaping () async -> ModelUnavailable?, apple: @escaping Generate, host: @escaping Generate) {
        self.appleAvailability = appleAvailability
        self.apple = apple
        self.host = host
    }

    public func generate(
        _ request: InferenceRequest, provider: InferenceProvider = .apple, demo: () -> String
    ) async throws -> InferenceResult {
        try Task.checkCancellation()
        do {
            let text: String
            switch provider {
            case .mock:
                return .demo(demo())
            case .host:
                text = try await host(request)
            case .apple:
                let unavailable = await appleAvailability()
                try Task.checkCancellation()
                if let unavailable { throw unavailable }
                text = try await apple(request)
            }

            try Task.checkCancellation()
            let answer = text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !answer.isEmpty else { throw EmptyAnswer() }
            return .answer(answer)
        } catch {
            try Task.checkCancellation()
            if let unavailable = error as? ModelUnavailable {
                return .fallback(sample: demo(), reason: unavailable.reason)
            }
            throw error
        }
    }

    private struct EmptyAnswer: LocalizedError {
        var errorDescription: String? { "The inference provider returned no text." }
    }
}
