import CoreBluetooth
import Foundation
import EvenRealitiesCore

/// Runs the Rust R1 DFU state machines on a dedicated transport. Supply firmware
/// bytes obtained under the project's firmware policy; construction validates them
/// before disconnecting the active SDK session.
@MainActor
public final class R1FirmwareUpdater {
    public struct Status {
        public let entry: R1DfuEntryProgress?
        public let transfer: R1DfuProgress?
        public let message: String?
        public let entryEvents: [R1DfuEntryEvent]
        public let transferEvents: [R1DfuEvent]
        public let notices: [R1DfuNotice]
    }

    public var onStatus: ((Status) -> Void)?
    private let transport: any GattDiscoveryTransport
    private let releaseSession: () async throws -> Void
    private let resolveBootloader: (String) async throws -> String
    private let makeTransfer: (String, Data, Data) throws -> any R1FirmwareTransferProtocol
    private var entry: R1DfuEntry?
    private var transfer: (any R1FirmwareTransferProtocol)?
    private var connection: GattConnection?
    private var activeGeneration: UInt64 = 0
    private var changed: CheckedContinuation<Void, Never>?
    private var changePending = false
    private var busy = false
    private var lost = false
    private var deviceClockTask: Task<Void, Never>?

    public init(transport: any GattDiscoveryTransport,
                releaseSession: @escaping () async throws -> Void,
                resolveBootloader: @escaping (String) async throws -> String = { $0 }) {
        self.transport = transport
        self.releaseSession = releaseSession
        self.resolveBootloader = resolveBootloader
        self.makeTransfer = { try R1FirmwareTransfer(version: $0, initPacket: $1, application: $2) }
    }

    init(transport: any GattDiscoveryTransport, releaseSession: @escaping () async throws -> Void,
         makeTransfer: @escaping (String, Data, Data) throws -> any R1FirmwareTransferProtocol) {
        self.transport = transport; self.releaseSession = releaseSession
        self.resolveBootloader = { $0 }; self.makeTransfer = makeTransfer
    }

    /// When using the firmware bridge, use `emulated: true` for its shorter
    /// documented transition delays. This method does not reconnect the SDK session.
    public func update(peer: String, version: String, initPacket: Data, application: Data,
                       emulated: Bool = false) async throws {
        guard !busy else { throw TransportError.operationInProgress }
        guard !peer.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw TransportError.deviceUnavailable }
        let transfer = try makeTransfer(version, initPacket, application)
        let now = Self.now()
        let entry = try emulated
            ? R1DfuEntry.withTiming(peer: peer, nowMs: now, disconnectTimeoutMs: 300, buttonlessDelayMs: 0, probeDelayMs: 0)
            : R1DfuEntry(peer: peer, nowMs: now)
        busy = true; self.entry = entry; self.transfer = transfer; lost = false
        transport.onEvent = { [weak self] event in self?.receive(event) }
        if emulated, let clock = transport as? any DeviceClockTransport {
            deviceClockTask = Task { [weak self] in
                var target: Int64 = 250
                do {
                    while !Task.isCancelled {
                        let now = try await clock.waitForDeviceTime(untilMs: target)
                        target = now + 250
                    }
                } catch {
                    guard !Task.isCancelled, let self else { return }
                    self.lost = true; self.signal()
                }
            }
        }
        do {
            try await runEntry(entry)
            try await runTransfer(transfer)
            await cleanup()
        } catch {
            try? entry.cancel(); try? transfer.cancel()
            publish(error is CancellationError ? nil : error.localizedDescription)
            await cleanup()
            throw error
        }
    }

    /// Cancels an active operation and releases the dedicated transport.
    public func cancel() async {
        guard busy else { return }
        try? entry?.cancel(); try? transfer?.cancel()
        signal()
        await transport.close()
    }

    private static func now() -> UInt64 { DispatchTime.now().uptimeNanoseconds / 1_000_000 }

    private static func pairingFailure(_ error: Error) -> TransportError? {
        let code: String
        if let att = error as? CBATTError,
           [.insufficientAuthentication, .insufficientEncryption, .insufficientEncryptionKeySize].contains(att.code) {
            code = "ble_auth_required"
        } else if case TransportError.bridge(let transportCode, _) = error,
                  ["r1_bond_required", "ble_auth_required"].contains(transportCode) {
            code = transportCode
        } else {
            return nil
        }
        return .bridge(code: code, message: "\(error.localizedDescription) Pair R1 in Bluetooth settings, then try the firmware update again.")
    }

    private func publish(_ message: String? = nil) {
        let entryEvents = (try? entry?.drainEvents()) ?? []
        let transferEvents = (try? transfer?.drainEvents()) ?? []
        let notices = (try? transfer?.drainNotices()) ?? []
        onStatus?(Status(entry: try? entry?.progress(), transfer: try? transfer?.progress(), message: message,
                         entryEvents: entryEvents, transferEvents: transferEvents, notices: notices))
    }
    private func signal() {
        if let changed { self.changed = nil; changed.resume() } else { changePending = true }
    }
    private func wait(until deadline: UInt64) async throws {
        try Task.checkCancellation()
        if changePending { changePending = false; return }
        let timer = Task { @MainActor [weak self] in
            let now = Self.now()
            if deadline > now { try? await Task.sleep(nanoseconds: (deadline - now) * 1_000_000) }
            guard !Task.isCancelled else { return }; self?.signal()
        }
        defer { timer.cancel() }
        await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in changed = continuation }
        } onCancel: { Task { @MainActor [weak self] in self?.signal() } }
        try Task.checkCancellation()
    }

    private func beforeDeadline<T: Sendable>(_ deadline: UInt64, operation: @escaping @MainActor () async throws -> T) async throws -> T {
        let currentTransport = transport
        return try await withTaskCancellationHandler {
            try await withThrowingTaskGroup(of: T.self) { group in
                group.addTask { @MainActor in try await operation() }
                group.addTask { @MainActor [transport] in
                    let now = Self.now()
                    if deadline > now { try await Task.sleep(nanoseconds: (deadline - now) * 1_000_000) }
                    try Task.checkCancellation()
                    await transport.close()
                    throw TransportError.bridge(code: "TIMEOUT", message: "The R1 firmware operation timed out.")
                }
                defer { group.cancelAll() }
                guard let result = try await group.next() else { throw CancellationError() }
                return result
            }
        } onCancel: {
            Task { @MainActor in await currentTransport.close() }
        }
    }

    private func receive(_ event: TransportEvent) {
        switch event {
        case .disconnected(let id, _, _):
            guard connection?.id == id else { return }
            connection = nil; lost = true
            _ = try? entry?.disconnected(generation: activeGeneration, nowMs: Self.now())
            signal()
        case .notification(let id, let characteristic, let data, _):
            guard connection?.id == id else { return }
            guard characteristic.lowercased() == "8ec90001-f315-4f60-9fb8-838830daea50" else { return }
            if (try? entry?.progress().phase) == .ready {
                _ = try? transfer?.notification(bytes: data, nowMs: Self.now())
                signal()
            }
        case .device: break
        }
    }

    private func runEntry(_ entry: R1DfuEntry) async throws {
        while true {
            try Task.checkCancellation()
            let pending = try entry.effect(nowMs: Self.now())
            let progress = try entry.progress()
            publish()
            switch progress.phase {
            case .ready: return
            case .failed: throw TransportError.bridge(code: "DFU_ENTRY", message: progress.error ?? "R1 DFU entry failed")
            case .cancelled: throw CancellationError()
            case .running: break
            }
            guard let effect = pending else { throw TransportError.invalidResponse }
            if Self.now() < effect.readyAtMs { try await wait(until: effect.readyAtMs); continue }
            if effect.kind == .awaitDisconnect { try await wait(until: effect.deadlineMs); continue }
            activeGeneration = effect.generation
            var outcome: R1DfuEntryOutcome = .succeeded
            var resolved: String?
            var detail: String?
            var pairingError: TransportError?
            do {
                try await beforeDeadline(effect.deadlineMs) { [self] in
                switch effect.kind {
                case .disconnectSession: try await releaseSession()
                case .connectButtonless, .connectBootloader:
                    let peer = effect.kind == .connectBootloader ? try await resolveBootloader(effect.peer) : effect.peer
                    let current = try await transport.connectFirmware(Device(id: peer, name: "R1", role: .ring))
                    connection = current; lost = false; resolved = peer
                    guard current.role == .ring else { throw TransportError.deviceUnavailable }
                    guard let characteristic = effect.characteristic else { throw TransportError.invalidResponse }
                    if try !transport.hasCharacteristic(current, characteristic: characteristic) {
                        if effect.kind == .connectButtonless { outcome = .characteristicMissing }
                        else { throw TransportError.characteristicUnavailable(characteristic) }
                    }
                    if effect.kind == .connectBootloader {
                        let packet = "8ec90002-f315-4f60-9fb8-838830daea50"
                        guard try transport.hasCharacteristic(current, characteristic: packet) else {
                            throw TransportError.characteristicUnavailable(packet)
                        }
                    }
                case .subscribeButtonless, .subscribeBootloader:
                    guard let connection, let characteristic = effect.characteristic else { throw TransportError.connectionClosed }
                    try await transport.subscribe(connection, characteristic: characteristic, enabled: true)
                case .enterButtonless:
                    guard let connection, let characteristic = effect.characteristic else { throw TransportError.connectionClosed }
                    try await transport.write(connection, characteristic: characteristic, data: effect.data, withResponse: effect.withResponse)
                case .disconnectButtonless:
                    if let connection { try await transport.disconnect(connection); self.connection = nil }
                case .verifyMtu:
                    guard let connection, connection.mtu >= Int(effect.minimumMtu) else { throw TransportError.invalidResponse }
                case .awaitDisconnect: break
                }
                }
            } catch {
                if error is CancellationError { throw error }
                pairingError = Self.pairingFailure(error)
                outcome = .failed; detail = (pairingError as Error? ?? error).localizedDescription
            }
            let accepted = try entry.complete(ticket: effect.ticket, generation: effect.generation, outcome: outcome,
                                              resolvedPeer: resolved, error: detail, nowMs: Self.now())
            if accepted, let pairingError { throw pairingError }
        }
    }

    private func runTransfer(_ transfer: any R1FirmwareTransferProtocol) async throws {
        while true {
            try Task.checkCancellation()
            let progress = try transfer.progress(); publish()
            switch progress.phase {
            case .complete: return
            case .cancelled: throw CancellationError()
            case .failed: throw TransportError.bridge(code: "DFU_TRANSFER", message: progress.error ?? "R1 transfer failed")
            default: break
            }
            if lost { throw TransportError.connectionClosed }
            if let write = try transfer.nextWrite(nowMs: Self.now()) {
                guard let connection else { throw TransportError.connectionClosed }
                do {
                    let isExecute = write.characteristic.lowercased() == "8ec90001-f315-4f60-9fb8-838830daea50" && write.data == Data([0x04])
                    try await beforeDeadline(Self.now() + (isExecute ? 120_000 : 30_000)) {
                        try await self.transport.write(connection, characteristic: write.characteristic, data: write.data, withResponse: write.withResponse)
                    }
                    _ = try transfer.writeCompleted(ticket: write.ticket, error: nil, nowMs: Self.now())
                } catch {
                    let failure = Self.pairingFailure(error) as Error? ?? error
                    _ = try? transfer.writeCompleted(ticket: write.ticket, error: failure.localizedDescription, nowMs: Self.now())
                    throw failure
                }
            } else {
                let state = try transfer.progress()
                let deadline = state.deadlineMs ?? max(Self.now() + 1, state.readyAtMs)
                try await wait(until: deadline)
            }
        }
    }

    private func cleanup() async {
        transport.onEvent = nil
        if let connection { try? await transport.disconnect(connection) }
        connection = nil
        await transport.close()
        deviceClockTask?.cancel(); deviceClockTask = nil
        entry = nil; transfer = nil; busy = false
    }
}
