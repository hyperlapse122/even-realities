#if os(macOS) && canImport(Speech) && canImport(AVFoundation) && compiler(>=6.2)
import AVFoundation
import Speech
import XCTest
@testable import EvenExampleData

@available(iOS 26.0, macOS 26.0, *)
final class DictationTests: XCTestCase {
    func testAnUnsupportedLanguageIsNamed() async throws {
        let outcome = try await Dictation.transcribe(Data(repeating: 1, count: 3200), language: " tlh ")
        XCTAssertEqual(outcome, .unavailable("Dictation does not support tlh."))
    }

    func testAMissingModelIsNamed() async throws {
        let installed = await DictationTranscriber.installedLocales.map(\.identifier)
        let supported = await DictationTranscriber.supportedLocales
        guard let missing = supported.first(where: { !installed.contains($0.identifier) }) else { throw XCTSkip("Every dictation model is installed here.") }
        let outcome = try await Dictation.transcribe(Data(repeating: 1, count: 3200), language: missing.identifier)
        XCTAssertEqual(outcome, .unavailable("The dictation model for \(missing.identifier) is not installed."))
    }

    func testAudioThatIsNotPCM16IsRefused() async {
        for data in [Data(), Data([1])] {
            var message: String?
            do { _ = try await Dictation.transcribe(data, language: "en-US") } catch { message = "\(error.localizedDescription)" }
            XCTAssertEqual(message, "Expected nonempty 16 kHz mono PCM16 audio.")
        }
        let samples = Dictation.pcm16Buffer(Data([1, 0, 255, 255]))
        XCTAssertEqual(samples?.frameLength, 2)
        XCTAssertEqual(samples?.int16ChannelData?[0][1], -1)
    }

    /// A synthesized voice goes through the model that is installed on this computer.
    func testSpokenWordsBecomeText() async throws {
        guard await DictationTranscriber.installedLocales.contains(where: { $0.identifier == "en_US" }) else { throw XCTSkip("The en_US dictation model is not installed here.") }
        let pcm = try speak("Please add fresh milk to the shopping list.")
        guard case .text(let text) = try await Dictation.transcribe(pcm, language: "en-US") else { return XCTFail("Dictation was unavailable") }
        XCTAssertTrue(text.lowercased().contains("milk"), text)
        XCTAssertTrue(text.lowercased().contains("shopping list"), text)
    }

    func testCancellationEndsARunningTranscription() async throws {
        guard await DictationTranscriber.installedLocales.contains(where: { $0.identifier == "en_US" }) else { throw XCTSkip("The en_US dictation model is not installed here.") }
        let pcm = try speak("One two three four five six seven eight nine ten.")
        let task = Task { try await Dictation.transcribe(pcm, language: "en-US") }
        task.cancel()
        do { _ = try await task.value; XCTFail("The cancelled request returned") } catch {}
    }

    private func speak(_ text: String) throws -> Data {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).wav")
        defer { try? FileManager.default.removeItem(at: file) }
        let say = Process()
        say.executableURL = URL(fileURLWithPath: "/usr/bin/say")
        say.arguments = ["-v", "Samantha", "-o", file.path, "--data-format=LEI16@16000", text]
        try say.run()
        say.waitUntilExit()
        XCTAssertEqual(say.terminationStatus, 0)
        let audio = try AVAudioFile(forReading: file, commonFormat: .pcmFormatInt16, interleaved: true)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: audio.processingFormat, frameCapacity: AVAudioFrameCount(audio.length)))
        try audio.read(into: buffer)
        return Data(bytes: try XCTUnwrap(buffer.int16ChannelData?[0]), count: Int(buffer.frameLength) * 2)
    }
}
#endif
