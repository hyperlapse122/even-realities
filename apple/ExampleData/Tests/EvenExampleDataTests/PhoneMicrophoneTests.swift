import EvenExampleData
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest

@MainActor
private final class FakeRecorder: PhoneRecorder {
    var unavailableReason: String?
    var allowed = PhoneMicPermission.granted
    var onRequest = PhoneMicPermission.granted
    var requestFailure: Error?
    var startFailure: Error?
    var calls: [String] = []
    var running = false
    var held: CheckedContinuation<Void, Never>?
    var holdStart = false
    var onPCM: ((Data) -> Void)?
    var onEnded: ((PhoneMicFailure) -> Void)?

    func permission() -> PhoneMicPermission { allowed }
    func requestPermission() async throws -> PhoneMicPermission {
        calls.append("request")
        if let requestFailure { throw requestFailure }
        allowed = onRequest
        return allowed
    }
    func start(onPCM: @escaping @MainActor (Data) -> Void, onEnded: @escaping @MainActor (PhoneMicFailure) -> Void) async throws {
        calls.append("start")
        if holdStart { await withCheckedContinuation { held = $0 } }
        if let startFailure { throw startFailure }
        self.onPCM = onPCM; self.onEnded = onEnded
        running = true
    }
    func stop() { calls.append("stop"); running = false }
}

@MainActor
final class PhoneMicrophoneTests: XCTestCase {
    private let recorder = FakeRecorder()
    private func denied() -> PhoneMicFailure { PhoneMicFailure(.permissionDenied, "Microphone access is denied. Allow it in Settings.") }

    func testAsksOnceAndKeepsOnlyStoppedAudioReadyToSend() async {
        recorder.allowed = .undetermined
        let microphone = PhoneMicrophone(recorder: recorder)
        XCTAssertEqual(microphone.permission, .undetermined)
        await microphone.start()
        recorder.onPCM?(Data([1, 0, 2, 0])); recorder.onPCM?(Data([3, 0]))
        XCTAssertEqual(recorder.calls, ["request", "start"])
        XCTAssertEqual(microphone.status, .running); XCTAssertEqual(microphone.permission, .granted); XCTAssertNil(microphone.failure)
        XCTAssertEqual(microphone.chunks, 2); XCTAssertEqual(microphone.retainedBytes, 6)
        XCTAssertNil(microphone.stoppedPCM)
        microphone.stop()
        XCTAssertFalse(recorder.running); XCTAssertEqual(microphone.status, .idle)
        XCTAssertEqual(microphone.stoppedPCM, Data([1, 0, 2, 0, 3, 0]))
        recorder.onPCM?(Data([9, 0]))
        XCTAssertEqual(microphone.stoppedPCM, Data([1, 0, 2, 0, 3, 0]))
        await microphone.start(); microphone.stop()
        XCTAssertEqual(recorder.calls.filter { $0 == "request" }.count, 1)
        XCTAssertNil(microphone.stoppedPCM, "a new recording must replace the old one")
    }

    func testDeniedPermissionDoesNotRecordAndIsReadAgainAfterSettings() async {
        recorder.allowed = .denied
        let microphone = PhoneMicrophone(recorder: recorder)
        await microphone.start()
        XCTAssertFalse(recorder.calls.contains("request")); XCTAssertFalse(recorder.calls.contains("start"))
        XCTAssertEqual(microphone.status, .idle); XCTAssertEqual(microphone.permission, .denied); XCTAssertEqual(microphone.failure, denied())
        recorder.allowed = .granted; microphone.refreshPermission()
        XCTAssertEqual(microphone.permission, .granted); XCTAssertNil(microphone.failure)

        recorder.allowed = .undetermined; recorder.onRequest = .denied
        await microphone.start()
        XCTAssertEqual(recorder.calls.filter { $0 == "request" }.count, 1); XCTAssertEqual(microphone.failure, denied())
    }

    func testStartFailureAndInterruptionAreTypedAndAllowRetry() async {
        let held = PhoneMicFailure(.unavailable, "The microphone is held by another app")
        recorder.startFailure = held
        let microphone = PhoneMicrophone(recorder: recorder)
        await microphone.start()
        XCTAssertEqual(microphone.status, .idle); XCTAssertEqual(microphone.failure, held); XCTAssertFalse(recorder.running)
        recorder.startFailure = nil
        await microphone.start(); XCTAssertEqual(microphone.status, .running); XCTAssertNil(microphone.failure)
        let interrupted = PhoneMicFailure(.interrupted, "The audio session was interrupted")
        recorder.onPCM?(Data([1, 0])); recorder.onEnded?(interrupted)
        XCTAssertEqual(microphone.status, .idle); XCTAssertEqual(microphone.failure, interrupted); XCTAssertFalse(recorder.running)
        XCTAssertEqual(microphone.stoppedPCM, Data([1, 0]))
    }

    func testUnexpectedNativeErrorsAndPartialSamplesBecomeUnavailable() async {
        struct Broken: LocalizedError { var errorDescription: String? { "bridge down" } }
        recorder.allowed = .undetermined; recorder.requestFailure = Broken()
        let microphone = PhoneMicrophone(recorder: recorder)
        await microphone.start()
        XCTAssertEqual(microphone.failure?.code, .unavailable); XCTAssertTrue(microphone.failure?.message.contains("bridge down") == true)
        recorder.allowed = .granted
        await microphone.start(); recorder.onPCM?(Data([1, 2, 3]))
        XCTAssertEqual(microphone.failure?.code, .unavailable); XCTAssertEqual(microphone.status, .idle); XCTAssertFalse(recorder.running)
    }

    func testSecondStartKeepsTheRunningRecording() async {
        let microphone = PhoneMicrophone(recorder: recorder)
        await microphone.start(); await microphone.start()
        XCTAssertEqual(recorder.calls.filter { $0 == "start" }.count, 1)
        XCTAssertEqual(microphone.status, .running); XCTAssertEqual(microphone.failure?.code, .alreadyRunning)
    }

    func testStopDuringAPendingStartReleasesTheRecorder() async {
        recorder.holdStart = true
        let microphone = PhoneMicrophone(recorder: recorder)
        let starting = Task { await microphone.start() }
        while recorder.held == nil { await Task.yield() }
        XCTAssertEqual(microphone.status, .starting)
        microphone.stop(); await microphone.start()
        XCTAssertEqual(microphone.failure?.code, .alreadyRunning)
        recorder.held?.resume(); await starting.value
        XCTAssertFalse(recorder.running); XCTAssertEqual(recorder.calls, ["start", "stop", "stop"]); XCTAssertEqual(microphone.status, .idle)
    }

    func testCloseStopsAndRefusesANewRecording() async {
        let microphone = PhoneMicrophone(recorder: recorder)
        await microphone.start(); microphone.close()
        XCTAssertFalse(recorder.running)
        await microphone.start()
        XCTAssertEqual(recorder.calls.filter { $0 == "start" }.count, 1); XCTAssertEqual(microphone.status, .idle)
    }

    func testMissingMicrophoneIsUnavailableWithoutAsking() async {
        recorder.unavailableReason = "This device has no microphone."
        let microphone = PhoneMicrophone(recorder: recorder)
        await microphone.start(); microphone.stop()
        XCTAssertEqual(microphone.unavailableReason, "This device has no microphone.")
        XCTAssertEqual(microphone.failure, PhoneMicFailure(.unavailable, "This device has no microphone.")); XCTAssertTrue(recorder.calls.isEmpty)
    }

    func testRecordingKeepsTheNewestAudio() async {
        let microphone = PhoneMicrophone(recorder: recorder, limit: 4)
        await microphone.start(); recorder.onPCM?(Data([1, 0, 2, 0])); recorder.onPCM?(Data([3, 0])); microphone.stop()
        XCTAssertEqual(microphone.stoppedPCM, Data([2, 0, 3, 0]))
    }

    func testNewMicrophoneIsIdleWithoutInventedAudio() {
        let phone = PhoneMicrophone(recorder: recorder)
        XCTAssertEqual(phone.status, .idle)
        XCTAssertNil(phone.failure)
        XCTAssertEqual(phone.chunks, 0)
        XCTAssertNil(phone.stoppedPCM)
        XCTAssertTrue(recorder.calls.isEmpty)
    }

    func testStoppedRecordingBecomesAQuestionForTheHost() async throws {
        var bodies: [[String: String]] = []
        let host = HostInference { request in
            bodies.append(try JSONDecoder().decode([String: String].self, from: request.httpBody ?? Data()))
            let text = request.url?.path == "/transcribe" ? "Phone question" : "Answer to phone question"
            return (Data(#"{"text":"\#(text)"}"#.utf8), HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
        let phone = PhoneMicrophone(recorder: recorder)
        await phone.start()
        recorder.onPCM?(Data([1, 0, 2, 0]))
        XCTAssertNil(phone.stoppedPCM)
        phone.stop()
        let pcm = try XCTUnwrap(phone.stoppedPCM)
        let question = try await host.transcribe(pcm, language: "")
        let answer = try await host.generate(.answer(question))
        XCTAssertEqual(bodies.first?["pcm"], "AQACAA==")
        XCTAssertEqual(bodies.last?["text"], "Phone question")
        XCTAssertEqual(answer, "Answer to phone question")
    }
}
