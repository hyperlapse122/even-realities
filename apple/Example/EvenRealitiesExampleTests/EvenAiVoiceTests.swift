import EvenExampleData
import EvenRealities
import EvenRealitiesTesting
import XCTest
@testable import EvenRealitiesExample

/// Real G2 firmware speaks to the app's voice controller. The host bridge is the only stand-in.
@MainActor
final class EvenAiVoiceTests: XCTestCase {
    private var requests: [String] = []
    private var transcribed: [Data] = []
    private var saved: [String: Any] = [:]
    private let keys = ["aiSpeechSource", "inferenceProvider", "speechLanguage"]
    private lazy var host = HostInference { [unowned self] request in try await self.reply(request) }
    private lazy var audio = AudioFeatures(host: host)
    private lazy var assistant = OnDeviceAssistant(host: host)
    private lazy var history = AssistantHistory(url: FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(UUID().uuidString).json"))
    private lazy var controller = EvenAiController(audio: audio, assistant: assistant, history: history)

    override func setUp() async throws {
        for key in keys { saved[key] = UserDefaults.standard.object(forKey: key) }
        UserDefaults.standard.set("host", forKey: "aiSpeechSource")
        UserDefaults.standard.set("host", forKey: "inferenceProvider")
    }
    override func tearDown() async throws {
        for key in keys { UserDefaults.standard.set(saved[key], forKey: key) }
    }

    func testOneSpokenQuestionIsSentAfterSilence() async throws {
        try await listen { control, _ in
            let quiet = try await self.microphonePackets(control, after: 30)
            XCTAssertGreaterThanOrEqual(quiet, 30)
            XCTAssertTrue(self.requests.isEmpty, "Silence was submitted")
            try await self.speak(control, milliseconds: 400)
            try await self.wait("one question") { self.requests.count == 2 && self.history.turns.count == 1 }
            _ = try await self.microphonePackets(control, after: 30)
            XCTAssertEqual(self.requests, ["/transcribe", "/generate"])
            XCTAssertTrue(self.transcribed[0].contains { $0 != 0 })
            XCTAssertEqual(self.history.turns.first?.answer, "It is noon.")
        }
    }

    func testRecentAudioIsAskedOnRequestAndQuietAudioIsRefused() async throws {
        try await listen { control, _ in
            _ = try await self.microphonePackets(control, after: 30)
            self.controller.askGlassesRecording()
            XCTAssertTrue(self.controller.error?.contains("too quiet") == true)
            XCTAssertTrue(self.requests.isEmpty)
            try await self.speak(control, milliseconds: 5_000)
            _ = try await self.microphonePackets(control, after: 10)
            self.controller.askGlassesRecording()
            try await self.wait("an answer") { self.requests.count == 2 }
            XCTAssertGreaterThanOrEqual(self.transcribed[0].count, 16_000)
        }
    }

    func testAppFeaturesTranscribeCapturedFirmwareAudio() async throws {
        try await listen(wake: false) { control, client in
            try await self.speak(control, milliseconds: 8_000)
            let heard = try await self.audio.transcribeGlassesSpeech(client: client, source: "host", language: "en", onListening: {}, onRecognizing: {})
            XCTAssertEqual(heard, "What time is it?")
            XCTAssertTrue(self.transcribed[0].contains { $0 != 0 })
        }
    }

    private func listen(wake: Bool = true, _ test: (EmulatorControl, EvenRealitiesClient) async throws -> Void) async throws {
        let values = ["EVEN_UI_BRIDGE_URL", "EVEN_UI_BRIDGE_TOKEN", "EVEN_TEST_CONTROL_URL", "EVEN_TEST_CONTROL_TOKEN"].map { ProcessInfo.processInfo.environment[$0] ?? "" }
        guard let url = URL(string: values[0]), let controlURL = URL(string: values[2]), values.allSatisfy({ !$0.isEmpty }) else {
            throw XCTSkip("Start a private even-test-host for each test and pass its bridge and control addresses to the test scheme.")
        }
        let control = EmulatorControl(url: controlURL, token: values[3])
        let client = EvenRealitiesClient(transport: try EmulatorTransport(url: url, token: values[1]))
        controller.bind(client: client, renode: true)
        client.onProtocolEvent = { [unowned self] event in
            self.audio.accept(event)
            self.controller.accept(event, client: client)
        }
        let connection = client.$snapshot.sink { [unowned self] in self.controller.connectionChanged($0) }
        defer { connection.cancel() }
        do {
            client.startScan()
            try await wait("both lenses") { client.snapshot.devices.filter { $0.role != .r1 }.count == 2 }
            client.stopScan()
            for found in client.snapshot.devices where found.role != .r1 {
                client.connect(Device(id: found.deviceId, name: found.name, role: DeviceRole(coreRole: found.role), rssi: Int(found.rssi)))
            }
            try await wait("ready lenses") { client.snapshot.links.filter { $0.role != .r1 && $0.phase == .ready }.count == 2 }
            if wake {
                client.performAction("action.ai.g2-even-ai-set-voice-wake", payload: #"{"enable":true}"#)
                // A wake that overtakes the configuration starts no microphone.
                try await configurationArrived(control)
                _ = try await control.command("inject", params: ["device": .string("g2"), "kind": .string("hey_even"), "payload": .object([:])])
                try await wait("wake") { self.controller.observation.active }
            }
            try await test(control, client)
        } catch {
            await client.close()
            throw error
        }
        await client.close()
    }

    private func configurationArrived(_ control: EmulatorControl) async throws {
        for _ in 0..<40 {
            guard case .array(let events) = try await control.command("events", params: ["limit": .number(100_000)]) else { break }
            let arrived = events.contains { event in
                guard case .object(let fields) = event, fields["kind"] == .string("uart1"), case .object(let data) = fields["data"],
                      case .string(let line) = data["line"] else { return false }
                return line.contains("app rx cmd=10")
            }
            if arrived { return }
            _ = try await control.command("advance", params: ["ms": .number(100)])
        }
        throw NSError(domain: "EvenAiVoiceTests", code: 2, userInfo: [NSLocalizedDescriptionKey: "The firmware never took the voice configuration"])
    }

    private func speak(_ control: EmulatorControl, milliseconds: Int) async throws {
        let samples = Array(repeating: [JSONValue.number(0), .number(36), .number(0), .number(220)], count: milliseconds * 4).flatMap { $0 }
        _ = try await control.command("inject", params: ["device": .string("g2"), "kind": .string("mic_pcm"), "payload": .object([
            "lens": .string("left"), "path": .string("i2s0"), "format": .string("pcm16le"), "clear": .bool(true), "data": .array(samples),
        ])])
    }

    /// Waits until the left lens sent this many more microphone packets.
    private func microphonePackets(_ control: EmulatorControl, after count: Int) async throws -> Int {
        let start = audio.glassesSamples
        // One packet has five LC3 frames of 10 ms at 16 kHz.
        try await wait("microphone packets") { self.audio.glassesSamples - start >= count * 800 || self.audio.glassesSamples >= 480_000 }
        return (audio.glassesSamples - start) / 800
    }

    private func wait(_ name: String, _ condition: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(120)
        while !condition() {
            guard Date() < deadline else { throw NSError(domain: "EvenAiVoiceTests", code: 1, userInfo: [NSLocalizedDescriptionKey: "Timed out waiting for \(name)"]) }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
    }

    private func reply(_ request: URLRequest) throws -> (Data, HTTPURLResponse) {
        let path = request.url?.path ?? ""
        requests.append(path)
        let body = try JSONDecoder().decode([String: String].self, from: request.httpBody ?? Data())
        if path == "/transcribe" { transcribed.append(Data(base64Encoded: body["pcm"] ?? "") ?? Data()) }
        let text = path == "/transcribe" ? "What time is it?" : "It is noon."
        return (Data("{\"text\":\"\(text)\"}".utf8), HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
    }
}
