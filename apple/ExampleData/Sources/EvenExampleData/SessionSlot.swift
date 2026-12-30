/// Longer than the SDK's own ten-second limit, so a slow close can still finish.
public let sessionCloseLimit: Duration = .seconds(11)

/// The next session opens after the previous one closes. A close that hangs cannot block it forever.
@MainActor
public final class SessionSlot {
    private let limit: Duration
    private var last: Task<Void, Never>?

    public init(limit: Duration = sessionCloseLimit) { self.limit = limit }

    /// Replacements run one at a time. A replacement that began always reaches `open`,
    /// because cancelling it halfway would leave the app without a session.
    public func replace(close: @escaping @MainActor () async -> Void, open: @escaping @MainActor () -> Void) async {
        let previous = last
        let limit = limit
        let current = Task { @MainActor in
            await previous?.value
            await Self.wait(for: close, limit: limit)
            open()
        }
        last = current
        await current.value
    }

    private static func wait(for close: @escaping @MainActor () async -> Void, limit: Duration) async {
        await withCheckedContinuation { continuation in
            let gate = Gate(continuation)
            let timer = Task { @MainActor in
                try? await Task.sleep(for: limit)
                gate.open()
            }
            Task { @MainActor in
                await close()
                timer.cancel()
                gate.open()
            }
        }
    }

    @MainActor
    private final class Gate {
        private var continuation: CheckedContinuation<Void, Never>?
        init(_ continuation: CheckedContinuation<Void, Never>) { self.continuation = continuation }
        func open() { continuation?.resume(); continuation = nil }
    }
}
