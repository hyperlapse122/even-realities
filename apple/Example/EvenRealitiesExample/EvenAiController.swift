import Foundation
import Combine
import EvenRealities
import EvenExampleData

/// Coordinates native inference with the shared Rust session. Device state is
/// changed only by observed packets, never by a successfully queued write.
@MainActor
final class EvenAiController: ObservableObject, VoiceQuestionSession {
    @Published private(set) var status = "Idle"
    @Published private(set) var error: String?
    @Published private(set) var transcribing = false
    /// Accepted history packets for the detail view.
    @Published private(set) var historyPackets: [String] = []
    let observation = EvenAiObservation()
    private let audio: AudioFeatures
    private let assistant: OnDeviceAssistant
    private let history: AssistantHistory
    private weak var client: EvenRealitiesClient?
    @Published private(set) var renode = false
    private let questions = VoiceQuestions()
    private var speechTask: Task<Void, Never>?
    private var speechRun: UInt64 = 0
    private var agentTimeout: Task<Void, Never>?
    private var agentRequest: UInt32 = 0
    private var historyTimeout: Task<Void, Never>?

    init(audio: AudioFeatures, assistant: OnDeviceAssistant, history: AssistantHistory) {
        self.audio = audio; self.assistant = assistant; self.history = history
    }

    func bind(client: EvenRealitiesClient, renode: Bool) {
        cancelWork()
        agentTimeout?.cancel(); agentTimeout = nil
        historyTimeout?.cancel(); historyTimeout = nil
        observation.reset(); historyPackets = []
        questions.connectionChanged(generation: nil, source: .off, emulator: renode, session: self)
        self.client = client; self.renode = renode
        status = "Idle"; error = nil
    }

    func connectionChanged(_ snapshot: SessionSnapshot) {
        guard let link = snapshot.links.first(where: { $0.role == .g2Right }), link.phase == .ready else {
            if observation.active || observation.agentSwitchPending { cancelWork(); agentTimeout?.cancel(); agentTimeout = nil; observation.reset(); status = "G2 disconnected" }
            questions.connectionChanged(generation: nil, source: .off, emulator: renode, session: self)
                return
        }
        // The snapshot is still being published here, so the request must wait.
        Task { [weak self] in self?.listenForQuestions(generation: link.generation) }
    }

    /// Call this after the speech source changes.
    func speechSourceChanged() {
        if let link = readyRight { listenForQuestions(generation: link.generation) }
    }

    private var readyRight: LinkSnapshot? { client?.snapshot.links.first { $0.role == .g2Right && $0.phase == .ready } }
    private var speechSource: SpeechSource { SpeechSource(selection: UserDefaults.standard.string(forKey: "aiSpeechSource") ?? "apple") }
    private func listenForQuestions(generation: UInt64) {
        guard readyRight?.generation == generation else { return }
        if let error = questions.connectionChanged(generation: generation, source: speechSource, emulator: renode, session: self) { self.error = error }
    }

    func submitVoiceAction(_ action: String, payload: String) -> String? {
        guard let client else { return "Connect the glasses first." }
        client.performAction(action, payload: payload)
        return client.error
    }
    func microphone() throws -> GlassesMicrophone { try GlassesMicrophone.decode(snapshot: client?.evenAiSnapshot() ?? "") }
    func takeCapture() -> Data? { client?.takeEvenAiCapture() }

    func accept(_ event: ProtocolEvent, client: EvenRealitiesClient) {
        guard self.client === client else { return }
        defer { answerSpokenQuestion() }
        guard event.role == .g2Right, event.service == 7,
              client.snapshot.links.contains(where: { $0.role == .g2Right && $0.generation == event.generation }) else { return }
        do {
            let json = try decodeEvenAiPacket(payload: event.payload)
            let known = observation.deviceHistory.count
            let signal = try observation.observe(json: json, generation: event.generation)
            if observation.deviceHistory.count > known { historyPackets = (historyPackets + [json]).suffix(100) }
            if !observation.agentSwitchPending { agentTimeout?.cancel(); agentTimeout = nil }
            if let error = observation.error { self.error = error }
            switch signal {
            case .wake:
                status = "Wake observed"
            case .exit:
                cancelWork(); status = "Session ended"
            case .speechStart: status = "Speech started"
            case .speechEnd: status = speechSource == .off ? "Speech transcription is off" : "Speech ended"
            case .speechTimeout: status = "Speech timed out"; cancelWork()
            case .historyRequested(let requestID, let direction, let anchorID, let maxRecords):
                serveHistory(requestID: requestID, direction: direction, anchorID: anchorID, maxRecords: maxRecords)
            case nil: break
            }
        } catch { self.error = "Could not decode Even AI event: \(error.localizedDescription)" }
    }

    @discardableResult
    func send(_ action: String, fields: [String: Any] = [:]) -> Bool {
        guard let client else { error = "Connect the glasses first."; return false }
        var payload = fields
        payload["sessionId"] = observation.sessionID
        payload["renode"] = renode
        payload["active"] = observation.active
        guard JSONSerialization.isValidJSONObject(payload), let data = try? JSONSerialization.data(withJSONObject: payload), let json = String(data: data, encoding: .utf8) else { error = "Could not encode the request."; return false }
        observation.clearError()
        client.performAction(action, payload: json)
        if let failure = client.error { error = failure; status = "Request failed"; return false }
        error = nil; status = "Request queued; waiting for device events."; return true
    }

    func selectAgent(id: UInt32, name: String) {
        guard !observation.agentSwitchPending, let client,
              let right = client.snapshot.links.first(where: { $0.role == .g2Right && $0.phase == .ready }) else { return }
        agentRequest = agentRequest == UInt32.max ? 1 : agentRequest + 1
        let request = agentRequest
        guard send("action.ai.g2-even-ai-select-agent", fields: ["agentId": id, "agentName": name, "requestId": request]) else { return }
        observation.expectAgentSwitch(requestID: request, generation: right.generation)
        agentTimeout?.cancel()
        agentTimeout = Task { [weak self] in
            do { try await Task.sleep(nanoseconds: 10_000_000_000) } catch { return }
            guard let self else { return }
            self.observation.expireAgentSwitch(requestID: request)
        }
    }

    func requestHistory(requestID: UInt32, direction: UInt32, anchorID: UInt64) {
        guard let client, let link = client.snapshot.links.first(where: { $0.role == .g2Right && $0.phase == .ready }) else { error = "Connect the right lens first."; return }
        if send("action.ai.g2-even-ai-request-history", fields: ["direction": direction, "anchorId": anchorID, "maxRecords": 20, "requestId": requestID]) {
            historyPackets = []
            observation.expectHistory(requestID: requestID, direction: direction, generation: link.generation)
            historyTimeout?.cancel()
            historyTimeout = Task { [weak self] in
                do { try await Task.sleep(nanoseconds: 15_000_000_000) } catch { return }
                self?.observation.expireHistory(requestID: requestID)
            }
        }
    }

    func serveHistory(requestID: UInt32, direction: UInt32, anchorID: UInt64, maxRecords: UInt32) {
        let records = history.turns.map { ["id": $0.id, "createdAt": $0.createdAt, "turnId": $0.turnId, "question": $0.question, "answer": $0.answer] as [String: Any] }
        send("action.ai.g2-even-ai-serve-local-history", fields: ["direction": direction, "anchorId": anchorID, "maxRecords": maxRecords, "requestId": requestID, "records": records])
    }

    func ask(question: String, answer: String) {
        guard let turn = history.append(question: question, answer: answer) else { error = history.error; return }
        send("action.ai.g2-even-ai-ask-mock", fields: ["question": turn.question, "answer": turn.answer, "turnId": turn.turnId])
    }

    func askOnGlasses(question: String, provider: String) {
        guard let client,
              let right = client.snapshot.links.first(where: { $0.role == .g2Right && $0.phase == .ready }) else {
            error = "Connect the right lens first."; return
        }
        guard !renode || observation.active else { error = "Trigger a firmware wake before asking."; return }
        cancelWork()
        let run = speechRun
        let generation = right.generation
        let session = observation.sessionID
        status = "Generating reply"
        assistant.generate(.answer(question), provider: provider) { [weak self, weak client] answer in
            guard let self, let client, self.client === client, self.speechRun == run,
                  self.observation.sessionID == session,
                  (!self.renode || self.observation.active),
                  client.snapshot.links.contains(where: { $0.role == .g2Right && $0.generation == generation && $0.phase == .ready }) else { return }
            self.ask(question: question, answer: answer)
        }
    }

    func cancelWork() {
        speechRun &+= 1
        speechTask?.cancel(); speechTask = nil
        transcribing = false
        assistant.cancel()
    }

    /// The SDK decides when a spoken question has ended, from voice activity or silence.
    private func answerSpokenQuestion() {
        do {
            guard let pcm = try questions.spokenQuestion(active: observation.active, busy: speechTask != nil || assistant.running, session: self) else { return }
            transcribe(pcm, needsWake: true, silenceMessage: "No audible glasses audio since this wake. Speak and try again.")
        } catch { self.error = "Could not read the glasses microphone: \(error.localizedDescription)" }
    }

    func askGlassesRecording() {
        guard speechTask == nil else { return }
        do {
            let pcm = try questions.recentQuestion(source: speechSource, session: self)
            transcribe(pcm, needsWake: true, silenceMessage: "Recent glasses audio is too quiet. Speak closer to the glasses and try again.")
        } catch { self.error = error.localizedDescription }
    }

    func askPhoneRecording() {
        guard speechTask == nil else { return }
        guard let pcm = audio.phone.stoppedPCM else { error = "Stop phone recording before asking."; return }
        transcribe(pcm, needsWake: false, silenceMessage: AudioFeatures.silentPhone)
    }

    private func transcribe(_ pcm: Data, needsWake: Bool, silenceMessage: String) {
        assistant.cancel()
        let sessionID = observation.sessionID
        let generation = readyRight?.generation
        let source = speechSource
        let language = UserDefaults.standard.string(forKey: "speechLanguage") ?? ""
        speechRun &+= 1
        let run = speechRun
        func current() -> Bool {
            speechRun == run && readyRight?.generation == generation && (!needsWake || (observation.active && observation.sessionID == sessionID))
        }
        transcribing = true; error = nil
        speechTask = Task { [weak self] in
            guard let self else { return }
            do {
                let question = try await self.audio.transcribe(pcm, source: source, language: language, silenceMessage: silenceMessage)
                guard !Task.isCancelled, current() else { return }
                self.transcribing = false; self.speechTask = nil
                self.status = "Transcribed; generating reply"
                let provider = UserDefaults.standard.string(forKey: "inferenceProvider") ?? "apple"
                self.assistant.generate(.answer(question), provider: provider) { [weak self] answer in
                    guard let self, current() else { return }
                    if generation != nil, !self.renode || self.observation.active { self.ask(question: question, answer: answer) }
                    else if self.history.append(question: question, answer: answer) == nil { self.error = self.history.error }
                }
            } catch {
                guard !Task.isCancelled, self.speechRun == run else { return }
                self.transcribing = false; self.speechTask = nil
                self.error = error.localizedDescription; self.status = "Transcription failed"
            }
        }
    }
}
