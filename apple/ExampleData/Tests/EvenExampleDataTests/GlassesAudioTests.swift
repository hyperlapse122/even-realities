import EvenExampleData
import XCTest

@MainActor
private final class FakeSession: VoiceQuestionSession {
    var sent: [String] = []
    var refusal: String?
    var source: String? = "voice"
    var capture: Data? = Data([1, 0])
    func submitVoiceAction(_ action: String, payload: String) -> String? {
        sent.append(action.replacingOccurrences(of: "action.ai.g2-even-ai-", with: "") + payload)
        return refusal
    }
    func microphone() throws -> GlassesMicrophone {
        let source = source.map { "\"\($0)\"" } ?? "null"
        return try .decode(snapshot: #"{"mic":{"pending":false,"armed":true,"capturing":false,"captureReady":\#(capture != nil),"captureSource":\#(source),"packets":3},"error":null}"#)
    }
    func takeCapture() -> Data? { defer { capture = nil }; return capture }
}

@MainActor
final class GlassesAudioTests: XCTestCase {
    private let session = FakeSession()
    private let questions = VoiceQuestions()

    private func connect(_ generation: UInt64?, _ source: SpeechSource) -> String? {
        questions.connectionChanged(generation: generation, source: source, emulator: true, session: session)
    }

    func testVoiceWakeIsPreparedBeforeListeningOncePerConnectionAndRetriedAfterARefusal() {
        for _ in 0..<2 { XCTAssertNil(connect(4, .host)) }
        XCTAssertEqual(session.sent, [#"initialize{"renode":true}"#, #"set-auto-capture{"enable":true}"#])
        session.sent = []; session.refusal = "busy"
        XCTAssertEqual(connect(5, .host), "busy")
        session.sent = []; session.refusal = nil
        for _ in 0..<2 { XCTAssertNil(connect(5, .host)) }
        XCTAssertEqual(session.sent, [#"initialize{"renode":true}"#, #"set-auto-capture{"enable":true}"#])
        session.sent = []
        XCTAssertNil(connect(nil, .host)); XCTAssertNil(connect(5, .host))
        XCTAssertEqual(session.sent.first, #"initialize{"renode":true}"#, "a lost link is prepared again")
    }

    func testListensOncePerConnectionAndFollowsTheSpeechSource() {
        func listened() -> [String] { session.sent.filter { $0.hasPrefix("set-auto-capture") } }
        XCTAssertNil(connect(nil, .host))
        XCTAssertTrue(session.sent.isEmpty)
        for _ in 0..<2 { XCTAssertNil(connect(4, .host)) }
        XCTAssertEqual(listened(), [#"set-auto-capture{"enable":true}"#])
        XCTAssertNil(connect(4, .off)); XCTAssertNil(connect(5, .off))
        XCTAssertEqual(listened().dropFirst(), [#"set-auto-capture{"enable":false}"#, #"set-auto-capture{"enable":false}"#])
        session.refusal = "busy"
        XCTAssertEqual(connect(6, .apple), "busy")
        session.refusal = nil
        XCTAssertNil(connect(6, .apple))
        XCTAssertEqual(listened().count, 5, "a refused request is sent again")
    }

    func testOneSpokenQuestionIsReturnedOnceAndOtherCapturesAreLeftAlone() throws {
        for source in ["timed", "recent", nil] {
            session.source = source
            XCTAssertNil(try questions.spokenQuestion(active: true, busy: false, session: session)); XCTAssertNotNil(session.capture)
        }
        session.source = "voice"
        XCTAssertEqual(try questions.spokenQuestion(active: true, busy: false, session: session), Data([1, 0]))
        XCTAssertNil(try questions.spokenQuestion(active: true, busy: false, session: session))
        for (active, busy) in [(false, false), (true, true)] {
            session.capture = Data([2, 0])
            XCTAssertNil(try questions.spokenQuestion(active: active, busy: busy, session: session)); XCTAssertNil(session.capture)
        }
    }

    func testRecentAudioNamesWhyItCannotBeUsed() throws {
        XCTAssertThrowsError(try questions.recentQuestion(source: .off, session: session)); XCTAssertTrue(session.sent.isEmpty)
        for (error, words) in ["no_recent_audio": "No recent glasses audio", "recent_audio_too_quiet": "too quiet",
                               "a firmware wake is required for recent capture": "Wake Even AI", "left G2 lens is required": "left lens", "other": "other"] {
            session.refusal = error
            XCTAssertThrowsError(try questions.recentQuestion(source: .apple, session: session)) { XCTAssertTrue($0.localizedDescription.contains(words), $0.localizedDescription) }
        }
        session.refusal = nil
        XCTAssertEqual(try questions.recentQuestion(source: .apple, session: session), Data([1, 0]))
        XCTAssertThrowsError(try questions.recentQuestion(source: .apple, session: session)) { XCTAssertTrue($0.localizedDescription.contains("No recent")) }
    }

    func testUnavailableAudioHasAReasonForEveryCause() {
        func reason(right: Bool = true, left: Bool = true, transport: Bool = true, decoder: Bool = true) -> String {
            GlassesMicrophone.unavailableReason(rightReady: right, leftReady: left, transportSupported: transport, decoderSupported: decoder) ?? ""
        }
        XCTAssertEqual(reason(), "")
        XCTAssertTrue(reason(right: false).contains("right lens")); XCTAssertTrue(reason(left: false).contains("left lens"))
        XCTAssertTrue(reason(transport: false).contains("does not support")); XCTAssertTrue(reason(decoder: false).contains("decoder is unavailable"))
    }

    func testFailedRecognitionAllowsRetryAndOnlyAnExplicitDemo() async throws {
        struct Unavailable: Error {}
        var fail = true, calls = 0
        let workflow = GlassesSpeechWorkflow(recognize: { calls += 1; if fail { throw Unavailable() }; return "Recognized speech" },
                                             summarize: { XCTAssertEqual($0, .summarize(["Recognized speech"])); return .answer("Real summary") }, demoText: { "demo" })
        for conversation in [false, true] {
            fail = true
            do { _ = try await workflow.run(.microphone, conversation: conversation); XCTFail("Expected a failure") } catch { XCTAssertTrue(error is Unavailable) }
            let before = calls
            let demo = try await workflow.run(.demo, conversation: conversation)
            XCTAssertEqual(demo, GlassesSpeechResult(transcript: "demo", summary: nil, demo: true, note: nil)); XCTAssertEqual(calls, before)
            fail = false
            let result = try await workflow.run(.microphone, conversation: conversation)
            XCTAssertEqual(result, GlassesSpeechResult(transcript: "Recognized speech", summary: conversation ? "Real summary" : nil, demo: false, note: nil))
        }
        XCTAssertEqual(calls, 4)
    }

    func testUnavailableModelKeepsTheTranscriptAndLabelsTheMockSummary() async throws {
        let workflow = GlassesSpeechWorkflow(recognize: { XCTFail("A typed transcript needs no microphone"); return "" },
                                             summarize: { _ in .fallback(sample: "Sample", reason: "Model not ready.") }, demoText: { "" })
        let result = try await workflow.run(.summarize("Meet at the station"), conversation: true)
        XCTAssertEqual(result.transcript, "Meet at the station"); XCTAssertEqual(result.summary, "Sample"); XCTAssertFalse(result.demo)
        XCTAssertEqual(result.note, "Model not ready. A mock summary was sent with your transcript.")
        let typed = try await workflow.run(.typed("Text", summary: "Mine"), conversation: true)
        XCTAssertEqual(typed.summary, "Mine")
    }
}
