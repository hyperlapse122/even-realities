import Foundation
import SwiftUI
import EvenRealities
import EvenExampleData
#if canImport(FoundationModels)
import FoundationModels
#endif

final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

extension HostInference {
    /// The bridge on this Mac or simulator host. Redirects are refused, so audio goes nowhere else.
    static let local = HostInference { request in
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        return (data, response)
    }
}

@MainActor
final class OnDeviceAssistant: ObservableObject {
    @Published private(set) var result = ""
    @Published private(set) var error: String?
    @Published private(set) var running = false
    private var work: Task<Void, Never>?

    func cancel() {
        work?.cancel()
        work = nil
        running = false
    }

    private let providers: InferenceProviders

    init(host: HostInference = .local) {
        providers = InferenceProviders(
            appleAvailability: { OnDeviceAssistant.appleUnavailability() },
            apple: { try await OnDeviceAssistant.generateWithApple($0) },
            host: { try await host.generate($0) }
        )
    }

    func generate(_ request: InferenceRequest, provider selection: String, mockTranslation: (String, String)? = nil, onAnswer: ((String) -> Void)? = nil) {
        cancel()
        result = ""
        error = nil
        guard !request.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { error = "Enter text first."; return }
        let provider: InferenceProvider
        do { provider = try InferenceProvider(selection: selection) }
        catch { self.error = error.localizedDescription; return }

        let demo = {
            if let (input, language) = mockTranslation {
                return mockTranslate(text: input, targetLang: language.lowercased())
            }
            return mockAiAnswer(question: request.text, context: "", nowMs: Int64(Date().timeIntervalSince1970 * 1000), offsetMinutes: Int32(TimeZone.current.secondsFromGMT() / 60))
        }

        running = true
        work = Task { [weak self, providers] in
            do {
                let outcome = try await providers.generate(request, provider: provider, demo: demo)
                guard !Task.isCancelled, let self else { return }
                self.work = nil
                self.running = false
                switch outcome {
                case .answer(let answer), .demo(let answer):
                    self.result = answer
                    onAnswer?(answer)
                case .fallback(let sample, let reason):
                    self.result = sample
                    self.error = "\(reason) This is a sample answer."
                    onAnswer?(sample)
                }
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.work = nil
                self.running = false
                self.error = error.localizedDescription
            }
        }
    }

    func infer(_ request: InferenceRequest, provider: String, demo: () -> String) async throws -> InferenceResult {
        try await providers.generate(request, provider: InferenceProvider(selection: provider), demo: demo)
    }

    /// Translates for the glasses. The note says when a sample replaced an unavailable model.
    func translate(_ text: String, to language: String, provider: String) async throws -> (text: String, note: String?) {
        switch try await infer(.translate(text, to: language), provider: provider, demo: { localHubTranslate(text: text, targetLang: language).dst }) {
        case .answer(let answer), .demo(let answer): return (answer, nil)
        case .fallback(let sample, let reason): return (sample, reason)
        }
    }

    private static func appleUnavailability() -> ModelUnavailable? {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            switch SystemLanguageModel.default.availability {
            case .available: return nil
            case .unavailable(.deviceNotEligible): return ModelUnavailable("This device does not support Apple Intelligence.")
            case .unavailable(.appleIntelligenceNotEnabled): return ModelUnavailable("Enable Apple Intelligence in Settings.")
            case .unavailable(.modelNotReady): return ModelUnavailable("The on-device model is preparing. Try again shortly.")
            default: return ModelUnavailable("The on-device model is unavailable.")
            }
        }
        #endif
        return ModelUnavailable("Apple Foundation Models requires iOS 26 or later and a compatible native build.")
    }

    private static func generateWithApple(_ input: InferenceRequest) async throws -> String {
        if let unavailable = appleUnavailability() { throw unavailable }
        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            do {
                let session = LanguageModelSession(instructions: Instructions { input.instruction })
                return try await session.respond(to: input.text).content
            } catch {
                try Task.checkCancellation()
                #if compiler(>=6.4)
                if #available(iOS 27.0, *) {
                    if case SystemLanguageModel.Error.assetsUnavailable = error {
                        throw ModelUnavailable("The on-device model is preparing. Try again shortly.")
                    }
                } else if case LanguageModelSession.GenerationError.assetsUnavailable = error {
                    throw ModelUnavailable("The on-device model is preparing. Try again shortly.")
                }
                #else
                if case LanguageModelSession.GenerationError.assetsUnavailable = error {
                    throw ModelUnavailable("The on-device model is preparing. Try again shortly.")
                }
                #endif
                if let unavailable = appleUnavailability() { throw unavailable }
                throw error
            }
        }
        #endif
        throw ModelUnavailable("Apple Foundation Models requires iOS 26 or later and a compatible native build.")
    }

}

struct AssistantSection: View {
    @ObservedObject var assistant: OnDeviceAssistant
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var history: AssistantHistory
    @ObservedObject var audio: AudioFeatures
    @ObservedObject var evenAI: EvenAiController
    @ObservedObject var aiObservation: EvenAiObservation
    @ObservedObject var phone: PhoneMicrophone
    let translating: Bool
    @SwiftUI.AppStorage("aiSpeechSource") private var speechSource = "apple"
    @State private var text = "How is the weather today?"
    @State private var language = "Korean"
    @SwiftUI.AppStorage("inferenceProvider") private var provider = "apple"

    var body: some View {
        Section(translating ? "Translate on this phone" : "Ask on this phone") {
            Picker("Inference provider", selection: $provider) {
                Text("Apple Intelligence").tag("apple")
                Text("Local host bridge").tag("host")
                Text("Mock sample").tag("mock")
            }
            TextField(translating ? "Text to translate" : "Your question", text: $text, axis: .vertical)
                .accessibilityIdentifier(translating ? "translate-phone-text" : "ai-question")
                .lineLimit(2...6)
            if !audio.transcription.isEmpty {
                Button("Use phone transcription") { text = audio.transcription }
            }
            if translating { TextField("Target language", text: $language) }
            if assistant.running {
                ProgressView("Generating…")
                Button("Cancel") { evenAI.cancelWork() }
            } else {
                Button(translating ? "Translate" : "Ask") {
                    let question = text
                    assistant.generate(translating ? .translate(text, to: language) : .answer(text), provider: provider, mockTranslation: translating ? (text, language) : nil) { answer in
                        if !translating { _ = history.append(question: question, answer: answer) }
                    }
                }
                if !translating {
                    Button("Ask from phone recording") { evenAI.askPhoneRecording() }
                        .disabled(phone.stoppedPCM == nil || speechSource == "off" || evenAI.transcribing).accessibilityIdentifier("ai-ask-phone")
                    let unavailable = glassesAudioUnavailable(client) ?? (speechSource == "off" ? "Select a speech source to use recordings." : nil)
                        ?? (aiObservation.active ? nil : "Wake Even AI on the glasses, then speak.")
                    Button("Ask from glasses recording") { evenAI.askGlassesRecording() }
                        .disabled(unavailable != nil || evenAI.transcribing).accessibilityIdentifier("ai-ask-glasses")
                    if let unavailable { Text(unavailable).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("ai-ask-glasses-reason") }
                    Button("Ask on glasses") { evenAI.askOnGlasses(question: text, provider: provider) }
                        .accessibilityIdentifier("action-ai-g2-even-ai-ask-mock")
                        .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || (evenAI.renode && !aiObservation.active))
                }
            }
            if !assistant.result.isEmpty { Text(assistant.result).textSelection(.enabled).accessibilityIdentifier(translating ? "translate-phone-result" : "ai-last-answer") }
            if let error = assistant.error { Text(error).foregroundStyle(.red) }
            if let error = history.error, !translating { Text(error).foregroundStyle(.red) }
            if let error = evenAI.error, !translating { Text(error).foregroundStyle(.red) }
            Text(provider == "host" ? "Sends the text to the local inference bridge on port 17865." : provider == "mock" ? "Returns deterministic sample data; this is not an AI model." : "Uses Apple Foundation Models on supported devices. The result stays on this phone.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        if !translating {
            Section("Conversation history on this phone") {
                if history.turns.isEmpty { Text("No saved conversations.").foregroundStyle(.secondary) }
                ForEach(history.turns.reversed()) { turn in
                    DisclosureGroup(turn.question) {
                        Text(turn.answer).textSelection(.enabled)
                        Text(Date(timeIntervalSince1970: TimeInterval(turn.createdAt)), style: .date).font(.caption)
                        Button("Delete conversation", role: .destructive) { history.remove(id: turn.id) }
                    }
                }
                if !history.turns.isEmpty || history.error != nil {
                    Button("Clear conversation history", role: .destructive) { history.clear() }
                }
                Text("History is stored on this phone. It is not confirmation that the glasses received the conversation.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}
