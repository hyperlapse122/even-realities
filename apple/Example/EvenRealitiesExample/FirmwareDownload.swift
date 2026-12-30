import Foundation

/// Reads only the exact, pinned HTTPS object. Redirects and oversized streams
/// are rejected before the shared firmware importer sees the bytes.
final class FirmwareDownload: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    enum Failure: LocalizedError {
        case invalidSource, invalidResponse
        case httpStatus(UInt16)
        case invalidLength(larger: Bool)
        var errorDescription: String? {
            switch self {
            case .invalidSource: "The firmware source must use HTTPS."
            case .invalidResponse: "The firmware server response was not accepted."
            case .httpStatus(let status): "The firmware server returned HTTP \(status)."
            case .invalidLength: "The firmware download has an unexpected size."
            }
        }
    }

    private let configuration: URLSessionConfiguration

    init(configuration: URLSessionConfiguration = .ephemeral) { self.configuration = configuration }

    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }

    func fetch(source: String, expectedSize: UInt64) async throws -> Data {
        guard let url = URL(string: source), url.scheme?.lowercased() == "https", url.host != nil,
              expectedSize > 0, expectedSize <= UInt64(Int.max) else { throw Failure.invalidSource }
        let session = URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(from: url)
        guard let http = response as? HTTPURLResponse, http.url == url else { throw Failure.invalidResponse }
        guard http.statusCode == 200 else {
            guard let status = UInt16(exactly: http.statusCode) else { throw Failure.invalidResponse }
            throw Failure.httpStatus(status)
        }
        if response.expectedContentLength >= 0 && UInt64(response.expectedContentLength) != expectedSize {
            throw Failure.invalidLength(larger: UInt64(response.expectedContentLength) > expectedSize)
        }
        var data = Data(); data.reserveCapacity(Int(expectedSize))
        for try await byte in bytes {
            try Task.checkCancellation()
            guard data.count < Int(expectedSize) else { throw Failure.invalidLength(larger: true) }
            data.append(byte)
        }
        guard data.count == Int(expectedSize) else { throw Failure.invalidLength(larger: false) }
        return data
    }
}

import Combine
import EvenRealitiesCore

/// The SDK verifies cached and downloaded bytes before exposing an update file.
@MainActor
final class FirmwareAcquireModel: ObservableObject {
    @Published private(set) var busy = false
    @Published private(set) var status = ""
    private var task: Task<Void, Never>?
    private var acquisition: FirmwareAcquisition?
    private var offlineRequest: FirmwareRequest?
    private var generation: UInt64 = 0
    private let directoryProvider: () throws -> URL
    private let fetch: @Sendable (String, UInt64) async throws -> Data

    init(directoryProvider: @escaping () throws -> URL = {
        #if DEBUG
        let environment = ProcessInfo.processInfo.environment
        if environment["EVEN_UI_TEST"] == "1", let path = environment["EVEN_UI_FIRMWARE_CACHE"], !path.isEmpty {
            return URL(fileURLWithPath: path, isDirectory: true)
        }
        #endif
        let base = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        return base.appendingPathComponent("Firmware", isDirectory: true)
    }, fetch: @escaping @Sendable (String, UInt64) async throws -> Data = { try await FirmwareDownload().fetch(source: $0, expectedSize: $1) }) {
        self.directoryProvider = directoryProvider; self.fetch = fetch
    }

    func start(role: DeviceRole, version: String, offline: Bool = false, completion: @escaping (FirmwareFiles) -> Void) {
        guard !busy else { return }
        generation &+= 1
        let current = generation
        busy = true; status = "Checking cache or downloading pinned firmware…"
        task = Task {
            do {
                let directory = try directoryProvider()
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.complete])
                let request = try FirmwareRequest(root: directory.path, role: role, version: version)
                if offline {
                    offlineRequest = request
                    let files = try await Task.detached { try request.readOffline() }.value
                    try Task.checkCancellation()
                    guard generation == current else { return }
                    completion(files)
                    status = "Verified cached firmware is ready. Starting an update still requires confirmation."
                    busy = false; task = nil; offlineRequest = nil
                    return
                }
                let acquisition = request.beginAcquisition()
                self.acquisition = acquisition
                if let loader = acquisition.takeLoader() {
                    Self.startLoader(loader, source: request.sourceUrl(), size: request.sourceSize(), fetch: fetch)
                } else { status = "Waiting for a shared firmware request…" }
                let result = try await withTaskCancellationHandler {
                    try await acquisition.awaitResult()
                } onCancel: { acquisition.cancel() }
                try Task.checkCancellation()
                guard generation == current else { return }
                completion(result.files)
                status = "Verified \(result.fromCache ? "cached" : "downloaded") firmware is ready. Starting an update still requires confirmation."
            } catch is CancellationError {
                if generation == current { status = "Firmware request cancelled." }
            } catch {
                if generation == current { status = Self.userMessage(error) }
            }
            if generation == current { busy = false; task = nil; acquisition = nil; offlineRequest = nil }
        }
    }

    /// A loader belongs to the shared cache job, not to the first view.
    private nonisolated static func startLoader(_ loader: FirmwareLoader, source: String, size: UInt64,
        fetch: @escaping @Sendable (String, UInt64) async throws -> Data) {
        Task.detached {
            let io = Task.detached {
                guard !loader.checkCache() else { return }
                do {
                    let data = try await fetch(source, size)
                    try Task.checkCancellation()
                    loader.provide(data: data)
                } catch FirmwareDownload.Failure.httpStatus(let status) {
                    loader.reportHttpStatus(status: status)
                } catch FirmwareDownload.Failure.invalidLength(let larger) {
                    loader.reportSizeMismatch(larger: larger)
                } catch {
                    let timedOut = (error as? URLError)?.code == .timedOut
                    loader.fail(timedOut: timedOut)
                }
            }
            if await loader.awaitStop() { io.cancel() }
            _ = await io.result
        }
    }

    private static func userMessage(_ error: Error) -> String {
        guard let failure = error as? FirmwareRequestError else { return "Firmware request failed." }
        switch failure {
        case .HttpStatus(let status, let retryable): return "Firmware request failed: HTTP \(status)." + (retryable ? " You can retry." : "")
        case .SourceSizeMismatch(let larger, _): return "Firmware request failed: download was too \(larger ? "large" : "short")."
        case .OfflineMiss: return "No verified firmware is available offline."
        case .OfflineInvalid: return "The offline firmware cache is invalid."
        case .Timeout: return "Firmware request timed out. You can retry."
        case .Cancelled: return "Firmware request cancelled."
        default: return "Firmware request failed."
        }
    }

    func reset() {
        if busy { cancel() }
        status = ""
    }

    func cancel() {
        guard busy else { return }
        acquisition?.cancel(); offlineRequest?.cancel(); task?.cancel()
        generation &+= 1
        task = nil; acquisition = nil; offlineRequest = nil; busy = false; status = "Firmware request cancelled."
    }
}
