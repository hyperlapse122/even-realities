import Combine
import Foundation

public enum PhoneMicPermission: Equatable {
    case granted, denied, undetermined
}

public struct PhoneMicFailure: LocalizedError, Equatable {
    public enum Code: Equatable { case permissionDenied, unavailable, interrupted, alreadyRunning }
    public let code: Code
    public let message: String
    public var errorDescription: String? { message }

    public init(_ code: Code, _ message: String) {
        self.code = code
        self.message = message
    }
}

/// The operating system part of phone capture. It delivers 16 kHz mono PCM16.
@MainActor
public protocol PhoneRecorder: AnyObject {
    var unavailableReason: String? { get }
    func permission() -> PhoneMicPermission
    func requestPermission() async throws -> PhoneMicPermission
    func start(onPCM: @escaping @MainActor (Data) -> Void, onEnded: @escaping @MainActor (PhoneMicFailure) -> Void) async throws
    /// Releases the microphone. It has no effect when nothing is running.
    func stop()
}

/// Phone audio stays apart from glasses audio, and only a stopped recording can be sent.
@MainActor
public final class PhoneMicrophone: ObservableObject {
    public enum Status: Equatable { case idle, starting, running }

    @Published public private(set) var status = Status.idle
    @Published public private(set) var permission: PhoneMicPermission
    @Published public private(set) var failure: PhoneMicFailure?
    @Published public private(set) var chunks = 0
    @Published public private(set) var retainedBytes = 0
    private let recorder: PhoneRecorder
    private let limit: Int
    private var pcm = Data()
    private var run = 0
    private var stopRequested = false
    private var closed = false

    public init(recorder: PhoneRecorder, limit: Int = 16_000 * 2 * 30) {
        self.recorder = recorder
        self.limit = limit
        permission = recorder.permission()
    }

    public var unavailableReason: String? { recorder.unavailableReason }

    /// Reads the permission again after the user returns from Settings.
    public func refreshPermission() {
        permission = recorder.permission()
        if permission != .denied, failure?.code == .permissionDenied { failure = nil }
    }

    public func start() async {
        guard !closed else { return }
        if let reason = recorder.unavailableReason {
            failure = PhoneMicFailure(.unavailable, reason)
            return
        }
        guard status == .idle else {
            failure = PhoneMicFailure(.alreadyRunning, "Phone recording is already running.")
            return
        }
        status = .starting
        failure = nil
        stopRequested = false
        run += 1
        let current = run
        do {
            permission = recorder.permission()
            if permission == .undetermined { permission = try await recorder.requestPermission() }
            if !stopRequested {
                guard permission == .granted else {
                    throw PhoneMicFailure(.permissionDenied, "Microphone access is denied. Allow it in Settings.")
                }
                clear()
                try await recorder.start(
                    onPCM: { [weak self] in self?.receive($0, run: current) },
                    onEnded: { [weak self] in self?.end($0, run: current) }
                )
            }
            guard run == current, status == .starting else { return }
            if stopRequested { recorder.stop() }
            status = stopRequested ? .idle : .running
        } catch {
            guard run == current else { return }
            recorder.stop()
            status = .idle
            failure = error as? PhoneMicFailure ?? PhoneMicFailure(.unavailable, "Could not start recording: \(error.localizedDescription)")
        }
    }

    public func stop() {
        guard status != .idle else { return }
        recorder.stop()
        if status == .starting { stopRequested = true } else { status = .idle }
    }

    public func close() {
        closed = true
        stop()
    }

    public func clear() {
        pcm.removeAll()
        chunks = 0
        retainedBytes = 0
    }

    /// Nil while recording and when nothing was recorded.
    public var stoppedPCM: Data? { status == .idle && !pcm.isEmpty ? pcm : nil }

    private func receive(_ data: Data, run: Int) {
        guard run == self.run, status != .idle, !stopRequested else { return }
        guard data.count.isMultiple(of: 2) else {
            end(PhoneMicFailure(.unavailable, "The phone microphone returned incomplete samples."), run: run)
            return
        }
        pcm.append(data)
        if pcm.count > limit { pcm = Data(pcm.suffix(limit)) }
        chunks += 1
        retainedBytes = pcm.count
    }

    private func end(_ failure: PhoneMicFailure, run: Int) {
        guard run == self.run, status != .idle else { return }
        recorder.stop()
        status = .idle
        self.failure = failure
    }
}
