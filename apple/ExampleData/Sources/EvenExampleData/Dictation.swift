#if canImport(Speech) && canImport(AVFoundation) && compiler(>=6.2)
import AVFoundation
import Speech

/// On-device dictation of iOS 26. It needs no permission request.
@available(iOS 26.0, macOS 26.0, *)
public enum Dictation {
    public enum Outcome: Equatable, Sendable {
        case text(String)
        /// Dictation cannot take this input here, and why. The older recognizer may still take it.
        case unavailable(String)
    }

    /// Transcribes 16 kHz mono PCM16 audio. An empty language means the one of the phone.
    public static func transcribe(_ pcm: Data, language: String) async throws -> Outcome {
        guard let buffer = pcm16Buffer(pcm) else { throw SpeechProviderFailure("Expected nonempty 16 kHz mono PCM16 audio.") }
        let code = language.trimmingCharacters(in: .whitespacesAndNewlines)
        let requested = code.isEmpty ? Locale.current : Locale(identifier: code)
        guard let locale = await DictationTranscriber.supportedLocale(equivalentTo: requested) else {
            return .unavailable("Dictation does not support \(requested.identifier).")
        }
        guard await DictationTranscriber.installedLocales.contains(where: { $0.identifier == locale.identifier }) else {
            return .unavailable("The dictation model for \(locale.identifier) is not installed.")
        }
        let transcriber = DictationTranscriber(locale: locale, preset: .shortDictation)
        guard await SpeechAnalyzer.bestAvailableAudioFormat(compatibleWith: [transcriber]) == buffer.format else {
            return .unavailable("Dictation cannot use this audio format.")
        }
        try Task.checkCancellation()
        let analyzer = SpeechAnalyzer(modules: [transcriber])
        return try await withTaskCancellationHandler {
            let results = Task {
                var text = ""
                for try await result in transcriber.results { text += String(result.text.characters) }
                return text
            }
            do {
                let (stream, continuation) = AsyncStream.makeStream(of: AnalyzerInput.self)
                continuation.yield(AnalyzerInput(buffer: buffer))
                continuation.finish()
                if let end = try await analyzer.analyzeSequence(stream) { try await analyzer.finalizeAndFinish(through: end) }
                else { await analyzer.cancelAndFinishNow() }
                let text = try await results.value
                try Task.checkCancellation()
                return .text(text)
            } catch {
                results.cancel()
                await analyzer.cancelAndFinishNow()
                throw error
            }
        } onCancel: {
            Task { await analyzer.cancelAndFinishNow() }
        }
    }

    static func pcm16Buffer(_ pcm: Data) -> AVAudioPCMBuffer? {
        guard !pcm.isEmpty, pcm.count.isMultiple(of: 2), let frames = AVAudioFrameCount(exactly: pcm.count / 2),
              let format = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16_000, channels: 1, interleaved: true),
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames), let samples = buffer.int16ChannelData?[0] else { return nil }
        buffer.frameLength = frames
        pcm.copyBytes(to: UnsafeMutableRawBufferPointer(start: samples, count: pcm.count))
        return buffer
    }
}
#endif
