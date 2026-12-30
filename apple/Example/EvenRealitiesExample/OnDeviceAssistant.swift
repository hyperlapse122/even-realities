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

    private let providers = InferenceProviders(
        appleAvailability: { OnDeviceAssistant.appleUnavailability() },
        apple: { try await OnDeviceAssistant.generateWithApple($0) },
        host: { try await OnDeviceAssistant.generateWithHost($0) }
    )

    func generate(text: String, instruction: String, provider: String, mockTranslation: (String, String)? = nil, onAnswer: ((String) -> Void)? = nil) {
        cancel()
        result = ""
        error = nil
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { error = "Enter text first."; return }
        guard let provider = InferenceProvider(rawValue: provider) else {
            error = "Select an inference provider in settings."
            return
        }

        let demo = {
            if let (input, language) = mockTranslation {
                return mockTranslate(text: input, targetLang: language.lowercased())
            }
            return mockAiAnswer(question: text, context: "", nowMs: Int64(Date().timeIntervalSince1970 * 1000), offsetMinutes: Int32(TimeZone.current.secondsFromGMT() / 60))
        }

        running = true
        work = Task { [weak self, providers] in
            do {
                let outcome = try await providers.generate(
                    InferenceRequest(text: text, instruction: instruction), provider: provider, demo: demo
                )
                guard !Task.isCancelled, let self else { return }
                self.work = nil
                self.running = false
                switch outcome {
                case .answer(let answer), .demo(let answer):
                    self.result = answer
                    onAnswer?(answer)
                case .fallback(let sample, let reason):
                    self.result = "Mock sample: \(sample)"
                    self.error = reason
                }
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.work = nil
                self.running = false
                self.error = error.localizedDescription
            }
        }
    }

    private static func generateWithHost(_ input: InferenceRequest) async throws -> String {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:17865/generate")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["instruction": input.instruction, "text": input.text])
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode) else {
            throw NSError(domain: "LocalInference", code: 1, userInfo: [NSLocalizedDescriptionKey: "Local inference failed or the model is unavailable."])
        }
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let answer = json["text"] as? String else {
            throw NSError(domain: "LocalInference", code: 2, userInfo: [NSLocalizedDescriptionKey: "Local inference returned no text."])
        }
        return answer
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
    let translating: Bool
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
                    assistant.generate(text: translating ? "Target language: \(language)\nText: \(text)" : text,
                                       instruction: translating ? "Translate the supplied text into the requested language. Return only the translation." : "Answer the user's question concisely.", provider: provider, mockTranslation: translating ? (text, language) : nil) { answer in
                        if !translating { _ = history.append(question: question, answer: answer) }
                    }
                }
                if !translating {
                    Button("Ask on glasses") { evenAI.askOnGlasses(question: text, provider: provider) }
                        .accessibilityIdentifier("action-ai-g2-even-ai-ask-mock")
                        .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || (evenAI.renode && !aiObservation.active))
                }
            }
            if !assistant.result.isEmpty { Text(assistant.result).textSelection(.enabled) }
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
