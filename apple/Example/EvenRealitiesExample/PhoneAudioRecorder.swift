import AVFoundation
import EvenExampleData

private let targetRate = 16_000.0
private let chunkBytes = Int(targetRate) * 2 / 10 // 100 ms of mono PCM16

/// Records the phone microphone. Every way out removes the tap, stops the engine and deactivates the session.
@MainActor
final class PhoneAudioRecorder: PhoneRecorder {
    private var engine: AVAudioEngine?
    private var observers: [NSObjectProtocol] = []

    var unavailableReason: String? {
        Bundle.main.object(forInfoDictionaryKey: "NSMicrophoneUsageDescription") == nil ? "This build cannot use the phone microphone." : nil
    }

    func permission() -> PhoneMicPermission {
        switch AVAudioSession.sharedInstance().recordPermission {
        case .granted: return .granted
        case .denied: return .denied
        default: return .undetermined
        }
    }

    func requestPermission() async throws -> PhoneMicPermission {
        _ = await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            AVAudioSession.sharedInstance().requestRecordPermission { continuation.resume(returning: $0) }
        }
        return permission()
    }

    func start(onPCM: @escaping @MainActor (Data) -> Void, onEnded: @escaping @MainActor (PhoneMicFailure) -> Void) async throws {
        stop()
        do { try begin(onPCM: onPCM, onEnded: onEnded) }
        catch {
            stop()
            throw error
        }
    }

    func stop() {
        observers.forEach { NotificationCenter.default.removeObserver($0) }
        observers.removeAll()
        guard let engine else { return }
        self.engine = nil
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func begin(onPCM: @escaping @MainActor (Data) -> Void, onEnded: @escaping @MainActor (PhoneMicFailure) -> Void) throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playAndRecord, mode: .default, options: [.mixWithOthers, .defaultToSpeaker])
        try session.setActive(true)
        let engine = AVAudioEngine()
        self.engine = engine
        guard session.isInputAvailable else { throw PhoneMicFailure(.unavailable, "No audio input is available.") }
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0, let converter = PCMConverter(from: format) else {
            throw PhoneMicFailure(.unavailable, "The audio input has no usable format.")
        }
        let finish: @Sendable (String) -> Void = { message in
            // The tap must not remove itself.
            Task { @MainActor in onEnded(PhoneMicFailure(.interrupted, message)) }
        }
        input.installTap(onBus: 0, bufferSize: 4096, format: format) { buffer, _ in
            switch converter.convert(buffer) {
            case .success(let chunks): for chunk in chunks { Task { @MainActor in onPCM(chunk) } }
            case .failure(let error): finish(error.localizedDescription)
            }
        }
        let center = NotificationCenter.default
        observers = [
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: nil) { note in
                guard note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt == AVAudioSession.InterruptionType.began.rawValue else { return }
                finish("Another app interrupted the recording.")
            },
            center.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: nil) { _ in
                finish("The audio input changed, so the recording stopped.")
            },
            center.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: nil) { _ in
                finish("iOS restarted its audio service, so the recording stopped.")
            },
        ]
        engine.prepare()
        try engine.start()
    }
}

/// Used only from the audio tap, which calls it one buffer at a time.
private final class PCMConverter: @unchecked Sendable {
    private let converter: AVAudioConverter
    private let target: AVAudioFormat
    private var pending = Data()

    init?(from format: AVAudioFormat) {
        guard let target = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: targetRate, channels: 1, interleaved: true),
              let converter = AVAudioConverter(from: format, to: target) else { return nil }
        self.target = target
        self.converter = converter
    }

    /// Returns complete 100 ms chunks.
    func convert(_ buffer: AVAudioPCMBuffer) -> Result<[Data], Error> {
        let capacity = AVAudioFrameCount(Double(buffer.frameLength) * target.sampleRate / buffer.format.sampleRate) + 32
        guard let output = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: capacity) else {
            return .failure(PhoneMicFailure(.interrupted, "Could not convert the recording."))
        }
        var supplied = false
        var failure: NSError?
        let status = converter.convert(to: output, error: &failure) { _, input in
            input.pointee = supplied ? .noDataNow : .haveData
            defer { supplied = true }
            return supplied ? nil : buffer
        }
        if let failure { return .failure(failure) }
        guard status != .error, let samples = output.int16ChannelData else {
            return .failure(PhoneMicFailure(.interrupted, "Could not convert the recording."))
        }
        pending.append(Data(bytes: samples[0], count: Int(output.frameLength) * 2))
        var chunks: [Data] = []
        while pending.count >= chunkBytes {
            chunks.append(Data(pending.prefix(chunkBytes)))
            pending.removeFirst(chunkBytes)
        }
        return .success(chunks)
    }
}
