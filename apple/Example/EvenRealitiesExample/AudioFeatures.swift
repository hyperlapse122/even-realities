import AVFoundation
import Speech
import SwiftUI
import UserNotifications
import EvenRealities
import EvenExampleData

@MainActor
final class AudioFeatures: ObservableObject {
    @Published private(set) var recording = false
    @Published private(set) var transcription = ""
    @Published private(set) var error: String?
    @Published private(set) var recorded = false
    @Published private(set) var glassesSamples = 0
    @Published private(set) var droppedFrames = 0
    @Published private(set) var transcribing = false
    private var recorder: AVAudioRecorder?
    private var player: AVAudioPlayer?
    private var recognition: SFSpeechRecognitionTask?
    private var recognitionGeneration = 0
    private let recordingURL = FileManager.default.temporaryDirectory.appendingPathComponent("even-phone-recording.m4a")
    private var glassesPCM = Data()
    private var wakePCM = Data()
    private var glassesDecoder: Lc3Decoder?

    func accept(_ event: ProtocolEvent) {
        guard event.role == .g2Left,
              event.characteristic.lowercased() == "00002760-08c2-11e1-9073-0e8ac72e6402" else { return }
        do {
            if glassesDecoder == nil { glassesDecoder = try Lc3Decoder() }
            guard let decoder = glassesDecoder else { return }
            let result = try decoder.decodePacket(frame: event.payload)
            glassesPCM.append(result.pcm)
            wakePCM.append(result.pcm)
            let limit = 16_000 * 2 * 30
            if glassesPCM.count > limit { glassesPCM.removeFirst(glassesPCM.count - limit) }
            if wakePCM.count > limit { wakePCM.removeFirst(wakePCM.count - limit) }
            glassesSamples = glassesPCM.count / 2
            droppedFrames += Int(result.dropped)
        } catch { self.error = "Could not decode glasses audio: \(error.localizedDescription)" }
    }

    func clearGlassesAudio() {
        glassesPCM.removeAll()
        wakePCM.removeAll()
        glassesSamples = 0
        droppedFrames = 0
        try? glassesDecoder?.reset()
    }

    func beginWakeCapture() { wakePCM.removeAll() }

    func transcribeWakeAudio(source: String, language: String) async throws -> String {
        try await speechProviders.transcribe(wakePCM, language: language, source: SpeechSource(selection: source),
                                             silenceMessage: "No audible glasses audio since this wake. Speak and try again.")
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
        let deadline = clock.now + .seconds(15)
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
                let temporary = FileManager.default.temporaryDirectory.appendingPathComponent("even-speech-\(UUID().uuidString).wav")
                try self.waveFile(pcm).write(to: temporary, options: [.atomic, .completeFileProtection])
                defer { try? FileManager.default.removeItem(at: temporary) }
                let recognition = ApplePCMRecognition(url: temporary, language: language)
                return try await SpeechRecognition.run(start: recognition.start)
            },
            host: Self.recognizeWithHost
        )
    }

    private static func recognizeWithHost(_ pcm: Data, language: String) async throws -> String {
        var request = URLRequest(url: URL(string: "http://127.0.0.1:17865/transcribe")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: ["pcm": pcm.base64EncodedString(), "language": language])
        let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode),
              let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let text = json["text"] as? String, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw SpeechFailure.message("The local speech bridge returned no transcription.")
        }
        return text
    }

    func playGlassesAudio() {
        guard !glassesPCM.isEmpty else { return }
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback)
            let player = try AVAudioPlayer(data: waveFile(glassesPCM))
            guard player.play() else { throw CocoaError(.fileReadUnknown) }
            self.player = player
            error = nil
        } catch { self.error = "Could not play glasses audio: \(error.localizedDescription)" }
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

    func start() async {
        let audioSession = AVAudioSession.sharedInstance()
        let allowed = await withCheckedContinuation { continuation in
            audioSession.requestRecordPermission { continuation.resume(returning: $0) }
        }
        guard allowed else { error = "Microphone access is denied. Allow it in Settings."; return }
        do {
            try audioSession.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothHFP])
            try audioSession.setActive(true)
            let settings: [String: Any] = [AVFormatIDKey: Int(kAudioFormatMPEG4AAC), AVSampleRateKey: 16_000, AVNumberOfChannelsKey: 1, AVEncoderAudioQualityKey: AVAudioQuality.high.rawValue]
            let recorder = try AVAudioRecorder(url: recordingURL, settings: settings)
            guard recorder.record() else { throw CocoaError(.fileWriteUnknown) }
            self.recorder = recorder
            error = nil
            recorded = false
            recording = true
        } catch { self.error = "Could not start recording: \(error.localizedDescription)" }
    }

    func stop() {
        recorder?.stop()
        recorded = recorder != nil
        recorder = nil
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false)
    }

    func clearPhoneAudio() {
        if recording { stop() }
        cancelTranscription()
        player?.stop()
        player = nil
        do {
            if FileManager.default.fileExists(atPath: recordingURL.path) { try FileManager.default.removeItem(at: recordingURL) }
            recorded = false
            transcription = ""
            error = nil
        } catch { self.error = "Could not delete recording: \(error.localizedDescription)" }
    }

    func play() {
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback)
            let player = try AVAudioPlayer(contentsOf: recordingURL)
            guard player.play() else { throw CocoaError(.fileReadUnknown) }
            self.player = player
            error = nil
        } catch { self.error = "Could not play recording: \(error.localizedDescription)" }
    }

    func cancelTranscription() {
        recognitionGeneration += 1
        recognition?.cancel()
        recognition = nil
        transcribing = false
    }

    func transcribe(language: String) async {
        cancelTranscription()
        let generation = recognitionGeneration
        let allowed = await withCheckedContinuation { continuation in
            SFSpeechRecognizer.requestAuthorization { continuation.resume(returning: $0 == .authorized) }
        }
        guard generation == recognitionGeneration else { return }
        guard allowed else { error = "Speech recognition access is denied. Allow it in Settings."; return }
        let locale = language.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let recognizer = locale.isEmpty ? SFSpeechRecognizer() : SFSpeechRecognizer(locale: Locale(identifier: locale)), recognizer.isAvailable else { error = "Speech recognition is unavailable for this language."; return }
        let request = SFSpeechURLRecognitionRequest(url: recordingURL)
        request.shouldReportPartialResults = true
        transcribing = true
        error = nil
        recognition = recognizer.recognitionTask(with: request) { [weak self] result, error in
            Task { @MainActor in
                guard let self, self.recognitionGeneration == generation else { return }
                if let result { self.transcription = result.bestTranscription.formattedString }
                if let error { self.error = "Could not transcribe recording: \(error.localizedDescription)" }
                if error != nil || result?.isFinal == true { self.recognition = nil; self.transcribing = false }
            }
        }
    }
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
    @SwiftUI.AppStorage("speechLanguage") private var language = ""
    var body: some View {
        Section("Phone microphone") {
            if audio.recording {
                Button("Stop recording") { audio.stop() }
            } else {
                Button("Start recording") { Task { await audio.start() } }
            }
            Button("Play recording") { audio.play() }.disabled(!audio.recorded)
            Button("Delete recording", role: .destructive) { audio.clearPhoneAudio() }.disabled(!audio.recorded && !audio.recording)
            TextField("Speech language, e.g. en-US (optional)", text: $language).textInputAutocapitalization(.never)
            if audio.transcribing {
                Button("Cancel transcription") { audio.cancelTranscription() }
            } else {
                Button("Transcribe recording") { Task { await audio.transcribe(language: language) } }.disabled(!audio.recorded)
            }
            if !audio.transcription.isEmpty { Text(audio.transcription).textSelection(.enabled) }
            if let error = audio.error { Text(error).foregroundStyle(.red) }
            Text("Recording and transcription stay on this phone. Sending audio to the glasses is not available yet.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct GlassesAudioSection: View {
    @ObservedObject var audio: AudioFeatures
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        Section("Glasses microphone") {
            Button("Start glasses audio") { client.performAction("action.ai.g2-audio-start") }
                .accessibilityIdentifier("action-ai-g2-audio-start")
            Button("Stop glasses audio") { client.performAction("action.ai.g2-audio-stop") }
                .accessibilityIdentifier("action-ai-g2-audio-stop")
            LabeledContent("Audio retained", value: "\(audio.glassesSamples) samples")
            LabeledContent("Dropped frames", value: "\(audio.droppedFrames)")
            Button("Play glasses recording") { audio.playGlassesAudio() }.disabled(audio.glassesSamples == 0)
            Button("Clear glasses recording") { audio.clearGlassesAudio() }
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
