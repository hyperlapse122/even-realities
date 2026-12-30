import EvenExampleData
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest

@MainActor
final class HostInferenceTests: XCTestCase {
    private var requests: [URLRequest] = []
    private var replies: [(Int, String)] = []
    private var beforeReply: () -> Void = {}

    private func host() -> HostInference {
        HostInference { request in
            self.requests.append(request)
            self.beforeReply()
            let (status, body) = self.replies.removeFirst()
            return (Data(body.utf8), HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!)
        }
    }
    private func providers() -> InferenceProviders {
        let host = host()
        return InferenceProviders(appleAvailability: { XCTFail("Host requests must not check Apple"); return nil },
                                  apple: { _ in XCTFail("Host requests must not use Apple"); return "" }, host: { try await host.generate($0) })
    }
    private func message(_ operation: () async throws -> Void) async -> String {
        do { try await operation(); XCTFail("Expected a failure"); return "" } catch { return error.localizedDescription }
    }

    func testSelectionDefaultsToAppleAndNeverContactsTheHost() async throws {
        XCTAssertEqual(try InferenceProvider(selection: nil), .apple)
        XCTAssertEqual(try InferenceProvider(selection: "host"), .host)
        XCTAssertEqual(try InferenceProvider(selection: "mock"), .mock)
        XCTAssertThrowsError(try InferenceProvider(selection: "other"))
        let providers = InferenceProviders(appleAvailability: { nil }, apple: { _ in "Apple" }, host: { [host = host()] in try await host.generate($0) })
        for provider in [InferenceProvider.apple, .mock] {
            _ = try await providers.generate(.answer("hello"), provider: provider, demo: { "demo" })
        }
        XCTAssertTrue(requests.isEmpty)
    }

    func testSpeechSendsTheOriginalBytesAndLanguage() async throws {
        replies = [(200, #"{"text":"  hello  "}"#)]
        let text = try await host().transcribe(Data([0, 255, 128, 127]), language: "en")
        XCTAssertEqual(text, "hello")
        let request = try XCTUnwrap(requests.first)
        XCTAssertEqual(request.url?.absoluteString, "http://127.0.0.1:17865/transcribe")
        XCTAssertEqual(request.httpMethod, "POST")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? [String: String]
        XCTAssertEqual(body, ["pcm": "AP+Afw==", "language": "en"])
    }

    func testBusyBridgeAndEmptyAnswerAreErrorsWithoutAMock() async {
        replies = [(503, ""), (200, #"{"text":"  "}"#)]
        let providers = providers()
        for expected in ["503", "no text"] {
            let error = await message {
                _ = try await providers.generate(.answer("hello"), provider: .host, demo: { XCTFail("Unexpected mock"); return "" })
            }
            XCTAssertTrue(error.contains(expected), error)
        }
    }

    func testAMissingBridgeIsNamedInTheError() async {
        let host = HostInference { _ in throw URLError(.cannotConnectToHost) }
        let error = await message { _ = try await host.generate(.answer("hello")) }
        XCTAssertEqual(error, "Could not reach the local inference bridge on port 17865.")
    }

    func testOnlyAnUnavailableModelUsesTheLabeledMockAndTheNextTurnRetries() async throws {
        replies = [(503, #"{"code":"ERR_MODEL_UNAVAILABLE"}"#), (200, #"{"text":"Apple answer"}"#), (503, #"{"text":null}"#)]
        let providers = providers()
        var mocks = 0
        func ask() async throws -> InferenceResult {
            try await providers.generate(.answer("hello"), provider: .host, demo: { mocks += 1; return "demo answer" })
        }
        let first = try await ask()
        XCTAssertEqual(first, .fallback(sample: "demo answer", reason: "The Mac Apple Intelligence model is unavailable."))
        let second = try await ask()
        XCTAssertEqual(second, .answer("Apple answer"))
        let third = await message { _ = try await ask() }
        XCTAssertTrue(third.contains("503"), third)
        XCTAssertEqual(mocks, 1)
        XCTAssertEqual(requests.count, 3)
    }

    func testCancellationWinsOverAnUnavailableModel() async {
        replies = [(503, #"{"code":"ERR_MODEL_UNAVAILABLE"}"#)]
        let providers = providers()
        var task: Task<InferenceResult, Error>?
        beforeReply = { task?.cancel() }
        task = Task { try await providers.generate(.answer("hello"), provider: .host, demo: { XCTFail("Unexpected mock"); return "" }) }
        do { _ = try await task!.value; XCTFail("Expected cancellation") } catch { XCTAssertTrue(error is CancellationError, "\(error)") }
        XCTAssertEqual(requests.count, 1)
    }

    func testRequestsForEveryOperation() {
        XCTAssertEqual(InferenceRequest.answer("question"), InferenceRequest(text: "question", instruction: "Answer the user's question concisely."))
        XCTAssertEqual(InferenceRequest.translate("text", to: "ja").text, "Target language: ja\nText: text")
        XCTAssertTrue(InferenceRequest.translate("text", to: "ja").instruction.contains("Return only the translation"))
        XCTAssertEqual(InferenceRequest.summarize(["one", "two"]).text, "one\ntwo")
        XCTAssertTrue(InferenceRequest.summarize([]).instruction.contains("Return only the summary"))
    }
}
