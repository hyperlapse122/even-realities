import Foundation
import XCTest
import EvenRealitiesCore
@testable import EvenRealitiesExample

final class FirmwareDownloadTests: XCTestCase {
    func testRejectsNonHTTPSAndImpossibleSizeBeforeNetwork() async {
        let downloader = FirmwareDownload()
        do { _ = try await downloader.fetch(source: "http://example.invalid/firmware", expectedSize: 1); XCTFail("HTTP accepted") }
        catch FirmwareDownload.Failure.invalidSource {} catch { XCTFail("Unexpected error: \(error)") }
        do { _ = try await downloader.fetch(source: "https://example.invalid/firmware", expectedSize: 0); XCTFail("Empty size accepted") }
        catch FirmwareDownload.Failure.invalidSource {} catch { XCTFail("Unexpected error: \(error)") }
    }

    func testExactLengthSucceedsAndOversizeIsRejected() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FirmwareProtocolStub.self]
        let downloader = FirmwareDownload(configuration: config)
        let url = "https://example.invalid/firmware"
        FirmwareProtocolStub.omitLength = false
        FirmwareProtocolStub.data = Data([1, 2, 3])
        let result = try await downloader.fetch(source: url, expectedSize: 3)
        XCTAssertEqual(result, Data([1, 2, 3]))
        do { _ = try await downloader.fetch(source: url, expectedSize: 2); XCTFail("Oversized body accepted") }
        catch FirmwareDownload.Failure.invalidLength {}
    }

    func testChecksStreamingLengthWhenHeaderMissing() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FirmwareProtocolStub.self]
        let downloader = FirmwareDownload(configuration: config)
        FirmwareProtocolStub.omitLength = true
        defer { FirmwareProtocolStub.omitLength = false }
        FirmwareProtocolStub.data = Data([1, 2, 3])
        do { _ = try await downloader.fetch(source: "https://example.invalid/firmware", expectedSize: 2); XCTFail("Oversized stream accepted") }
        catch FirmwareDownload.Failure.invalidLength {}
        do { _ = try await downloader.fetch(source: "https://example.invalid/firmware", expectedSize: 4); XCTFail("Truncated stream accepted") }
        catch FirmwareDownload.Failure.invalidLength {}
    }

    func testHttpStatusIsPreservedWithoutFollowingRedirect() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FirmwareProtocolStub.self]
        let downloader = FirmwareDownload(configuration: config)
        FirmwareProtocolStub.statusCode = 503
        defer { FirmwareProtocolStub.statusCode = 200 }
        do { _ = try await downloader.fetch(source: "https://example.invalid/firmware", expectedSize: 3); XCTFail("HTTP failure accepted") }
        catch FirmwareDownload.Failure.httpStatus(let status) { XCTAssertEqual(status, 503) }
    }

    func testRejectsRedirect() {
        let downloader = FirmwareDownload()
        let url = URL(string: "https://example.invalid/firmware")!
        let response = HTTPURLResponse(url: url, statusCode: 302, httpVersion: nil, headerFields: nil)!
        let session = URLSession(configuration: .ephemeral)
        let task = session.dataTask(with: url)
        var redirected: URLRequest? = URLRequest(url: url)
        downloader.urlSession(session, task: task, willPerformHTTPRedirection: response, newRequest: URLRequest(url: url)) { redirected = $0 }
        XCTAssertNil(redirected)
        session.invalidateAndCancel()
    }
}

private final class FirmwareProtocolStub: URLProtocol {
    static var data = Data()
    static var omitLength = false
    static var statusCode = 200
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let response = HTTPURLResponse(url: request.url!, statusCode: Self.statusCode, httpVersion: nil, headerFields: Self.omitLength ? nil : ["Content-Length": "\(Self.data.count)"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Self.data)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

@MainActor
final class FirmwareAcquireTests: XCTestCase {
    func testPinnedG2FixtureImportsAndReloadsVerifiedCache() async throws {
        let source = try fixture()
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let count = DownloadProbe()
        let first = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { _, _ in await count.didStart(); return try Data(contentsOf: source) })
        var firstResult: FirmwareFiles?
        first.start(role: .g2Right, version: "2.5.1.12") { firstResult = $0 }
        try await waitForCompletion(first, timeout: 30)
        XCTAssertEqual(firstResult?.version, "2.5.1.12")
        let request = try FirmwareRequest(root: directory.path, role: .g2Right, version: "2.5.1.12")
        let verified = try request.verifiedFiles()
        XCTAssertEqual(verified.version, "2.5.1.12")
        XCTAssertTrue(URL(string: verified.directoryUri)?.isFileURL == true)
        let file = try XCTUnwrap(verified.files.first(where: { $0.name == "bundle.bin" }))
        let fileURL = try XCTUnwrap(URL(string: file.uri))
        XCTAssertTrue(fileURL.isFileURL)
        XCTAssertEqual(try Data(contentsOf: fileURL), firstResult?.bundle)
        XCTAssertEqual(file.size, UInt64(firstResult?.bundle.count ?? 0))
        let second = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { _, _ in await count.didStart(); return Data() })
        var secondResult: FirmwareFiles?
        second.start(role: .g2Right, version: "2.5.1.12") { secondResult = $0 }
        try await waitForCompletion(second, timeout: 30)
        XCTAssertEqual(firstResult, secondResult)
        let starts = await count.starts
        XCTAssertEqual(starts, 1)
        XCTAssertTrue(second.status.contains("cached"))
    }

    func testConcurrentCallersShareLoaderWhenOneCancels() async throws {
        let source = try fixture()
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let gate = DownloadProbe()
        let fetch: @Sendable (String, UInt64) async throws -> Data = { _, _ in
            await gate.block()
            try Task.checkCancellation()
            return try Data(contentsOf: source)
        }
        let first = FirmwareAcquireModel(directoryProvider: { directory }, fetch: fetch)
        let second = FirmwareAcquireModel(directoryProvider: { directory }, fetch: fetch)
        var firstDelivered = false
        var secondResult: FirmwareFiles?
        first.start(role: .g2Right, version: "2.5.1.12") { _ in firstDelivered = true }
        let deadline = Date().addingTimeInterval(5)
        while await gate.starts == 0 && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
        second.start(role: .g2Right, version: "2.5.1.12") { secondResult = $0 }
        while !second.status.contains("shared") && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertTrue(second.status.contains("shared"))
        first.cancel()
        await gate.release()
        try await waitForCompletion(second, timeout: 30)
        let starts = await gate.starts
        XCTAssertEqual(starts, 1)
        XCTAssertFalse(firstDelivered)
        XCTAssertEqual(secondResult?.version, "2.5.1.12")
    }

    func testResetDoesNotLetOldAcquisitionOverwriteNewOne() async throws {
        let source = try fixture()
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let probe = ResetDownloadProbe()
        let model = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { _, _ in
            let attempt = await probe.begin()
            if attempt == 1 { await probe.waitForOld() }
            try Task.checkCancellation()
            return try Data(contentsOf: source)
        })
        var oldDelivered = false, newDelivered = false
        model.start(role: .g2Right, version: "2.5.1.12") { _ in oldDelivered = true }
        let deadline = Date().addingTimeInterval(5)
        while await probe.starts < 1 && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
        model.reset()
        model.start(role: .g2Right, version: "2.5.1.12") { _ in newDelivered = true }
        while await probe.starts < 2 && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
        await probe.releaseOld()
        try await waitForCompletion(model, timeout: 30)
        let starts = await probe.starts
        XCTAssertEqual(starts, 2)
        XCTAssertFalse(oldDelivered)
        XCTAssertTrue(newDelivered)
        XCTAssertTrue(model.status.contains("ready"))
    }

    func testLastWaiterCancellationStopsNativeIO() async throws {
        for (role, version) in [(DeviceRole.g2Right, "2.5.1.12"), (.r1, "2.5.0.0005")] {
            let directory = temporaryDirectory()
            defer { try? FileManager.default.removeItem(at: directory) }
            let probe = DownloadProbe()
            let model = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { _, _ in
                await probe.didStart()
                do { try await Task.sleep(nanoseconds: 10_000_000_000) }
                catch { await probe.didCancel(); throw error }
                return Data([1])
            })
            var delivered = false
            model.start(role: role, version: version) { _ in delivered = true }
            let deadline = Date().addingTimeInterval(5)
            while await probe.starts == 0 && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
            model.cancel()
            while !(await probe.cancelled) && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
            let cancelled = await probe.cancelled
            XCTAssertTrue(cancelled, version)
            XCTAssertFalse(delivered, version)
            XCTAssertEqual(model.status, "Firmware request cancelled.", version)
        }
    }

    /// The server accepts the request, or half of the answer, and then says nothing more.
    func testCancelEndsTheStalledDownloadOfEachDevice() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [StalledServer.self]
        let downloader = FirmwareDownload(configuration: configuration)
        for (role, version) in [(DeviceRole.g2Right, "2.5.1.12"), (.r1, "2.5.0.0005")] {
            for answers in [false, true] {
                let what = "\(version), answers: \(answers)"
                let directory = temporaryDirectory()
                defer { try? FileManager.default.removeItem(at: directory) }
                StalledServer.state.reset(answers: answers)
                let model = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { source, size in
                    StalledServer.state.expect(size)
                    return try await downloader.fetch(source: source, expectedSize: size)
                })
                model.start(role: role, version: version) { _ in XCTFail("A cancelled download was delivered: \(what)") }
                try await until("the request started: \(what)") { StalledServer.state.started }
                XCTAssertFalse(StalledServer.state.stopped, what)
                model.cancel()
                try await until("the request ended: \(what)") { StalledServer.state.stopped }
                XCTAssertFalse(model.busy, what)
                XCTAssertEqual(model.status, "Firmware request cancelled.", what)
            }
        }
    }

    func testHttpAndSizeFailuresReachSafeUserStatus() async throws {
        for (failure, expected) in [(FirmwareDownload.Failure.httpStatus(503), "HTTP 503. You can retry."),
                                    (.httpStatus(404), "HTTP 404."),
                                    (.invalidLength(larger: true), "download was too large"),
                                    (.invalidLength(larger: false), "download was too short")] {
            let directory = temporaryDirectory()
            defer { try? FileManager.default.removeItem(at: directory) }
            let model = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { _, _ in throw failure })
            model.start(role: .g2Right, version: "2.5.1.12") { _ in XCTFail("Failed download delivered") }
            try await waitForCompletion(model)
            XCTAssertTrue(model.status.contains(expected), model.status)
        }
    }

    func testOfflineMissCorruptionAndOnlineRepair() async throws {
        let source = try fixture()
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let counter = DownloadProbe()
        let fetch: @Sendable (String, UInt64) async throws -> Data = { _, _ in await counter.didStart(); return try Data(contentsOf: source) }
        let first = FirmwareAcquireModel(directoryProvider: { directory }, fetch: fetch)
        first.start(role: .g2Right, version: "2.5.1.12", offline: true) { _ in XCTFail("Offline cache miss delivered") }
        try await waitForCompletion(first)
        XCTAssertEqual(first.status, "No verified firmware is available offline.")
        var starts = await counter.starts; XCTAssertEqual(starts, 0)
        first.start(role: .g2Right, version: "2.5.1.12") { _ in }
        try await waitForCompletion(first, timeout: 30)
        let sourceDir = directory.appendingPathComponent("sources/g2", isDirectory: true)
        let entries = try FileManager.default.contentsOfDirectory(at: sourceDir, includingPropertiesForKeys: nil)
        let cacheFile = try XCTUnwrap(entries.first)
        try Data([0]).write(to: cacheFile)
        first.start(role: .g2Right, version: "2.5.1.12", offline: true) { _ in XCTFail("Corrupt offline cache delivered") }
        try await waitForCompletion(first, timeout: 30)
        XCTAssertEqual(first.status, "The offline firmware cache is invalid.")
        starts = await counter.starts; XCTAssertEqual(starts, 1)
        var repaired: FirmwareFiles?
        first.start(role: .g2Right, version: "2.5.1.12") { repaired = $0 }
        try await waitForCompletion(first, timeout: 30)
        starts = await counter.starts; XCTAssertEqual(starts, 2)
        XCTAssertEqual(repaired?.version, "2.5.1.12")
    }

    func testInvalidDownloadIsNotDeliveredOrCached() async throws {
        let directory = temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let model = FirmwareAcquireModel(directoryProvider: { directory }, fetch: { _, _ in Data([0, 1]) })
        var delivered = false
        model.start(role: .g2Right, version: "2.5.1.12") { _ in delivered = true }
        try await waitForCompletion(model)
        XCTAssertFalse(delivered)
        XCTAssertTrue(model.status.hasPrefix("Firmware request failed"))
        let request = try FirmwareRequest(root: directory.path, role: .g2Right, version: "2.5.1.12")
        XCTAssertNil(try request.readCache())
    }

    private func fixture() throws -> URL {
        let base = ProcessInfo.processInfo.environment["EVEN_FIRMWARE_CACHE"] ?? NSHomeDirectory() + "/.cache/odd-realities/firmware"
        let source = URL(fileURLWithPath: base).appendingPathComponent("g2/2.5.1.12/bundle.bin")
        guard FileManager.default.fileExists(atPath: source.path) else { throw XCTSkip("Pinned local G2 firmware fixture is unavailable") }
        return source
    }
    private func temporaryDirectory() -> URL { FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true) }
    private func until(_ what: String, _ condition: () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(10)
        while !condition() && Date() < deadline { try await Task.sleep(nanoseconds: 5_000_000) }
        XCTAssertTrue(condition(), "Timed out: \(what)")
    }
    private func waitForCompletion(_ model: FirmwareAcquireModel, timeout: TimeInterval = 2) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while model.busy && Date() < deadline { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertFalse(model.busy)
    }
}

/// Takes a request and never finishes it.
private final class StalledServer: URLProtocol {
    final class State: @unchecked Sendable {
        private let lock = NSLock()
        private var values = (answers: false, size: UInt64(0), started: false, stopped: false)
        var answers: Bool { lock.withLock { values.answers } }
        var size: UInt64 { lock.withLock { values.size } }
        var started: Bool { lock.withLock { values.started } }
        var stopped: Bool { lock.withLock { values.stopped } }
        func reset(answers: Bool) { lock.withLock { values = (answers, 0, false, false) } }
        func expect(_ size: UInt64) { lock.withLock { values.size = size } }
        func start() { lock.withLock { values.started = true } }
        func stop() { lock.withLock { values.stopped = true } }
    }
    static let state = State()
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        if Self.state.answers {
            let response = HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: ["Content-Length": "\(Self.state.size)"])!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(repeating: 1, count: 1024))
        }
        Self.state.start()
    }
    override func stopLoading() { Self.state.stop() }
}

private actor DownloadProbe {
    private(set) var starts = 0
    private(set) var cancelled = false
    private var continuation: CheckedContinuation<Void, Never>?
    func didStart() { starts += 1 }
    func didCancel() { cancelled = true }
    func block() async { starts += 1; await withCheckedContinuation { continuation = $0 } }
    func release() { continuation?.resume(); continuation = nil }
}

private actor ResetDownloadProbe {
    private(set) var starts = 0
    private var old: CheckedContinuation<Void, Never>?
    func begin() -> Int { starts += 1; return starts }
    func waitForOld() async { await withCheckedContinuation { old = $0 } }
    func releaseOld() { old?.resume(); old = nil }
}
