import AVFoundation
import Speech
import SwiftUI
import UserNotifications
import EvenRealities
import EvenExampleData

@MainActor
final class AudioFeatures: ObservableObject {
    /// The phone recording has its own audio and is never mixed with glasses audio.
    let phone = PhoneMicrophone(recorder: PhoneAudioRecorder())
    @Published private(set) var transcription = ""
    @Published private(set) var error: String?
    @Published private(set) var glassesSamples = 0
    @Published private(set) var droppedFrames = 0
    @Published private(set) var transcribing = false
    private var player: AVAudioPlayer?
    private var recognition: Task<Void, Never>?
    private var glassesPCM = Data()
    private var glassesDecoder: Lc3Decoder?
    private let host: HostInference

    init(host: HostInference = .local) { self.host = host }

    func accept(_ event: ProtocolEvent) {
        guard event.role == .g2Left,
              event.characteristic.lowercased() == "00002760-08c2-11e1-9073-0e8ac72e6402" else { return }
        do {
            if glassesDecoder == nil { glassesDecoder = try Lc3Decoder() }
            guard let decoder = glassesDecoder else { return }
            let result = try decoder.decodePacket(frame: event.payload)
            glassesPCM.append(result.pcm)
            let limit = 16_000 * 2 * 30
            if glassesPCM.count > limit { glassesPCM.removeFirst(glassesPCM.count - limit) }
            glassesSamples = glassesPCM.count / 2
            droppedFrames += Int(result.dropped)
        } catch { self.error = "Could not decode glasses audio: \(error.localizedDescription)" }
    }

    func clearGlassesAudio() {
        glassesPCM.removeAll()
        glassesSamples = 0
        droppedFrames = 0
        try? glassesDecoder?.reset()
    }

    func transcribe(_ pcm: Data, source: SpeechSource, language: String, silenceMessage: String) async throws -> String {
        try await speechProviders.transcribe(pcm, language: language, source: source, silenceMessage: silenceMessage)
    }

    func transcribeGlassesSpeech(
        client: EvenRealitiesClient, source: String, language: String,
        onListening: () -> Void, onRecognizing: () -> Void
    ) async throws -> String {
        let source = SpeechSource(selection: source)
        try Task.checkCancellation()
        try source.requireEnabled()
        let pcm = try await captureGlassesSpeech(client: client, onListening: onListening)
        try Task.checkCancellation()
        onRecognizing()
        return try await speechProviders.transcribe(pcm, language: language, source: source,
                                                    silenceMessage: "The glasses did not capture audible speech. Try speaking closer to the microphone.")
    }

    private func captureGlassesSpeech(client: EvenRealitiesClient, onListening: () -> Void) async throws -> Data {
        let lenses = client.snapshot.links.filter { $0.role == .g2Right || $0.role == .g2Left }
        guard lenses.count == 2, lenses.allSatisfy({ $0.phase == .ready }) else {
            throw SpeechFailure.message("Connect both lenses to use the glasses microphone.")
        }
        try Task.checkCancellation()
        client.performAction("action.ai.g2-even-ai-start-capture", payload: #"{"durationMs":4000}"#)
        if let error = client.error { throw SpeechFailure.message(error) }
        defer {
            if let state = try? microphoneState(client) {
                if state.mic.capturing { client.performAction("action.ai.g2-even-ai-cancel-capture") }
                if state.mic.captureReady { _ = client.takeEvenAiCapture() }
            }
        }

        let clock = ContinuousClock()
        // The SDK ends the capture on the glasses' clock, which runs slower than real time on emulated firmware.
        // This limit only catches a capture that never ends.
        let deadline = clock.now + .seconds(60)
        var listening = false
        while clock.now < deadline {
            try Task.checkCancellation()
            guard lenses.allSatisfy({ lens in
                client.snapshot.links.contains { $0.role == lens.role && $0.generation == lens.generation && $0.phase == .ready }
            }) else {
                throw SpeechFailure.message("The glasses disconnected during capture. Reconnect and try again.")
            }
            let state = try microphoneState(client)
            if state.mic.captureReady, let pcm = client.takeEvenAiCapture() { return pcm }
            guard state.mic.capturing else {
                let message: String
                switch state.error {
                case "no_fresh_audio": message = "The glasses sent no audio. Try speaking when listening starts."
                case "evenhub_audio_timeout": message = "The glasses microphone did not respond. Try again."
                default: message = client.error ?? "The glasses microphone stopped before returning audio. Try again."
                }
                throw SpeechFailure.message(message)
            }
            if !listening && (!state.mic.pending || state.mic.armed) {
                listening = true
                onListening()
            }
            try await Task.sleep(for: .milliseconds(100))
        }
        throw SpeechFailure.message("The glasses microphone timed out. Try again.")
    }

    private struct MicrophoneState: Decodable {
        struct Microphone: Decodable {
            let pending: Bool
            let armed: Bool
            let capturing: Bool
            let captureReady: Bool
        }

        let mic: Microphone
        let error: String?
    }

    private func microphoneState(_ client: EvenRealitiesClient) throws -> MicrophoneState {
        try JSONDecoder().decode(MicrophoneState.self, from: Data(client.evenAiSnapshot().utf8))
    }

    private var speechProviders: SpeechProviders {
        SpeechProviders(
            apple: { pcm, language in
                var reason: String?
                if #available(iOS 26.0, *) {
                    switch try await Dictation.transcribe(pcm, language: language) {
                    case .text(let text): return text
                    case .unavailable(let message): reason = message
                    }
                }
                let temporary = FileManager.default.temporaryDirectory.appendingPathComponent("even-speech-\(UUID().uuidString).wav")
                try self.waveFile(pcm).write(to: temporary, options: [.atomic, .completeFileProtection])
                defer { try? FileManager.default.removeItem(at: temporary) }
                let recognition = ApplePCMRecognition(url: temporary, language: language)
                do { return try await SpeechRecognition.run(start: recognition.start) }
                catch let error as SpeechFailure {
                    // Both ways failed, so the message names both reasons.
                    throw reason.map { SpeechFailure.message("\($0) \(error.localizedDescription)") } ?? error
                }
            },
            host: { [host] in try await host.transcribe($0, language: $1) }
        )
    }

    func playGlassesAudio() {
        guard !glassesPCM.isEmpty else { return }
        play(glassesPCM, name: "glasses audio")
    }

    private func play(_ pcm: Data, name: String) {
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback)
            let player = try AVAudioPlayer(data: waveFile(pcm))
            guard player.play() else { throw CocoaError(.fileReadUnknown) }
            self.player = player
            error = nil
        } catch { self.error = "Could not play \(name): \(error.localizedDescription)" }
    }

    private func waveFile(_ pcm: Data) -> Data {
        var data = Data("RIFF".utf8)
        func append<T: FixedWidthInteger>(_ value: T) {
            var little = value.littleEndian
            withUnsafeBytes(of: &little) { data.append(contentsOf: $0) }
        }
        append(UInt32(36 + pcm.count))
        data.append(Data("WAVEfmt ".utf8))
        append(UInt32(16)); append(UInt16(1)); append(UInt16(1))
        append(UInt32(16_000)); append(UInt32(32_000)); append(UInt16(2)); append(UInt16(16))
        data.append(Data("data".utf8)); append(UInt32(pcm.count)); data.append(pcm)
        return data
    }

    func clearPhoneAudio() {
        phone.stop()
        cancelTranscription()
        player?.stop()
        player = nil
        phone.clear()
        transcription = ""
        error = nil
    }

    func playPhoneAudio() {
        if let pcm = phone.stoppedPCM { play(pcm, name: "the recording") }
    }

    func cancelTranscription() {
        recognition?.cancel()
        recognition = nil
        transcribing = false
    }

    func transcribePhoneAudio(source: SpeechSource, language: String) {
        guard let pcm = phone.stoppedPCM else { return }
        cancelTranscription()
        transcribing = true
        error = nil
        recognition = Task { [weak self] in
            guard let self else { return }
            do {
                let text = try await self.transcribe(pcm, source: source, language: language, silenceMessage: Self.silentPhone)
                guard !Task.isCancelled else { return }
                self.transcription = text
            } catch {
                guard !Task.isCancelled else { return }
                self.error = "Could not transcribe the recording: \(error.localizedDescription)"
            }
            self.recognition = nil
            self.transcribing = false
        }
    }

    static let silentPhone = "The recording has no audible speech. Record again closer to the phone."
}

enum SpeechFailure: LocalizedError {
    case message(String)
    var errorDescription: String? { if case .message(let text) = self { return text }; return nil }
}

@MainActor
private final class ApplePCMRecognition {
    private let url: URL
    private let language: String
    private var recognizer: SFSpeechRecognizer?
    private var recognition: SFSpeechRecognitionTask?
    private var stopped = false

    init(url: URL, language: String) { self.url = url; self.language = language }

    func start(completion: @escaping SpeechRecognition.Completion) -> () -> Void {
        SFSpeechRecognizer.requestAuthorization { [weak self] status in
            Task { @MainActor in self?.recognize(status, completion: completion) }
        }
        return {
            self.stopped = true
            self.recognition?.cancel()
            self.recognition = nil
            self.recognizer = nil
        }
    }

    private func recognize(_ status: SFSpeechRecognizerAuthorizationStatus, completion: @escaping SpeechRecognition.Completion) {
        guard !stopped else { return }
        guard status == .authorized else {
            completion(.failure(SpeechFailure.message("Speech recognition access is denied. Allow it in Settings.")))
            return
        }
        let code = language.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let recognizer = code.isEmpty ? SFSpeechRecognizer() : SFSpeechRecognizer(locale: Locale(identifier: code)), recognizer.isAvailable else {
            completion(.failure(SpeechFailure.message("Speech recognition is unavailable for this language.")))
            return
        }
        guard recognizer.supportsOnDeviceRecognition else {
            completion(.failure(SpeechFailure.message("On-device speech recognition is unavailable for this language.")))
            return
        }
        self.recognizer = recognizer
        let request = SFSpeechURLRecognitionRequest(url: url)
        request.requiresOnDeviceRecognition = true
        request.shouldReportPartialResults = false
        recognition = recognizer.recognitionTask(with: request) { result, error in
            Task { @MainActor in
                if let error { completion(.failure(error)) }
                else if let result, result.isFinal { completion(.success(result.bestTranscription.formattedString)) }
            }
        }
    }

}

@MainActor
final class NotificationFeatures: ObservableObject {
    @Published private(set) var status = "Not checked"

    func requestAccess() async {
        do {
            let granted = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
            status = granted ? "Allowed" : "Denied. Allow notifications in Settings."
        } catch { status = error.localizedDescription }
    }
}

struct PhoneAudioSection: View {
    @ObservedObject var audio: AudioFeatures
    @ObservedObject var phone: PhoneMicrophone
    @SwiftUI.AppStorage("aiSpeechSource") private var speechSource = "apple"
    @SwiftUI.AppStorage("speechLanguage") private var language = ""
    @Environment(\.scenePhase) private var scenePhase

    init(audio: AudioFeatures) {
        self.audio = audio
        phone = audio.phone
    }

    var body: some View {
        Section("Phone microphone") {
            if phone.status == .idle {
                Button("Start recording") { Task { await phone.start() } }
                    .disabled(phone.unavailableReason != nil).accessibilityIdentifier("phone-mic-record")
            } else {
                Button("Stop recording") { phone.stop() }.accessibilityIdentifier("phone-mic-stop")
            }
            if let reason = phone.unavailableReason { Text(reason).foregroundStyle(.secondary).accessibilityIdentifier("phone-mic-unavailable") }
            if phone.permission == .denied, let settings = URL(string: UIApplication.openSettingsURLString) {
                Link("Allow the microphone in Settings", destination: settings).accessibilityIdentifier("phone-mic-settings")
            }
            if let failure = phone.failure { Text(failure.message).foregroundStyle(.red).accessibilityIdentifier("phone-mic-error") }
            LabeledContent("Audio retained", value: "\(phone.retainedBytes / 2) samples")
            Button("Play recording") { audio.playPhoneAudio() }.disabled(phone.stoppedPCM == nil)
            Button("Delete recording", role: .destructive) { audio.clearPhoneAudio() }.disabled(phone.retainedBytes == 0 && phone.status == .idle)
            TextField("Speech language, e.g. en-US (optional)", text: $language).textInputAutocapitalization(.never)
            if audio.transcribing {
                Button("Cancel transcription") { audio.cancelTranscription() }
            } else {
                Button("Transcribe recording") { audio.transcribePhoneAudio(source: SpeechSource(selection: speechSource), language: language) }
                    .disabled(phone.stoppedPCM == nil)
            }
            if !audio.transcription.isEmpty { Text(audio.transcription).textSelection(.enabled) }
            if let error = audio.error { Text(error).foregroundStyle(.red) }
            Text(speechSource == "host" ? "Transcription sends the recording to the local host bridge on port 17865." : "Recording and transcription stay on this phone. The latest 30 seconds are kept until the app closes.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        .onChange(of: scenePhase) { if $0 == .active { phone.refreshPermission() } }
    }
}

/// Why the glasses microphone cannot be used now.
@MainActor
func glassesAudioUnavailable(_ client: EvenRealitiesClient) -> String? {
    let ready = client.snapshot.links.filter { $0.phase == .ready }
    return GlassesMicrophone.unavailableReason(rightReady: ready.contains { $0.role == .g2Right }, leftReady: ready.contains { $0.role == .g2Left },
                                               transportSupported: client.glassesMicrophoneSupported, decoderSupported: lc3DecoderSupported)
}

private let lc3DecoderSupported = (try? Lc3Decoder()) != nil

struct GlassesAudioSection: View {
    @ObservedObject var audio: AudioFeatures
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        let unavailable = glassesAudioUnavailable(client)
        Section("Glasses microphone") {
            Button("Start glasses audio") { client.performAction("action.ai.g2-audio-start") }
                .disabled(unavailable != nil).accessibilityIdentifier("action-ai-g2-audio-start")
            if let unavailable { Text(unavailable).foregroundStyle(.secondary).accessibilityIdentifier("glasses-audio-unavailable") }
            Button("Stop glasses audio") { client.performAction("action.ai.g2-audio-stop") }
                .accessibilityIdentifier("action-ai-g2-audio-stop")
            LabeledContent("Audio retained", value: "\(audio.glassesSamples) samples").accessibilityIdentifier("glasses-audio-retained")
            LabeledContent("Dropped frames", value: "\(audio.droppedFrames)")
            Button("Play glasses recording") { audio.playGlassesAudio() }.disabled(audio.glassesSamples == 0)
            Button("Clear glasses recording") { audio.clearGlassesAudio(); client.performAction("action.ai.g2-reset-mic-pcm") }
                .accessibilityIdentifier("action-ai-g2-reset-mic-pcm")
            if let error = audio.error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("Up to 30 seconds of decoded audio stays in memory while the app runs.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct NotificationPermissionSection: View {
    @ObservedObject var notifications: NotificationFeatures
    var body: some View {
        Section("Phone notifications") {
            LabeledContent("Permission", value: notifications.status)
            Button("Request notification permission") { Task { await notifications.requestAccess() } }
            Text("iOS does not expose other apps’ notifications to this app.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}
