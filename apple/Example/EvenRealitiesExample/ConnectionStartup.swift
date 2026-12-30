import Foundation
import EvenRealities

/// Do not initialize a platform adapter until the shared startup policy chooses it.
@MainActor
func startupTransport(selection: ConnectionSelection,
                      hardware: @MainActor () -> any DeviceTransport,
                      pending: @MainActor () -> any DeviceTransport = { PendingConnectionTransport() }) -> any DeviceTransport {
    switch selection.target {
    case .hardware: return hardware()
    case .emulator, .invalid: return pending()
    }
}

@MainActor
private final class PendingConnectionTransport: DeviceTransport {
    var onEvent: ((TransportEvent) -> Void)?
    private var unavailable: TransportError { .bridge(code: "TRANSPORT_UNAVAILABLE", message: "No connection is available.") }
    func startScan() async throws { throw unavailable }
    func stopScan() async throws { throw unavailable }
    func connect(_ device: Device) async throws -> GattConnection { throw unavailable }
    func disconnect(_ connection: GattConnection) async throws { throw unavailable }
    func subscribe(_ connection: GattConnection, characteristic: String, enabled: Bool) async throws { throw unavailable }
    func read(_ connection: GattConnection, characteristic: String) async throws -> Data { throw unavailable }
    func write(_ connection: GattConnection, characteristic: String, data: Data, withResponse: Bool) async throws { throw unavailable }
    func close() async {}
}

/// Selects the active client and owns the lifetime of a connection check.
@MainActor
final class ConnectionCoordinator {
    private(set) var client: EvenRealitiesClient
    private(set) var target: ConnectionTarget
    private(set) var probing = false
    private(set) var error: String?
    let locked: Bool
    var onSelection: ((EvenRealitiesClient, ConnectionTarget) -> Void)?
    var onStatus: ((Bool, String?) -> Void)?

    private let hardware: @MainActor () -> any DeviceTransport
    private let emulator: @MainActor (URL, String) throws -> any DeviceTransport
    private let verify: @MainActor (String, String) async throws -> Void
    private let save: @MainActor (String) throws -> Void
    private let clear: @MainActor () throws -> Void
    private let configureClient: @MainActor (EvenRealitiesClient) -> Void
    private var probeTask: Task<Void, Never>?

    init(selection: ConnectionSelection, restoreError: String? = nil,
         hardware: @escaping @MainActor () -> any DeviceTransport,
         emulator: @escaping @MainActor (URL, String) throws -> any DeviceTransport = { try EmulatorTransport(url: $0, token: $1) },
         verify: @escaping @MainActor (String, String) async throws -> Void = { try await BridgeProbe.verify(url: $0, token: $1) },
         save: @escaping @MainActor (String) throws -> Void,
         clear: @escaping @MainActor () throws -> Void,
         configureClient: @escaping @MainActor (EvenRealitiesClient) -> Void = { _ in }) {
        self.hardware = hardware
        self.emulator = emulator
        self.verify = verify
        self.save = save
        self.clear = clear
        self.configureClient = configureClient
        locked = selection.locked
        target = selection.target
        if case let .invalid(message) = selection.target { error = message }
        else { error = restoreError }
        client = EvenRealitiesClient(transport: startupTransport(selection: selection, hardware: hardware))
        configureClient(client)
    }

    deinit { probeTask?.cancel() }

    @discardableResult
    func connectInitialEmulator() -> Task<Void, Never>? {
        guard case .emulator = target else { return nil }
        return connect(target, savedValue: nil)
    }

    @discardableResult
    func chooseHardware() -> Task<Void, Never>? {
        guard !locked, !probing else { return nil }
        let warning: String?
        do {
            try clear()
            warning = nil
        } catch {
            warning = "Bluetooth selected, but the saved connection could not be cleared: \(error.localizedDescription)"
        }
        let old = replace(with: hardware(), target: .hardware)
        publish(probing: false, error: warning)
        return Task { await old.close() }
    }

    @discardableResult
    func chooseEmulator(address: String, code: String, persist: Bool = true, discovered: Bool = false, advertisedName: String? = nil) -> Task<Void, Never>? {
        guard !locked else { return nil }
        guard let normalized = parseBridgeAddress(input: address) ?? (discovered ? address : nil),
              let url = URL(string: normalized) else {
            publish(probing: probing, error: "Enter a valid WebSocket address.")
            return nil
        }
        let token = parsePairingCode(input: code) ?? code
        let target = ConnectionTarget.emulator(url: url.absoluteString, token: token,
                                               label: discovered ? (advertisedName ?? "Discovered emulator") : "Manual emulator",
                                               source: discovered ? .mdns : .manual)
        guard let encoded = encodeUserTarget(target: target) else {
            publish(probing: probing, error: "Enter a valid bridge address and pairing code.")
            return nil
        }
        return connect(target, savedValue: persist ? encoded : nil)
    }

    func cancelProbe() {
        probeTask?.cancel()
        probeTask = nil
        publish(probing: false, error: error)
    }

    private func connect(_ target: ConnectionTarget, savedValue: String?) -> Task<Void, Never>? {
        guard case let .emulator(address, token, _, _) = target, let url = URL(string: address) else { return nil }
        probeTask?.cancel()
        publish(probing: true, error: nil)
        let verify = self.verify
        let task = Task { [weak self] in
            do {
                try Task.checkCancellation()
                try await verify(address, token)
                try Task.checkCancellation()
                guard let self else { return }
                let transport = try self.emulator(url, token)
                var warning: String?
                if let savedValue {
                    do { try self.save(savedValue) }
                    catch { warning = "Connected for this session only: \(error.localizedDescription)" }
                }
                let old = self.replace(with: transport, target: target)
                self.probeTask = nil
                self.publish(probing: false, error: warning)
                await old.close()
            } catch {
                guard !Task.isCancelled, let self else { return }
                self.probeTask = nil
                self.publish(probing: false, error: error.localizedDescription)
            }
        }
        probeTask = task
        return task
    }

    private func replace(with transport: any DeviceTransport, target: ConnectionTarget) -> EvenRealitiesClient {
        let old = client
        let next = EvenRealitiesClient(transport: transport)
        configureClient(next)
        client = next
        self.target = target
        onSelection?(client, target)
        return old
    }

    private func publish(probing: Bool, error: String?) {
        self.probing = probing
        self.error = error
        onStatus?(probing, error)
    }
}
