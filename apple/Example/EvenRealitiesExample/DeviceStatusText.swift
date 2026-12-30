import EvenRealities
import EvenRealitiesCore

private func known(_ value: Bool?) -> String { value.map { $0 ? "on" : "off" } ?? "unknown" }
private func supported(_ value: Bool) -> String { value ? "yes" : "no" }
private func done(_ value: Bool, _ yes: String) -> String { value ? yes : "not yet" }
private func shown(_ value: UInt64?, _ unit: String = "") -> String { value.map { "\($0)\(unit)" } ?? "unknown" }

/// The backend and what it can do, one line per row.
struct EmulatorTexts {
    let backend: String
    let firmware: String
    let bridge: String
    let devices: String
    init(_ value: EmulatorCapabilities) {
        backend = "Backend: \(value.backend)"
        firmware = "Runs device firmware: \(supported(value.executesFirmware))"
        bridge = "Bond control: \(supported(value.bondControl)) · MAC addresses: \(supported(value.macAddress))"
        devices = "G2 left microphone: \(supported(value.g2LeftMic)) · G2 firmware update: \(supported(value.g2Ota)) · R1 firmware update: \(supported(value.r1Dfu))"
    }
}

func phaseText(_ phase: LinkPhase) -> String {
    switch phase {
    case .idle: "Idle"
    case .syncingTime: "syncing time"
    case .connecting, .subscribing, .bonding, .authenticating, .configuring, .ready, .failed: String(describing: phase)
    }
}

extension SessionSnapshot {
    func link(_ role: EvenRealitiesCore.DeviceRole) -> LinkSnapshot? { links.first { $0.role == role } }
    func ready(_ role: EvenRealitiesCore.DeviceRole) -> Bool { link(role)?.phase == .ready }

    /// Each step of the glasses handshake, so a link that is stuck shows where.
    var glassesSteps: String? {
        guard let link = link(.g2Right), link.phase != .idle else { return nil }
        let open = link.phase == .syncingTime || link.phase == .ready
        return "Authentication: \(done(link.authenticated, "done")) · Command channel: \(done(open, "open")) · Time: \(done(link.timeSynced, "synced"))"
    }

    var ringSteps: String? {
        guard let link = link(.r1), link.phase != .idle else { return nil }
        let bond = switch link.bondState {
        case .bonded: "bonded"
        case .pending: "in progress"
        case .failed: "failed"
        case .skipped: "not used"
        case .unbonded: "none"
        }
        return "Pairing: \(done(link.authenticated, "done")) · Time: \(done(link.timeSynced, "synced")) · System bond: \(bond)\(link.bondDetail.map { " (\($0))" } ?? "")"
    }

    /// A finished pairing says nothing about links that dropped afterwards.
    var pairingText: String {
        let g2 = ready(.g2Right), r1 = ready(.r1)
        if offlinePairing.phase != .complete || (g2 && r1) { return offlinePairing.status }
        return "Paired. G2 \(g2 ? "ready" : "disconnected"), R1 \(r1 ? "ready" : "disconnected")."
    }
}

extension OfflinePairingPhase {
    var active: Bool { self == .scanning || self == .connecting || self == .binding }
}

/// What a found device offers, from the link that its role holds.
enum DeviceRowState: Equatable {
    case connect, reconnect, busy, connected, usedByAnother
    init(link: LinkSnapshot?, deviceId: String) {
        guard let link, link.phase != .idle else { self = .connect; return }
        let same = link.deviceId == deviceId
        if link.phase == .failed { self = same ? .reconnect : .connect }
        else if !same { self = .usedByAnother }
        else { self = link.phase == .ready ? .connected : .busy }
    }
}

func signalText(_ rssi: Int32) -> String? { rssi == 0 ? nil : "signal \(rssi) dBm" }

extension DeviceSettings {
    var summary: String {
        let base = "Brightness: \(shown(brightness)) · Silent mode: \(known(silentMode)) · Wear detection: \(known(wearDetection))"
        return pending ? "\(base) · waiting for the glasses" : base
    }
    var batteryText: String { "Battery: \(shown(battery, "%"))" }
    var firmwareText: String { "Firmware: left \(firmwareLeft ?? "unknown"), right \(firmwareRight ?? "unknown")" }
    var chargingText: String { "Charging: \(chargingStatus.map { $0 == 0 ? "no" : "yes" } ?? "unknown")" }

    var acknowledgementText: String {
        if pending { return "Settings: waiting for the glasses" }
        guard let ack = lastAck else { return "Settings: nothing confirmed yet" }
        return ack.ok ? "Settings: \(ack.label) saved" : "Settings: \(ack.label) failed (\(ack.error ?? "code \(shown(ack.receiveFlag))"))"
    }
}

func vitalsText(connected: Bool, vitals: String?) -> String {
    guard connected else { return "Ring disconnected. Previous health data is unavailable." }
    guard let vitals, !vitals.isEmpty else { return "Waiting for ring data." }
    return vitals
}

/// The time of the newest stored ring frame. Its bytes stay out of the status page.
func lastSampleText(_ history: HealthHistory?) -> String {
    guard let frame = history?.recentFrames.first else { return "Last health sample: none" }
    let beforeWire = frame.range(of: " [m").map { frame[..<$0.lowerBound] } ?? frame[...]
    return "Last health sample: \(beforeWire.lastIndex(of: " ").map { beforeWire[..<$0] } ?? beforeWire)"
}

func bluetoothText(_ status: BluetoothAccessStatus?) -> String {
    switch status {
    case nil: "Bluetooth not checked yet"
    case .checking: "Checking Bluetooth access…"
    case .ready: "Bluetooth ready"
    case .off: "Bluetooth blocked: Bluetooth is off. Turn it on in Settings."
    case .denied: "Bluetooth blocked: access is denied. Allow it in Settings."
    case .restricted: "Bluetooth blocked: this device restricts Bluetooth access."
    case .unsupported: "Bluetooth blocked: this device has no Bluetooth."
    case .resetting: "Bluetooth blocked: Bluetooth is restarting. Refresh in a moment."
    }
}
