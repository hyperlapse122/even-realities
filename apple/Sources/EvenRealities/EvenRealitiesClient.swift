import Foundation
import Combine
@_exported import EvenRealitiesCore

/// Owns a Rust session and applies its transport effects on the main actor.
@MainActor
public final class EvenRealitiesClient: ObservableObject {
    @Published public private(set) var snapshot: SessionSnapshot
    @Published public private(set) var error: String?
    @Published public private(set) var events: [ProtocolEvent] = []
    @Published public private(set) var diagnostics: [SessionDiagnostic] = []
    /// Current discovered service and characteristic UUIDs for each connected role.
    @Published public private(set) var discoveredGatt: [DeviceRole: [String: [String]]] = [:]
    private var observedDiagnostics: [SessionDiagnostic] = []
    public var onProtocolEvent: ((ProtocolEvent) -> Void)?
    private let session: CompanionSession
    private let transport: any DeviceTransport
    private var connections: [DeviceRole: (connection: GattConnection, generation: UInt64)] = [:]
    private var pumping = false
    private var modeledCapabilityReported: Bool?
    private var needsPump = false
    private var pumpWaiters: [CheckedContinuation<Void, Never>] = []
    private var clockTask: Task<Void, Never>?
    private var clockGeneration: UInt64 = 0
    private var g2InstallEpoch: UInt64 = 0
    private var verifyingG2Installation = false
    private var g2VerificationPeers: [DeviceRole: String] = [:]
    private var timeline: SessionTimeline
    // Fixed, payload-free lifecycle markers for tests and failure diagnosis.
    private(set) var clockFallbackReason: String?
    private(set) var lifecycleMarkers: [String] = []
    var isUsingDeviceClock: Bool { timeline.usesDeviceClock }

    private func markLifecycle(_ event: String) {
        lifecycleMarkers.append("\(Self.uptimeMs()):\(event)")
        if lifecycleMarkers.count > 64 { lifecycleMarkers.removeFirst() }
    }

    public init(transport: any DeviceTransport) {
        self.transport = transport
        timeline = SessionTimeline(epoch: Int64(Date().timeIntervalSince1970 * 1000), uptime: Self.uptimeMs(), virtual: transport is any DeviceClockTransport)
        session = CompanionSession()
        try? session.setBondSupported(supported: false)
        if transport is BluetoothTransport {
            try? session.setModeledRingBindingSupported(supported: false)
            modeledCapabilityReported = false
        }
        snapshot = session.snapshot()
        transport.onEvent = { [weak self] event in self?.handle(event) }
        startClock()
    }

    public func startScan() {
        execute { try session.startScan() }
    }

    public func stopScan() {
        execute { try session.stopScan() }
    }

    public func connect(_ device: Device) {
        execute {
            try updateClock()
            try session.connect(role: device.role.coreRole, deviceId: device.id)
        }
    }

    public func disconnect(_ role: DeviceRole) {
        execute { try session.disconnect(role: role.coreRole) }
    }

    /// Releases a role and waits until its transport disconnect effect has completed.
    public func releaseForFirmware(_ role: DeviceRole) async throws {
        try session.disconnect(role: role.coreRole)
        error = nil
        snapshot = session.snapshot()
        schedulePump()
        if pumping { await withCheckedContinuation { pumpWaiters.append($0) } }
        if let error { throw TransportError.bridge(code: "RELEASE_FAILED", message: error) }
        guard !connections.keys.contains(role) else { throw TransportError.connectionClosed }
    }

    public func retry(_ role: DeviceRole) {
        execute { try updateClock(); try session.retry(role: role.coreRole) }
    }

    /// Retries R1 pairing on an existing subscribed connection of the same generation.
    public func retryR1Pair() {
        execute {
            guard let entry = connections[.ring] else { throw TransportError.connectionClosed }
            try updateClock()
            try session.retryR1Pair(generation: entry.generation)
        }
    }

    public func restoreRingOwnership(_ ownership: RingOwnership) throws {
        try session.restoreRingOwnership(ownership: ownership)
        snapshot = session.snapshot()
    }

    public func sendRaw(role: DeviceRole, characteristic: String, data: Data, withResponse: Bool = false) {
        execute { try session.sendRaw(role: role.coreRole, characteristic: characteristic, data: data, withResponse: withResponse) }
    }

    public func sendEvenAiAsk(sessionID: UInt32, text: String) {
        execute { try session.sendEvenAiAsk(sessionId: sessionID, text: text) }
    }

    public func clearEvents() {
        execute {
            try session.performAction(actionId: "action.console.clear-logs", payloadJson: "{}")
            events.removeAll()
            diagnostics.removeAll()
            observedDiagnostics = session.sessionDiagnostics().map(Self.sanitizedDiagnostic)
        }
    }

    /// Enqueues G2 settings changes in order; other actions retain their immediate SDK behavior.
    /// A queued change is not an acknowledgement. Observe deviceSettings for completion.
    public func performAction(_ action: String, payload: String = "{}") {
        execute {
            try updateClock()
            try session.enqueueAction(actionId: action, payloadJson: payload)
            if action == "action.glassapps.clear-ota-state" || action == "action.firmware.cancel" { g2InstallEpoch &+= 1; g2VerificationPeers.removeAll() }
        }
    }

    /// Waits for the individual firmware acknowledgement of a G2 setting.
    /// Cancellation discards a queued request; an already sent write cannot be recalled.
    public func applySetting(_ action: String, payload: String = "{}") async throws -> SettingAcknowledgement {
        try Task.checkCancellation()
        try updateClock()
        let ticket = try session.submitSetting(actionId: action, payloadJson: payload)
        snapshot = session.snapshot()
        schedulePump()
        defer { snapshot = session.snapshot(); schedulePump() }
        return try await awaitSettingTicket(ticket)
    }

    /// Restores or reports native notification-capture state to the shared session.
    public func notificationHostEvent(operation: String, payload: String) throws -> String {
        let response = try session.notificationHostEvent(operation: operation, payloadJson: payload)
        snapshot = session.snapshot()
        schedulePump()
        return response
    }

    /// Returns the shared Even AI state as JSON.
    public func evenAiSnapshot() -> String { session.evenAiSnapshot() }

    /// Takes one completed PCM capture, if present.
    public func takeEvenAiCapture() -> Data? { session.takeEvenAiCapture() }

    /// Current shared conversation state.
    public func conversateSnapshot() -> ConversateSnapshot { session.conversateSnapshot() }

    /// Enables the shared, generation-scoped R1 health setup workflow.
    public func setGomoreAutoSetupEnabled(_ enabled: Bool) {
        execute { try session.setGomoreAutoSetupEnabled(enabled: enabled) }
    }

    public var gomoreSetup: GoMoreSetupSnapshot { session.gomoreSetup() }

    /// Submits a user-provided key. Persist it only after the returned attempt is confirmed.
    public func submitGomoreSetupKey(_ key: String) throws -> UInt64 {
        try updateClock()
        let attempt = try session.submitGomoreSetupKey(key: key)
        snapshot = session.snapshot()
        schedulePump()
        return attempt
    }

    public func notificationSnapshotJSON() -> String { session.notificationSnapshotJson() }
    public var deviceSettings: DeviceSettings { session.deviceSettings() }
    /// Last acknowledged EvenHub image operation and its bounded status events.
    public var hubImageReport: HubImageReport { session.hubImageReport() }


    /// Cancels the active G2 installation and clears its recorded status.
    public func clearFirmwareState() {
        execute { try session.performAction(actionId: "action.glassapps.clear-ota-state", payloadJson: "{}"); g2InstallEpoch &+= 1; g2VerificationPeers.removeAll() }
    }

    /// Starts a pinned G2 transfer. The caller supplies the firmware bytes.
    public func startG2FirmwareUpdate(role: DeviceRole, version: String, bundle: Data) {
        execute {
            try updateClock()
            try session.startG2FirmwareUpdate(role: role.coreRole, version: version, bundle: bundle)
            g2InstallEpoch &+= 1
            captureG2VerificationPeers()
        }
    }

    /// Installs through a fresh firmware-profile link after releasing the session link.
    public func startG2FirmwareInstall(role: DeviceRole, deviceId: String, version: String, bundle: Data) {
        execute {
            try updateClock()
            try session.startG2FirmwareInstall(role: role.coreRole, deviceId: deviceId, version: version, bundle: bundle)
            g2InstallEpoch &+= 1
            captureG2VerificationPeers()
        }
    }

    public func sendG2(role: DeviceRole, service: UInt8, payload: Data, syncBoth: Bool = false) {
        execute { try session.sendG2(role: role.coreRole, service: service, payload: payload, syncBoth: syncBoth) }
    }

    public func sendR1(module: UInt8, command: UInt8, subcommand: UInt8, payload: Data, status: UInt8 = 0) {
        execute { try session.sendR1(module: module, command: command, subcommand: subcommand, payload: payload, status: status) }
    }

    private func captureG2VerificationPeers() {
        g2VerificationPeers = Dictionary(uniqueKeysWithValues: snapshot.links.compactMap { link in
            guard link.role != .r1, link.phase == .ready, !link.deviceId.isEmpty else { return nil }
            return (DeviceRole(coreRole: link.role), link.deviceId)
        })
    }

    /// Reconnects the same lenses after a completed dedicated install and waits for
    /// the SDK's fresh, correlated firmware version readback.
    public func reconnectG2AndVerifyInstallation(timeout: TimeInterval = 240) async throws {
        guard snapshot.g2OtaPhase == "Complete", snapshot.g2Installation != nil else {
            throw TransportError.bridge(code: "FIRMWARE_NOT_COMPLETE", message: "The firmware transfer has not completed.")
        }
        if snapshot.g2Installation?.status == .confirmed { return }
        guard !verifyingG2Installation else { throw TransportError.operationInProgress }
        verifyingG2Installation = true
        defer { verifyingG2Installation = false }
        let expectedEpoch = g2InstallEpoch
        await waitForTransportIdle()
        func checkCurrentInstall() throws {
            try Task.checkCancellation()
            guard g2InstallEpoch == expectedEpoch, snapshot.g2OtaPhase == "Complete", snapshot.g2Installation != nil else {
                throw TransportError.bridge(code: "FIRMWARE_VERIFY_CANCELLED", message: "Firmware verification was cancelled.")
            }
        }
        try checkCurrentInstall()
        let deadline = ProcessInfo.processInfo.systemUptime + max(timeout, 0)
        // The left target must be ready before the right settings report can verify a left-lens update.
        for role in [DeviceRole.left, .right] {
            try checkCurrentInstall()
            guard let peer = g2VerificationPeers[role] else {
                if role == .left { continue }
                throw TransportError.bridge(code: "FIRMWARE_PEER_UNAVAILABLE", message: "The original right lens is unavailable for version verification.")
            }
            guard let link = snapshot.links.first(where: { $0.role == role.coreRole }),
                  link.deviceId == peer,
                  let found = snapshot.devices.first(where: { $0.role == role.coreRole && $0.deviceId == peer }) else {
                throw TransportError.bridge(code: "FIRMWARE_PEER_CHANGED", message: "The selected lens changed before version verification.")
            }
            if role == .right && link.phase == .ready {
                // A retry must obtain a new settings report, not reuse an earlier readback.
                disconnect(role)
                await waitForTransportIdle()
                try checkCurrentInstall()
            }
            if !snapshot.links.contains(where: { $0.role == role.coreRole && $0.phase == .ready }) {
                connect(Device(id: found.deviceId, name: found.name, role: role, rssi: Int(found.rssi)))
                if let error { throw TransportError.bridge(code: "FIRMWARE_RECONNECT_FAILED", message: error) }
            }
            while ProcessInfo.processInfo.systemUptime < deadline {
                try checkCurrentInstall()
                guard let current = snapshot.links.first(where: { $0.role == role.coreRole }) else { break }
                if current.phase == .ready { break }
                if current.phase == .failed { throw TransportError.bridge(code: "FIRMWARE_RECONNECT_FAILED", message: current.error ?? "Could not reconnect the original lens.") }
                try await Task.sleep(nanoseconds: 100_000_000)
            }
            guard snapshot.links.contains(where: { $0.role == role.coreRole && $0.phase == .ready }) else {
                throw TransportError.bridge(code: "FIRMWARE_RECONNECT_TIMEOUT", message: "Timed out reconnecting the original lens.")
            }
        }
        while ProcessInfo.processInfo.systemUptime < deadline {
            try checkCurrentInstall()
            switch snapshot.g2Installation?.status {
            case .confirmed: return
            case .mismatch: throw TransportError.bridge(code: "FIRMWARE_VERSION_MISMATCH", message: "The installed version does not match the requested version.")
            case .unavailable: throw TransportError.bridge(code: "FIRMWARE_VERSION_UNAVAILABLE", message: "The glasses did not report an installed version.")
            case .accepted, .none: break
            }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        throw TransportError.bridge(code: "FIRMWARE_VERIFY_TIMEOUT", message: "The installed version could not be confirmed.")
    }

    public func close() async {
        stopClock()
        session.shutdown()
        for (_, entry) in connections { try? await transport.disconnect(entry.connection) }
        connections.removeAll()
        discoveredGatt.removeAll()
        await transport.close()
        transport.onEvent = nil
        snapshot = session.snapshot()
    }

    private func updateClock() throws {
        let now = Date()
        let offsets = Self.clockOffsets(at: now, timeZone: .current)
        try session.setClockWithSleepOffset(unixSec: Int64(now.timeIntervalSince1970), offsetMinutes: offsets.current, sleepOffsetMinutes: offsets.sleep)
    }

    static func clockOffsets(at date: Date, timeZone: TimeZone) -> (current: Int32, sleep: Int32) {
        (Int32(timeZone.secondsFromGMT(for: date) / 60),
         Int32(timeZone.secondsFromGMT(for: date.addingTimeInterval(-8 * 60 * 60)) / 60))
    }

    private static func uptimeMs() -> Int64 { Int64(clamping: DispatchTime.now().uptimeNanoseconds / 1_000_000) }

    private func stopClock() {
        clockGeneration &+= 1
        clockTask?.cancel()
        clockTask = nil
    }

    private func startClock() {
        guard clockTask == nil else { return }
        clockGeneration &+= 1
        let generation = clockGeneration
        clockTask = Task { [weak self] in
            defer { if let self, self.clockGeneration == generation { self.clockTask = nil } }
            while !Task.isCancelled {
                guard let self else { return }
                do {
                    let now: Int64
                    if self.timeline.usesDeviceClock, let clock = self.transport as? any DeviceClockTransport {
                        do {
                            let deviceTime = try await clock.waitForDeviceTime(untilMs: self.timeline.deviceTime + 250)
                            now = self.timeline.timestamp(deviceMs: deviceTime, uptime: Self.uptimeMs())
                        } catch TransportError.bridge(let code, _) where code == "UNKNOWN_COMMAND" {
                            self.clockFallbackReason = "unsupported"
                            self.markLifecycle("clock_unsupported")
                            self.timeline.useWallClock(uptime: Self.uptimeMs())
                            now = self.timeline.timestamp(deviceMs: nil, uptime: Self.uptimeMs())
                        } catch {
                            guard !Task.isCancelled else { return }
                            self.error = safeTransportFailure(error).message
                            self.clockFallbackReason = "transport_error"
                            self.markLifecycle("clock_transport_error")
                            self.timeline.useWallClock(uptime: Self.uptimeMs())
                            now = self.timeline.timestamp(deviceMs: nil, uptime: Self.uptimeMs())
                        }
                    } else {
                        try await Task.sleep(nanoseconds: 250_000_000)
                        now = self.timeline.timestamp(deviceMs: nil, uptime: Self.uptimeMs())
                    }
                    guard !Task.isCancelled else { return }
                    try self.session.tick(nowMs: now)
                    let updated = self.session.snapshot()
                    if updated.g2OtaPhase == "Failed" && self.snapshot.g2OtaPhase != "Failed" { self.markLifecycle("ota_failed") }
                    self.snapshot = updated
                    self.schedulePump()
                } catch {
                    if !Task.isCancelled { self.error = error.localizedDescription }
                    return
                }
            }
        }
    }

    private func execute(_ action: () throws -> Void) {
        do { try action(); error = nil }
        catch { self.error = error.localizedDescription }
        snapshot = session.snapshot()
        schedulePump()
    }

    private func schedulePump() {
        if pumping { needsPump = true; return }
        pumping = true
        Task { await pump() }
    }

    // Lets integration tests establish that queued transport writes completed;
    // this does not claim the firmware acknowledged the operation.
    func waitForTransportIdle() async {
        if pumping { await withCheckedContinuation { pumpWaiters.append($0) } }
    }

    private func pump() async {
        repeat {
            needsPump = false
            let effects = session.drainEffects()
            for effect in effects { await apply(effect) }
            snapshot = session.snapshot()
            updateDiagnostics()
            let incoming = session.drainEvents()
            if !incoming.isEmpty {
                incoming.forEach { onProtocolEvent?($0) }
                events.append(contentsOf: incoming)
                if events.count > 500 { events.removeFirst(events.count - 500) }
            }
            if !effects.isEmpty { needsPump = true }
        } while needsPump
        pumping = false
        let waiters = pumpWaiters
        pumpWaiters.removeAll()
        waiters.forEach { $0.resume() }
    }

    private static func sanitizedDiagnostic(_ entry: SessionDiagnostic) -> SessionDiagnostic {
        SessionDiagnostic(label: entry.label, role: entry.role, generation: entry.generation,
                          hex: "[redacted]", byteCount: entry.byteCount, fragmentCount: entry.fragmentCount)
    }

    private func updateDiagnostics() {
        let current = session.sessionDiagnostics().map(Self.sanitizedDiagnostic)
        let maxOverlap = min(observedDiagnostics.count, current.count)
        let overlap = (0...maxOverlap).reversed().first { count in
            Array(observedDiagnostics.suffix(count)) == Array(current.prefix(count))
        } ?? 0
        if overlap < current.count {
            diagnostics.append(contentsOf: current.dropFirst(overlap))
            if diagnostics.count > 128 { diagnostics.removeFirst(diagnostics.count - 128) }
        }
        observedDiagnostics = current
    }

    private func reportVerifiedModeledCapability() throws {
        guard let emulator = transport as? EmulatorTransport, emulator.verifiedFirmwareMetadata else { return }
        let supported = emulator.capabilities.modeledRingBinding
        guard modeledCapabilityReported != supported else { return }
        try session.setModeledRingBindingSupported(supported: supported)
        modeledCapabilityReported = supported
    }

    private func apply(_ effect: TransportEffect) async {
        let role = effect.role.map(DeviceRole.init(coreRole:))
        do {
            switch effect.kind {
            case .startScan:
                try await transport.startScan()
            case .stopScan:
                try await transport.stopScan()
            case .connect:
                guard let role else { throw TransportError.invalidResponse }
                let device = Device(id: effect.deviceId, name: role.title, role: role)
                let connection: GattConnection
                if effect.firmwareProfile {
                    guard let discovery = transport as? any GattDiscoveryTransport else { throw TransportError.deviceUnavailable }
                    connection = try await discovery.connectFirmware(device)
                } else {
                    connection = try await transport.connect(device)
                }
                connections[role] = (connection, effect.generation)
                if let inventory = transport as? any GattInventoryTransport {
                    discoveredGatt[role] = try? inventory.characteristicInventory(connection)
                } else { discoveredGatt.removeValue(forKey: role) }
                try reportVerifiedModeledCapability()
                if clockTask == nil { startClock() }
                try session.reportConnected(role: role.coreRole, generation: effect.generation, mtu: UInt16(clamping: connection.mtu))
                if role != .ring {
                    let capability: (supported: Bool, batch: Bool)
                    if let emulator = transport as? EmulatorTransport {
                        capability = try emulator.otaCapability(connection)
                    } else if let bluetooth = transport as? BluetoothTransport {
                        let prefix = "00002760-08c2-11e1-9073-0e8ac72e"
                        let pairs = [("0001", "1001"), ("0002", "1001"), ("5401", "5450"), ("5402", "5450")]
                        capability = (try pairs.allSatisfy { try bluetooth.hasCharacteristic(connection, characteristic: prefix + $0.0, service: prefix + $0.1) }, false)
                    } else { capability = (false, false) }
                    try session.reportG2OtaCapability(role: role.coreRole, generation: effect.generation, supported: capability.supported, batch: capability.batch)
                }
            case .disconnect:
                guard let role, let entry = connections[role], entry.generation == effect.generation else {
                    if effect.firmwareProfile { throw TransportError.connectionClosed }
                    break
                }
                connections.removeValue(forKey: role)
                discoveredGatt.removeValue(forKey: role)
                try await transport.disconnect(entry.connection)
                if effect.firmwareProfile { try session.reportG2FirmwareRelease(effectId: effect.effectId, error: nil) }
            case .subscribe:
                guard let role, let entry = connections[role], entry.generation == effect.generation else { throw TransportError.connectionClosed }
                try await transport.subscribe(entry.connection, characteristic: effect.characteristic, enabled: true)
                try session.reportSubscribed(role: role.coreRole, generation: effect.generation, error: nil)
            case .write:
                guard let role, let entry = connections[role], entry.generation == effect.generation else { throw TransportError.connectionClosed }
                if effect.otaBlock {
                    guard let emulator = transport as? EmulatorTransport, effect.characteristic.lowercased() == "00002760-08c2-11e1-9073-0e8ac72e0001", !effect.withResponse else { throw TransportError.invalidResponse }
                    try await emulator.writeOtaBlock(entry.connection, data: effect.data)
                } else {
                    try await transport.write(entry.connection, characteristic: effect.characteristic, data: effect.data, withResponse: effect.withResponse)
                }
                try session.reportEffectResult(effectId: effect.effectId, generation: effect.generation, error: nil)
            case .bond:
                guard let role else { throw TransportError.invalidResponse }
                try session.reportBonded(role: role.coreRole, generation: effect.generation, error: "iOS manages Bluetooth pairing and does not expose bond controls.")
            case .unbond:
                guard let role else { throw TransportError.invalidResponse }
                try session.reportUnbonded(role: role.coreRole, generation: effect.generation, error: "Remove the pairing in iOS Bluetooth settings.")
            }
        } catch {
            let failure = safeTransportFailure(error)
            self.error = failure.message
            if effect.kind == .write { markLifecycle("write_failed") }
            if effect.kind == .startScan { try? session.reportScanFailed(detail: failure.code) }
            if effect.kind == .disconnect && effect.firmwareProfile {
                try? session.reportG2FirmwareRelease(effectId: effect.effectId, error: failure.code)
            }
            if let role {
                switch effect.kind {
                case .connect:
                    if let entry = connections[role], entry.generation == effect.generation {
                        connections.removeValue(forKey: role)
                        discoveredGatt.removeValue(forKey: role)
                        try? await transport.disconnect(entry.connection)
                    }
                    try? session.reportDisconnected(role: role.coreRole, generation: effect.generation, error: failure.code)
                case .subscribe:
                    try? session.reportSubscribed(role: role.coreRole, generation: effect.generation, error: failure.code)
                case .write:
                    try? session.reportEffectResult(effectId: effect.effectId, generation: effect.generation, error: failure.code)
                default: break
                }
            }
        }
    }

    private func handle(_ event: TransportEvent) {
        do {
            switch event {
            case .device(let device):
                try reportVerifiedModeledCapability()
                try session.reportDiscovered(role: device.role.coreRole, deviceId: device.id, name: device.name, rssi: Int32(clamping: device.rssi ?? 0))
                if let address = device.address {
                    try session.reportDeviceAddress(role: device.role.coreRole, deviceId: device.id, address: address)
                }
            case .notification(let id, let characteristic, let value, let deviceTime):
                guard let (role, entry) = connections.first(where: { $0.value.connection.id == id }) else { return }
                let now = timeline.notificationTimestamp(deviceMs: deviceTime, uptime: Self.uptimeMs())
                try session.receiveNotification(role: role.coreRole, generation: entry.generation, characteristic: characteristic, data: value, nowMs: now)
            case .disconnected(let id, let reason, let retryable):
                markLifecycle("transport_disconnected")
                guard let (role, entry) = connections.first(where: { $0.value.connection.id == id }) else { return }
                connections.removeValue(forKey: role)
                discoveredGatt.removeValue(forKey: role)
                try session.reportTransportLost(role: role.coreRole, generation: entry.generation, detail: safeTransportDisconnect(reason), retryable: retryable)
            }
        } catch { self.error = error.localizedDescription }
        snapshot = session.snapshot()
        schedulePump()
    }
}

public extension DeviceRole {
    var coreRole: EvenRealitiesCore.DeviceRole {
        switch self {
        case .right: .g2Right
        case .left: .g2Left
        case .ring: .r1
        }
    }

    init(coreRole: EvenRealitiesCore.DeviceRole) {
        switch coreRole {
        case .g2Right: self = .right
        case .g2Left: self = .left
        case .r1: self = .ring
        }
    }
}

/// Cancellation is forwarded to Rust even while the async result is pending.
func awaitSettingTicket(_ ticket: any SettingTicketProtocol) async throws -> SettingAcknowledgement {
    let acknowledgement = try await withTaskCancellationHandler {
        try await ticket.awaitResult()
    } onCancel: {
        ticket.cancel()
    }
    try Task.checkCancellation()
    return acknowledgement
}
