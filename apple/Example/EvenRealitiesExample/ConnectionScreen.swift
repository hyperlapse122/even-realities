import SwiftUI
import EvenRealities
import EvenRealitiesCore
import UIKit

struct ConnectionScreen: View {
    @ObservedObject var model: ExampleModel
    @StateObject private var discovery = EmulatorDiscovery()
    @StateObject private var bluetooth = BluetoothSystemMonitor()
    @FocusState private var editing: Bool
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @State private var dismissedLock = false
    @State private var draft = ConnectionDraft()
    private var policy: ConnectionScreenPolicy { ConnectionScreenPolicy(locked: model.selectionLocked, dismissedLock: dismissedLock) }

    private var emulated: Bool { model.transportName == "Firmware emulator" }

    private var advertised: [String: String] {
        Dictionary(discovery.bridges.map { ($0.id, $0.url.absoluteString) }, uniquingKeysWith: { _, latest in latest })
    }

    private func openSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
    }

    var body: some View {
        List {
            if policy.showsLock {
                Section {
                    Text("Locked by the build").font(.headline).accessibilityIdentifier("connection-locked")
                    LabeledContent("Current transport", value: model.transportName).accessibilityIdentifier("connection-current")
                    if let error = model.connectionError { Text(error).foregroundStyle(.red) }
                    Text("This build fixes the connection source. Build without the connection override to choose another source.")
                        .font(.footnote).foregroundStyle(.secondary)
                    Button("Close") { dismissedLock = true }.accessibilityIdentifier("connection-close")
                }
            }
            if policy.showsDevices {
            ConnectionKindSection(model: model, client: model.client)
            Section("Bluetooth") {
                if policy.showsChoices {
                    Button("Use Bluetooth", action: model.useBluetooth).disabled(model.probing).accessibilityIdentifier("connection-use-hardware")
                }
                // The emulator's own link needs no Bluetooth or permission from iOS.
                let status = emulated ? .ready : bluetooth.status
                Text(emulated ? "Bluetooth ready. The emulator provides it." : bluetoothText(status))
                    .foregroundStyle(status == nil || status == .ready || status == .checking ? Color.secondary : .orange)
                    .accessibilityIdentifier("bluetooth-state")
                if !emulated && bluetooth.needsPermission {
                    Button(bluetooth.status == .denied ? "Allow Bluetooth in Settings" : "Allow Bluetooth access") {
                        if bluetooth.status == .denied { openSettings() } else { bluetooth.refresh() }
                    }.accessibilityIdentifier("action-devices-required-permissions")
                }
                Button("Refresh Bluetooth state") { if !emulated { bluetooth.refresh() } }
                    .accessibilityIdentifier("action-devices-refresh-system-state")
                Button("Open app settings", action: openSettings)
                if let error = model.ownershipError { Text(error).foregroundStyle(.red) }
                Text("On iOS, device identifiers are private UUIDs. System pairing is managed by iOS.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            if policy.showsChoices {
            Section("Firmware emulator") {
                TextField("WebSocket address", text: Binding(
                    get: { draft.resolve(advertised).address },
                    set: { draft.edit($0) }
                ))
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .keyboardType(.URL).accessibilityIdentifier("bridge-url").focused($editing)
                SecureField("Pairing code or token", text: $model.bridgeToken)
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                    .accessibilityIdentifier("bridge-token").focused($editing)
                Button("Use emulator") {
                    editing = false
                    let resolved = draft.resolve(advertised)
                    model.useEmulator(url: resolved.address, discovered: resolved.label != nil, advertisedName: resolved.label)
                }
                    .disabled(model.bridgeToken.isEmpty || model.probing || model.selectionLocked || !draft.canConnect(advertised))
                    .accessibilityIdentifier("use-emulator")
                if !draft.canConnect(advertised) {
                    Text("This emulator is no longer advertised. Search again or edit the address to reconnect.")
                        .font(.footnote).foregroundStyle(.orange)
                }
                Button("Find local emulators") { discovery.start() }
                ForEach(Array(discovery.bridges.enumerated()), id: \.element.id) { index, bridge in
                    Button(bridge.name) { draft.pick(id: bridge.id, url: bridge.url.absoluteString) }
                        .disabled(model.probing).accessibilityIdentifier("connection-discovered-\(index)")
                }
                if model.probing { ProgressView("Checking emulator…"); Button("Cancel check") { model.cancelProbe() } }
                if let error = discovery.error { Text(error).foregroundStyle(.red) }
                if let error = model.connectionError { Text(error).foregroundStyle(.red).accessibilityIdentifier("connection-probe-status") }
                Text("Enter the pairing code shown by the emulator. The selected connection is stored securely in iOS Keychain.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            }
            OfflinePairingSection(client: model.client, ringUpdate: model.r1FirmwareUpdate, modeled: model.transportName == "Firmware emulator")
            DeviceList(client: model.client, ringUpdate: model.r1FirmwareUpdate)
            }
        }
        .accessibilityIdentifier("screen-/more/devices")
        .actionStatus(model.client)
        .navigationTitle("Devices")
        // Access may have changed in Settings while the app was away.
        .onChange(of: scenePhase) { if $0 == .active, bluetooth.status != nil { bluetooth.refresh() } }
        .onAppear {
            if case let .emulator(address, _, label, source) = model.selectedConnectionTarget, source == .mdns {
                draft.pick(id: label, url: address)
            } else { draft.edit(model.bridgeURL) }
            if policy.showsChoices { discovery.start() }
        }
        .onDisappear {
            discovery.stop()
            if model.probing { model.cancelProbe() }
        }
    }
}

struct DeviceList: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var ringUpdate: R1FirmwareScreenModel
    var body: some View {
        Section("Nearby devices") {
            if client.snapshot.reconnectPending { Text("Reconnecting to the emulator…").foregroundStyle(.secondary) }
            HStack {
                Button("Scan") { client.startScan() }
                    .disabled(client.snapshot.scanning)
                    .accessibilityIdentifier("action-devices-start-scan")
                Button("Stop") { client.stopScan() }
                    .disabled(!client.snapshot.scanning)
                    .accessibilityIdentifier("action-devices-stop-scan")
            }
            if client.snapshot.devices.isEmpty {
                Text(client.snapshot.scanning ? "Searching for devices…" : "Scan to find G2 glasses and R1 rings.")
                    .foregroundStyle(.secondary)
            }
            ForEach(client.snapshot.devices, id: \.deviceId) { DeviceRow(client: client, device: $0, blocked: $0.role == .r1 ? ringUpdate.ringBlocked : nil) }
            if let error = client.error ?? client.snapshot.error {
                Text(error).foregroundStyle(.red).accessibilityIdentifier("connection-error")
            }
        }
    }
}

struct DeviceRow: View {
    @ObservedObject var client: EvenRealitiesClient
    let device: DiscoveredDevice
    /// Why the device cannot be used now.
    let blocked: String?

    private var connectID: String {
        switch device.role {
        case .g2Right: "action-devices-connect-g2"
        case .g2Left: "action-devices-connect-g2-left"
        case .r1: "action-devices-connect-ring"
        }
    }

    var body: some View {
        let role = DeviceRole(coreRole: device.role)
        let link = client.snapshot.link(device.role)
        let state = DeviceRowState(link: link, deviceId: device.deviceId)
        VStack(alignment: .leading, spacing: 8) {
            Text(role.title).font(.headline)
            Text([device.name, signalText(Int32(device.rssi))].compactMap { $0 }.joined(separator: " · "))
                .font(.subheadline).accessibilityIdentifier("rssi-\(device.role.tag)")
            Text(state == .usedByAnother ? "In use by another device" : phaseText(state == .connect ? .idle : link?.phase ?? .idle))
                .font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("phase-\(device.role.tag)")
            if state == .reconnect, let error = link?.error {
                Text(error).font(.caption).foregroundStyle(.red).accessibilityIdentifier("link-error-\(device.role.tag)")
            }
            Group {
                switch state {
                case .connect, .reconnect:
                    Button(state == .reconnect ? "Reconnect" : "Connect") {
                        client.stopScan()
                        if state == .reconnect { client.retry(role) }
                        else { client.connect(Device(id: device.deviceId, name: device.name, role: role, rssi: Int(device.rssi))) }
                    }
                    .accessibilityLabel("\(state == .reconnect ? "Reconnect" : "Connect") \(role.title)")
                    .accessibilityIdentifier(connectID)
                    if state == .reconnect && role == .ring {
                        Button("Retry ring authentication on this connection") { client.retryR1Pair() }
                    }
                case .busy, .connected:
                    Button("Disconnect") { client.disconnect(role) }
                        .accessibilityLabel("Disconnect \(role.title)").accessibilityIdentifier("disconnect-\(device.role.tag)")
                case .usedByAnother:
                    EmptyView()
                }
            }
            .disabled(blocked != nil)
            if let blocked {
                Text(blocked).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("ring-update-blocks-\(device.role.tag)")
            }
        }
        .buttonStyle(.borderless)
        .accessibilityElement(children: .contain)
    }
}

extension EvenRealitiesCore.DeviceRole {
    /// The name in accessibility identifiers, the same on Android.
    var tag: String {
        switch self { case .g2Right: "G2_RIGHT"; case .g2Left: "G2_LEFT"; case .r1: "R1" }
    }
}

struct ConnectionKindSection: View {
    @ObservedObject var model: ExampleModel
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        Section("Connection") {
            LabeledContent("Current transport", value: model.transportName)
                .accessibilityElement(children: .combine).accessibilityIdentifier("connection-kind")
            if let capabilities = client.emulatorCapabilities { EmulatorStatusRows(capabilities: capabilities) }
        }
    }
}

struct OfflinePairingSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var ringUpdate: R1FirmwareScreenModel
    let modeled: Bool
    var body: some View {
        Section("Offline pairing") {
            Text(client.snapshot.pairingText).accessibilityIdentifier("offline-pairing-status")
            LabeledContent("G2 ready", value: client.snapshot.offlinePairing.g2Ready ? "Yes" : "No")
            LabeledContent("R1 ready", value: client.snapshot.offlinePairing.r1Ready ? "Yes" : "No")
            if let name = client.snapshot.ringOwnership.pairedRingName { LabeledContent("Saved ring", value: name) }
            LabeledContent("Linked to glasses", value: client.snapshot.ringOwnership.linkedToGlasses ? "Yes" : "No")
            Button("Start offline pairing") { client.performAction("action.devices.start-offline-pairing", payload: modeled ? #"{"modeled":true}"# : "{}") }
                .disabled(client.snapshot.offlinePairing.phase.active || ringUpdate.ringBlocked != nil).accessibilityIdentifier("action-devices-start-offline-pairing")
            if let reason = ringUpdate.ringBlocked {
                Text(reason).font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("ring-update-blocks-pairing")
            }
            Button("Cancel pairing scan") { client.performAction("action.devices.cancel-offline-pairing") }
                .disabled(!client.snapshot.offlinePairing.phase.active).accessibilityIdentifier("action-devices-cancel-offline-pairing")
            Text("iOS manages pairing and does not expose Bluetooth MAC addresses or programmatic unpairing. Physical-device pairing remains unverified.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}
