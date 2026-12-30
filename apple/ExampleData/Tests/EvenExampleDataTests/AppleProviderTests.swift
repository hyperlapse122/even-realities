import EvenExampleData
import XCTest

@MainActor
final class AppleProviderTests: XCTestCase {
    private enum Failure: String, LocalizedError {
        case generation = "Generation failed"
        case permission = "Permission denied"

        var errorDescription: String? { rawValue }
    }

    private let question = InferenceRequest(text: "question", instruction: "Answer the user's question concisely.")
    private let pcm = Data((0..<160).flatMap { [UInt8($0), UInt8(1)] })

    func testAppleReceivesAnswerTranslationAndSummaryPrompts() async throws {
        let requests = [
            question,
            InferenceRequest(text: "Target language: ja\nText: text", instruction: "Translate the supplied text into the requested language. Return only the translation."),
            InferenceRequest(text: "one\ntwo", instruction: "Summarize the supplied transcript in a few concise sentences. Return only the summary."),
        ]
        var received: [InferenceRequest] = []
        let providers = inference(apple: {
            received.append($0)
            return " result \n"
        })
        for request in requests {
            let result = try await providers.generate(request, provider: .apple, demo: unexpectedDemo)
            XCTAssertEqual(result, .answer("result"))
        }
        XCTAssertEqual(received, requests)
    }

    func testGenerationDiscardsLateSuccessAndErrorAndSkipsPreCancelledRequest() async {
        for late: Result<String, Error> in [.success("late"), .failure(Failure.generation)] {
            let entered = expectation(description: "Apple started")
            var completion: CheckedContinuation<String, Error>?
            var requests: [InferenceRequest] = []
            let providers = inference(apple: { request in
                requests.append(request)
                return try await withCheckedThrowingContinuation {
                    completion = $0
                    entered.fulfill()
                }
            })
            let pending = Task {
                defer { completion = nil }
                _ = try await providers.generate(question, demo: unexpectedDemo)
            }
            await fulfillment(of: [entered], timeout: 5)
            pending.cancel()
            completion?.resume(with: late)
            await assertCancelled(pending)
            XCTAssertEqual(requests, [question])
        }

        let providers = inference(availability: {
            XCTFail("A cancelled request checked availability")
            return nil
        })
        let entered = expectation(description: "Task is ready to cancel")
        var proceed: CheckedContinuation<Void, Never>?
        let pending = Task {
            await withCheckedContinuation {
                proceed = $0
                entered.fulfill()
            }
            _ = try await providers.generate(question, demo: unexpectedDemo)
        }
        await fulfillment(of: [entered], timeout: 5)
        pending.cancel()
        proceed?.resume()
        await assertCancelled(pending)
    }

    func testMissingModelPreservesReasonAndDefaultSpeechIsOff() async throws {
        let reason = "Apple Foundation Models requires a compatible native build."
        let providers = inference(availability: { ModelUnavailable(reason) })
        let result = try await providers.generate(question, demo: { "demo" })
        XCTAssertEqual(result, .fallback(sample: "demo", reason: reason))
        XCTAssertEqual(SpeechSource(selection: nil), .off)
        XCTAssertEqual(SpeechSource(selection: "host"), .host)
    }

    func testSpeechPassesPCMAndLocaleAndPropagatesPermissionError() async throws {
        var calls = 0
        let providers = speech(apple: { pcm, locale in
            XCTAssertEqual(pcm, self.pcm)
            XCTAssertEqual(locale, "en-US")
            calls += 1
            if calls == 2 { throw Failure.permission }
            return " transcript "
        })
        let source = SpeechSource(selection: "apple")
        let transcript = try await providers.transcribe(pcm, language: "en-US", source: source, silenceMessage: "silent")
        XCTAssertEqual(transcript, "transcript")
        do {
            _ = try await providers.transcribe(pcm, language: "en-US", source: source, silenceMessage: "silent")
            XCTFail("Permission error was swallowed")
        } catch {
            XCTAssertEqual(error as? Failure, .permission)
        }
        XCTAssertEqual(calls, 2)
    }

    func testSpeechCancellationStopsItsRequestAndIgnoresLateCallbacks() async throws {
        let firstStarted = expectation(description: "First recognition started")
        let secondStarted = expectation(description: "Second recognition started")
        var callbacks: [SpeechRecognition.Completion] = []
        var stopped: [Int] = []
        let providers = speech(apple: { _, _ in
            try await SpeechRecognition.run { complete in
                let index = callbacks.count
                callbacks.append(complete)
                (index == 0 ? firstStarted : secondStarted).fulfill()
                return { stopped.append(index) }
            }
        })
        let first = Task {
            _ = try await providers.transcribe(pcm, language: "en-US", source: .apple, silenceMessage: "silent")
        }
        await fulfillment(of: [firstStarted], timeout: 5)
        let second = Task {
            try await providers.transcribe(pcm, language: "ja-JP", source: .apple, silenceMessage: "silent")
        }
        await fulfillment(of: [secondStarted], timeout: 5)
        guard callbacks.count == 2 else {
            first.cancel()
            second.cancel()
            return XCTFail("Expected two independent recognition requests")
        }
        first.cancel()
        callbacks[0](.success("stale"))
        await assertCancelled(first)
        XCTAssertEqual(stopped, [0])
        callbacks[0](.failure(Failure.permission))
        callbacks[1](.success("current"))
        let transcript = try await second.value
        XCTAssertEqual(transcript, "current")
        XCTAssertEqual(stopped, [0, 1])
    }

    func testNativeDefaultRoutesToAppleAndAppleSpeechIsSelectable() async throws {
        let providers = inference(apple: { _ in "Apple answer" })
        let answer = try await providers.generate(question, demo: unexpectedDemo)
        XCTAssertEqual(answer, .answer("Apple answer"))

        let speech = speech(apple: { _, _ in "Apple transcript" })
        let text = try await speech.transcribe(pcm, language: "", source: SpeechSource(selection: "apple"), silenceMessage: "silent")
        XCTAssertEqual(text, "Apple transcript")
    }

    func testExplicitMockAndHostRoutesAndDisabledSpeech() async throws {
        let providers = inference(availability: {
            XCTFail("Explicit mock and host bypass Apple availability")
            return nil
        }, host: { _ in "host answer" })
        let demo = try await providers.generate(question, provider: .mock, demo: { "demo" })
        XCTAssertEqual(demo, .demo("demo"))
        let host = try await providers.generate(question, provider: .host, demo: unexpectedDemo)
        XCTAssertEqual(host, .answer("host answer"))

        let speech = speech(host: { _, _ in "host transcript" })
        let hostTranscript = try await speech.transcribe(pcm, language: "en-US", source: SpeechSource(selection: "host"), silenceMessage: "silent")
        XCTAssertEqual(hostTranscript, "host transcript")
        for setting in [nil, "off"] {
            do {
                _ = try await speech.transcribe(Data(), language: "", source: SpeechSource(selection: setting), silenceMessage: "silent")
                XCTFail("Disabled speech should fail before inspecting audio")
            } catch {
                XCTAssertEqual(error as? SpeechProviderFailure, SpeechProviderFailure("Voice transcription is off. Select a speech source in Even AI settings."))
            }
        }
    }

    func testFallbackIsRecheckedForNextRequest() async throws {
        var unavailable: ModelUnavailable? = ModelUnavailable("Model preparing")
        var generationCount = 0
        let providers = inference(availability: { unavailable }, apple: { _ in
            generationCount += 1
            return " result "
        })
        let preparing = try await providers.generate(question, demo: { "demo" })
        XCTAssertEqual(preparing, .fallback(sample: "demo", reason: "Model preparing"))
        XCTAssertEqual(generationCount, 0)
        unavailable = nil
        let available = try await providers.generate(question, demo: unexpectedDemo)
        XCTAssertEqual(available, .answer("result"))
        XCTAssertEqual(generationCount, 1)
    }

    func testModelUnavailabilityDuringGenerationFallsBack() async throws {
        let providers = inference(apple: { _ in throw ModelUnavailable("Model offline") })
        let result = try await providers.generate(question, demo: { "demo" })
        XCTAssertEqual(result, .fallback(sample: "demo", reason: "Model offline"))
    }

    func testOtherGenerationErrorsPropagate() async {
        let providers = inference(apple: { _ in throw Failure.generation })
        do {
            _ = try await providers.generate(question, demo: unexpectedDemo)
            XCTFail("Generation failure was swallowed")
        } catch {
            XCTAssertEqual(error as? Failure, .generation)
        }
    }

    func testCancellationDuringAvailabilitySkipsGenerationAndFallback() async {
        let entered = expectation(description: "Availability check started")
        var completion: CheckedContinuation<ModelUnavailable?, Never>?
        let providers = inference(availability: {
            await withCheckedContinuation {
                completion = $0
                entered.fulfill()
            }
        })
        let pending = Task { _ = try await providers.generate(question, demo: unexpectedDemo) }
        await fulfillment(of: [entered], timeout: 5)
        pending.cancel()
        completion?.resume(returning: ModelUnavailable("Model offline"))
        await assertCancelled(pending)
    }

    private func inference(
        availability: @escaping () async -> ModelUnavailable? = { nil },
        apple: @escaping InferenceProviders.Generate = { _ in throw unexpectedProvider("Apple inference") },
        host: @escaping InferenceProviders.Generate = { _ in throw unexpectedProvider("host inference") }
    ) -> InferenceProviders {
        InferenceProviders(appleAvailability: availability, apple: apple, host: host)
    }

    private func speech(
        apple: @escaping SpeechProviders.Recognize = { _, _ in throw unexpectedProvider("Apple Speech") },
        host: @escaping SpeechProviders.Recognize = { _, _ in throw unexpectedProvider("host speech") }
    ) -> SpeechProviders {
        SpeechProviders(apple: apple, host: host)
    }

    private func unexpectedDemo() -> String {
        XCTFail("Unexpected demo fallback")
        return "unexpected demo"
    }

    private func assertCancelled(_ task: Task<Void, Error>, file: StaticString = #filePath, line: UInt = #line) async {
        do {
            try await task.value
            XCTFail("Expected cancellation", file: file, line: line)
        } catch {
            XCTAssertTrue(error is CancellationError, "Received \\(error)", file: file, line: line)
        }
    }
}

private func unexpectedProvider(_ name: String) -> NSError {
    XCTFail("Unexpected call to \\(name)")
    return NSError(domain: name, code: 1)
}
