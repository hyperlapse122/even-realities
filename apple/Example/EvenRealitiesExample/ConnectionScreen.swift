import SwiftUI
import EvenRealities
import UIKit

struct ConnectionScreen: View {
    @ObservedObject var model: ExampleModel
    @StateObject private var discovery = EmulatorDiscovery()
    @StateObject private var bluetooth = BluetoothSystemMonitor()
    @FocusState private var editing: Bool
    @State private var dismissedLock = false
    @State private var draft = ConnectionDraft()
    private var policy: ConnectionScreenPolicy { ConnectionScreenPolicy(locked: model.selectionLocked, dismissedLock: dismissedLock) }

    private var advertised: [String: String] {
        Dictionary(discovery.bridges.map { ($0.id, $0.url.absoluteString) }, uniquingKeysWith: { _, latest in latest })
    }

    var body: some View {
        List {
            if policy.showsLock {
                Section {
                    Text("Locked by the build").font(.headline)
                    LabeledContent("Current transport", value: model.transportName).accessibilityIdentifier("connection-current")
                    if let error = model.connectionError { Text(error).foregroundStyle(.red) }
                    Text("This build fixes the connection source. Build without the connection override to choose another source.")
                        .font(.footnote).foregroundStyle(.secondary)
                    Button("Close") { dismissedLock = true }.accessibilityIdentifier("connection-close")
                }.accessibilityIdentifier("connection-locked")
            }
            if policy.showsDevices {
            Section("Connection") {
                LabeledContent("Current transport", value: model.transportName)
                if policy.showsChoices { Button("Use Bluetooth", action: model.useBluetooth).disabled(model.probing) }
                Button("Allow Bluetooth access") { bluetooth.refresh() }
                    .accessibilityIdentifier("action-devices-required-permissions")
                Button("Refresh Bluetooth state") { bluetooth.refresh() }
                    .accessibilityIdentifier("action-devices-refresh-system-state")
                if let status = bluetooth.status { Text(status.explanation).foregroundStyle(status == .ready ? Color.secondary : Color.orange) }
                if let settings = URL(string: UIApplication.openSettingsURLString) { Link("Open app settings", destination: settings) }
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
                ForEach(discovery.bridges) { bridge in
                    Button(bridge.name) { draft.pick(id: bridge.id, url: bridge.url.absoluteString) }
                        .disabled(model.probing)
                }
                if model.probing { ProgressView("Checking emulator…"); Button("Cancel check") { model.cancelProbe() } }
                if let error = discovery.error { Text(error).foregroundStyle(.red) }
                if let error = model.connectionError { Text(error).foregroundStyle(.red) }
                Text("Enter the pairing code shown by the emulator. The selected connection is stored securely in iOS Keychain.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            }
            OfflinePairingSection(client: model.client, modeled: model.transportName == "Firmware emulator")
            DeviceList(client: model.client)
            }
        }
        .navigationTitle("Devices")
        .scrollDismissesKeyboard(.interactively)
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
            ForEach(client.snapshot.devices, id: \.deviceId) { discovered in
                let role = DeviceRole(coreRole: discovered.role)
                let link = client.snapshot.links.first { $0.role == discovered.role }
                VStack(alignment: .leading, spacing: 8) {
                    Text(role.title).font(.headline)
                    Text(discovered.name).font(.subheadline)
                    Text(link.map { String(describing: $0.phase) } ?? "Idle")
                        .font(.caption).foregroundStyle(.secondary)
                    if let link, link.phase != .idle && link.phase != .failed {
                        Button("Disconnect") { client.disconnect(role) }
                    } else {
                        Button(link?.phase == .failed ? "Retry" : "Connect") {
                            client.stopScan()
                            if link?.phase == .failed { client.retry(role) }
                            else { client.connect(Device(id: discovered.deviceId, name: discovered.name, role: role, rssi: Int(discovered.rssi))) }
                        }
                        .accessibilityIdentifier(role == .ring ? "action-devices-connect-ring" : role == .right ? "action-devices-connect-g2" : "action-devices-connect-g2-left")
                        if role == .ring && link?.phase == .failed {
                            Button("Retry ring authentication on this connection") { client.retryR1Pair() }
                        }
                    }
                }
                .accessibilityElement(children: .contain)
            }
            if let error = client.error ?? client.snapshot.error {
                Text(error).foregroundStyle(.red).accessibilityIdentifier("connection-error")
            }
        }
    }
}

struct OfflinePairingSection: View {
    @ObservedObject var client: EvenRealitiesClient
    let modeled: Bool
    var body: some View {
        Section("Offline pairing") {
            LabeledContent("Status", value: client.snapshot.offlinePairing.status)
            LabeledContent("G2 ready", value: client.snapshot.offlinePairing.g2Ready ? "Yes" : "No")
            LabeledContent("R1 ready", value: client.snapshot.offlinePairing.r1Ready ? "Yes" : "No")
            if let name = client.snapshot.ringOwnership.pairedRingName { LabeledContent("Saved ring", value: name) }
            LabeledContent("Linked to glasses", value: client.snapshot.ringOwnership.linkedToGlasses ? "Yes" : "No")
            Button("Start offline pairing") { client.performAction("action.devices.start-offline-pairing", payload: modeled ? #"{"modeled":true}"# : "{}") }
            Button("Cancel pairing scan") { client.performAction("action.devices.cancel-offline-pairing") }
            Text("iOS manages pairing and does not expose Bluetooth MAC addresses or programmatic unpairing. Physical-device pairing remains unverified.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}
