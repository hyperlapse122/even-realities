import SwiftUI
import EvenRealities
import EvenRealitiesCore

struct EmulatorStatusRows: View {
    let capabilities: EmulatorCapabilities
    var body: some View {
        let text = EmulatorTexts(capabilities)
        Group {
            Text(text.backend).accessibilityIdentifier("backend-value")
            Text(text.firmware).accessibilityIdentifier("executes-firmware-value")
            Text(text.bridge).accessibilityIdentifier("capabilities-value")
            Text(text.devices).accessibilityIdentifier("device-capabilities-value")
        }
        .font(.footnote).foregroundStyle(.secondary)
    }
}

/// Readings and one-tap checks for the glasses and the ring.
struct DeviceReadings: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var health: GoMoreFeatures

    var body: some View {
        let snapshot = client.snapshot, settings = client.deviceSettings
        Section("Glasses") {
            if let steps = snapshot.glassesSteps { Text(steps).font(.footnote).accessibilityIdentifier("state-g2-steps") }
            if snapshot.ready(.g2Right) {
                Text(settings.batteryText).accessibilityIdentifier("status-battery")
                Text(settings.summary).accessibilityIdentifier("state-g2-settings")
                Text(settings.firmwareText).accessibilityIdentifier("state-g2-firmware")
                Button("Set brightness to 80") { client.performAction("action.settings.g2-set-brightness", payload: #"{"level":80}"#) }
                    .accessibilityIdentifier("g2-brightness")
                Button("Switch silent mode") { flip(.silentMode) }.accessibilityIdentifier("g2-silent")
                Button("Switch wear detection") { flip(.wearDetection) }.accessibilityIdentifier("g2-wear")
            } else {
                Text("Connect the right lens to see battery, settings and firmware.")
                    .foregroundStyle(.secondary).accessibilityIdentifier("state-g2-settings")
            }
        }
        Section("Ring") {
            if let steps = snapshot.ringSteps { Text(steps).font(.footnote).accessibilityIdentifier("state-r1-steps") }
            Text(vitalsText(connected: snapshot.ready(.r1), vitals: health.presentation?.vitals)).accessibilityIdentifier("state-r1-vitals")
            if snapshot.ready(.r1) {
                Text(lastSampleText(health.presentation)).font(.footnote).accessibilityIdentifier("state-r1-last-health")
                Button("Sync ring time") { client.performAction("action.console.ring-time-sync") }.accessibilityIdentifier("r1-time-sync")
            }
        }
        .onAppear { health.present(ring: client.snapshot.link(.r1)) }
        .onChange(of: health.received) { _ in health.present(ring: client.snapshot.link(.r1)) }
    }

    private func flip(_ setting: SwitchSetting) {
        client.performAction(setting.rawValue, payload: "{\"enabled\":\(!setting.shown(client.deviceSettings))}")
    }
}

struct AboutSection: View {
    private var version: String {
        let info = Bundle.main.infoDictionary
        return "\(info?["CFBundleShortVersionString"] as? String ?? "-") (\(info?["CFBundleVersion"] as? String ?? "-"))"
    }
    var body: some View {
        Section("About") {
            LabeledContent("Version", value: version)
            Text("An independent, unofficial companion for Even Realities G2 and R1. This project is not affiliated with the manufacturer.")
            Text("Firmware is not included. The firmware emulator needs Renode and firmware that you provide.")
            Text("This build has not been tested with physical devices.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}
