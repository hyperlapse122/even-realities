import Foundation

/// The microphone part of the SDK's Even AI snapshot.
public struct GlassesMicrophone: Decodable, Equatable {
    public let pending: Bool
    public let armed: Bool
    public let capturing: Bool
    public let captureReady: Bool
    /// `voice` for a spoken question, `recent` for a requested one, `timed` for a capture that its caller takes.
    public let captureSource: String?

    public static func decode(snapshot: String) throws -> GlassesMicrophone {
        struct Snapshot: Decodable { let mic: GlassesMicrophone }
        return try JSONDecoder().decode(Snapshot.self, from: Data(snapshot.utf8)).mic
    }

    public static func unavailableReason(rightReady: Bool, leftReady: Bool, transportSupported: Bool, decoderSupported: Bool) -> String? {
        if !rightReady { return "Connect the right lens to use the glasses microphone." }
        if !transportSupported { return "This firmware emulator does not support the left lens microphone." }
        if !leftReady { return "Connect the left lens to use the glasses microphone." }
        if !decoderSupported { return "The LC3 decoder is unavailable in this build." }
        return nil
    }
}

@MainActor
public protocol VoiceQuestionSession: AnyObject {
    /// Returns the SDK error, if it refused the request.
    func submitVoiceAction(_ action: String, payload: String) -> String?
    func microphone() throws -> GlassesMicrophone
    /// Each capture is returned once.
    func takeCapture() -> Data?
}

/// Decides which glasses audio is a question for the speech provider.
@MainActor
public final class VoiceQuestions {
    private var prepared: UInt64?
    private var applied: (generation: UInt64, enabled: Bool)?

    public init() {}

    /// Prepares voice wake once per connection. The SDK then listens for spoken questions, only while a speech source is on.
    /// A refused request is sent again at the next call.
    @discardableResult
    public func connectionChanged(generation: UInt64?, source: SpeechSource, emulator: Bool, session: VoiceQuestionSession) -> String? {
        guard let generation else { prepared = nil; applied = nil; return nil }
        var refusal: String?
        if prepared != generation {
            // Emulated glasses ignore a new wake while a session from before an app restart is still open, so it ends first.
            refusal = session.submitVoiceAction("action.ai.g2-even-ai-initialize", payload: #"{"renode":\#(emulator)}"#)
            prepared = refusal == nil ? generation : nil
        }
        let enabled = source != .off
        guard applied?.generation != generation || applied?.enabled != enabled else { return refusal }
        applied = (generation, enabled)
        let error = session.submitVoiceAction("action.ai.g2-even-ai-set-auto-capture", payload: #"{"enable":\#(enabled)}"#)
        if error != nil { applied = nil }
        return refusal ?? error
    }

    /// Returns finished speech that the SDK detected. Audio that arrives while an answer is pending is dropped.
    public func spokenQuestion(active: Bool, busy: Bool, session: VoiceQuestionSession) throws -> Data? {
        let microphone = try session.microphone()
        guard microphone.captureReady, microphone.captureSource == "voice", let pcm = session.takeCapture() else { return nil }
        return active && !busy ? pcm : nil
    }

    /// Returns what the glasses heard since the current wake.
    public func recentQuestion(source: SpeechSource, session: VoiceQuestionSession) throws -> Data {
        try source.requireEnabled()
        if let error = session.submitVoiceAction("action.ai.g2-even-ai-capture-recent", payload: "{}") {
            throw SpeechProviderFailure(Self.message(error))
        }
        guard let pcm = session.takeCapture() else { throw SpeechProviderFailure(Self.message("no_recent_audio")) }
        return pcm
    }

    private static func message(_ error: String) -> String {
        if error.contains("recent_audio_too_quiet") { return "Recent glasses audio is too quiet. Speak closer to the glasses and try again." }
        if error.contains("no_recent_audio") { return "No recent glasses audio. Speak during the current wake and try again." }
        if error.contains("firmware wake is required") { return "Wake Even AI on the firmware emulator, speak, and try again." }
        if error.contains("left G2 lens is required") { return "Connect the left lens to use the glasses microphone." }
        return error
    }
}

public struct GlassesSpeechResult: Equatable {
    public let transcript: String
    public let summary: String?
    public let demo: Bool
    /// Says why a mock summary replaced the provider's summary.
    public let note: String?

    public init(transcript: String, summary: String?, demo: Bool, note: String?) {
        self.transcript = transcript
        self.summary = summary
        self.demo = demo
        self.note = note
    }
}

/// Speech input for Transcribe and Conversate. A provider failure is an error, and only `demo` uses sample text.
@MainActor
public struct GlassesSpeechWorkflow {
    public enum Input: Equatable {
        case microphone, demo
        case typed(String, summary: String?)
        case summarize(String)
    }

    private let recognize: () async throws -> String
    private let summarize: (InferenceRequest) async throws -> InferenceResult
    private let demoText: () -> String

    public init(recognize: @escaping () async throws -> String,
                summarize: @escaping (InferenceRequest) async throws -> InferenceResult, demoText: @escaping () -> String) {
        self.recognize = recognize
        self.summarize = summarize
        self.demoText = demoText
    }

    public func run(_ input: Input, conversation: Bool) async throws -> GlassesSpeechResult {
        try Task.checkCancellation()
        let transcript: String
        switch input {
        case .demo: return GlassesSpeechResult(transcript: demoText(), summary: nil, demo: true, note: nil)
        case .typed(let text, let summary):
            return GlassesSpeechResult(transcript: text, summary: conversation ? summary : nil, demo: false, note: nil)
        case .microphone: transcript = try await recognize()
        case .summarize(let text): transcript = text
        }
        try Task.checkCancellation()
        guard conversation else { return GlassesSpeechResult(transcript: transcript, summary: nil, demo: false, note: nil) }
        let summary: (String, String?)
        switch try await summarize(.summarize([transcript])) {
        case .answer(let text), .demo(let text): summary = (text, nil)
        case .fallback(let sample, let reason): summary = (sample, "\(reason) A mock summary was sent with your transcript.")
        }
        try Task.checkCancellation()
        return GlassesSpeechResult(transcript: transcript, summary: summary.0, demo: false, note: summary.1)
    }
}
