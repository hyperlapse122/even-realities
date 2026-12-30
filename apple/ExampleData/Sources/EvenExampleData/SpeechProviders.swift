import Foundation

public enum SpeechSource: String {
    case apple, host, off

    public init(selection: String?) {
        self = selection.flatMap(Self.init(rawValue:)) ?? .off
    }

    public func requireEnabled() throws {
        guard self != .off else {
            throw SpeechProviderFailure("Voice transcription is off. Select a speech source in Even AI settings.")
        }
    }
}

public struct SpeechProviderFailure: LocalizedError, Equatable {
    public let message: String
    public var errorDescription: String? { message }

    public init(_ message: String) { self.message = message }
}

@MainActor
public struct SpeechProviders {
    public typealias Recognize = (Data, String) async throws -> String

    private let apple: Recognize
    private let host: Recognize

    public init(apple: @escaping Recognize, host: @escaping Recognize) {
        self.apple = apple
        self.host = host
    }

    public func transcribe(
        _ pcm: Data, language: String, source: SpeechSource, silenceMessage: String
    ) async throws -> String {
        try Task.checkCancellation()
        try source.requireEnabled()
        guard pcm.count.isMultiple(of: 2), hasAudiblePCM16(pcm) else {
            throw SpeechProviderFailure(silenceMessage)
        }
        let recognize = source == .apple ? apple : host
        do {
            let result = try await recognize(pcm, language)
            try Task.checkCancellation()
            let transcript = result.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !transcript.isEmpty else { throw SpeechProviderFailure("Speech recognition returned no text.") }
            return transcript
        } catch {
            try Task.checkCancellation()
            throw error
        }
    }
}

@MainActor
public enum SpeechRecognition {
    public typealias Completion = @MainActor (Result<String, Error>) -> Void
    public typealias Start = (@escaping Completion) -> () -> Void

    public static func run(start: Start) async throws -> String {
        let request = Request()
        defer {
            let stop = request.stop
            request.stop = nil
            stop?()
        }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                request.continuation = continuation
                guard !Task.isCancelled else {
                    request.finish(.failure(CancellationError()))
                    return
                }
                request.stop = start { [weak request] in request?.finish($0) }
            }
        } onCancel: {
            Task { @MainActor in request.finish(.failure(CancellationError())) }
        }
    }

    @MainActor
    private final class Request {
        var continuation: CheckedContinuation<String, Error>?
        var stop: (() -> Void)?

        func finish(_ result: Result<String, Error>) {
            guard let continuation else { return }
            self.continuation = nil
            continuation.resume(with: result)
        }
    }
}
