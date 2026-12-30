import SwiftUI
import EvenRealities
import EvenRealitiesCore

/// The shortcut codes the firmware accepts, in its order.
let shortcutApps = ["None", "Even AI", "Menu", "Quick note", "Quicklist", "Notifications", "Conversation",
                    "Translate", "Teleprompter", "Navigation", "Terminal", "Note", "EvenHub"]
private let hands = ["Left hand", "Right hand"]

enum SwitchSetting: String, CaseIterable {
    case autoBrightness = "action.settings.g2-set-auto-brightness"
    case silentMode = "action.settings.g2-set-silent-mode"
    case wearDetection = "action.settings.g2-set-wear-detection"
    case headUp = "action.settings.g2-set-head-up"
    case headUpCalibration = "action.settings.g2-set-head-up-calibration"

    var title: String {
        switch self {
        case .autoBrightness: "Auto brightness"
        case .silentMode: "Silent mode"
        case .wearDetection: "Wear detection"
        case .headUp: "Head-up display"
        case .headUpCalibration: "Head-up calibration mode"
        }
    }
    var detail: String {
        switch self {
        case .autoBrightness: "Adjust to ambient light"
        case .silentMode: "Turns off notifications and vibration"
        case .wearDetection: "Turns off the display when you take the glasses off"
        case .headUp: "Shows when you look up"
        case .headUpCalibration: "Uses the current pose as the reference angle"
        }
    }
    /// Nil when the glasses have not reported this switch.
    func reported(_ settings: DeviceSettings) -> Bool? {
        switch self {
        case .autoBrightness: settings.autoBrightness
        case .silentMode: settings.silentMode
        case .wearDetection: settings.wearDetection
        case .headUp: settings.headUpSwitch
        case .headUpCalibration: settings.headUpCalibrationSwitch
        }
    }
    /// What the switch shows before anyone presses it. The firmware ships with wear detection on,
    /// so the first press has to turn it off.
    func shown(_ settings: DeviceSettings) -> Bool { reported(settings) ?? (self == .wearDetection) }
}

private func actionTag(_ action: String) -> String { action.replacingOccurrences(of: ".", with: "-") }

/// Settings whose control follows the value that the glasses reported.
struct SettingControl: View {
    static let choices: Set<String> = ["action.settings.g2-set-shortcut-glasses", "action.settings.g2-set-shortcut-ring", "action.settings.g2-set-dominant-hand"]
    static func handles(_ action: String) -> Bool { SwitchSetting(rawValue: action) != nil || choices.contains(action) }

    @ObservedObject var client: EvenRealitiesClient
    let action: String

    var body: some View {
        let settings = client.deviceSettings, ready = client.snapshot.ready(.g2Right)
        if let setting = SwitchSetting(rawValue: action) {
            VStack(alignment: .leading, spacing: 4) {
                SettingSwitch(client: client, action: action, title: setting.title, detail: setting.detail, value: setting.shown(settings), id: actionTag(action)) {
                    send(["enabled": $0])
                }
                .disabled(!ready)
                Text("On the glasses: \(setting.reported(settings).map { $0 ? "on" : "off" } ?? "unknown")")
                    .font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("reported-" + actionTag(action))
                ActionConstraint(id: action)
            }
            if setting == .headUp {
                SettingAmount(title: "Head-up angle", limit: 60, reported: settings.headUpAngle, unreported: 30, id: "settings-headup-angle") { send(["angle": $0]) }
                    .disabled(!ready)
            }
            if setting == .headUpCalibration {
                SettingAmount(title: "Calibration value", limit: 255, reported: settings.headUpCalibration, unreported: 0, id: "settings-headup-calibration") { send(["calibration": $0]) }
                    .disabled(!ready)
            }
        } else if action == "action.settings.g2-set-dominant-hand" {
            choiceRows("Dominant hand", hands, settings.dominantHand, ready, "settings-dominant-hand-", field: "hand")
        } else if action == "action.settings.g2-set-shortcut-glasses" {
            choiceRows("Right lens button", shortcutApps, settings.shortcutGlassesApp, ready, "settings-shortcut-glasses-", field: "application")
        } else if action == "action.settings.g2-set-shortcut-ring" {
            choiceRows("Ring button", shortcutApps, settings.shortcutRingApp, ready, "settings-shortcut-ring-", field: "application")
            let app = settings.shortcutRingApp
            SettingSwitch(client: client, action: action, title: "Turn off display when running shortcut",
                          detail: app == nil ? "Select a ring shortcut app first" : nil,
                          value: settings.shortcutRingDisplayOff ?? false, id: "settings-shortcut-ring-display-off") {
                if let app { send(["application": app, "displayOffEnable": $0]) }
            }
            .disabled(!ready || app == nil)
        }
    }

    private func send(_ fields: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: fields) else { return }
        client.performAction(action, payload: String(decoding: data, as: UTF8.self))
    }

    /// The control for code 1 carries the action's own identifier.
    @ViewBuilder
    private func choiceRows(_ title: String, _ options: [String], _ reported: UInt64?, _ ready: Bool, _ prefix: String, field: String) -> some View {
        VStack(alignment: .leading) {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            if reported == nil { Text("Not reported by the glasses yet.").font(.caption).foregroundStyle(.secondary) }
            else if let reported, reported >= UInt64(options.count) { Text("Current firmware code: \(reported)").font(.caption).foregroundStyle(.secondary) }
        }
        ForEach(Array(options.enumerated()), id: \.offset) { code, label in
            let selected = reported == UInt64(code)
            Button { send([field: code]) } label: {
                HStack {
                    Text(label)
                    Spacer()
                    if selected { Image(systemName: "checkmark").accessibilityHidden(true) }
                }
            }
            .disabled(!ready)
            .accessibilityAddTraits(selected ? .isSelected : [])
            .accessibilityIdentifier(code == 1 ? actionTag(action) : "\(prefix)\(code)")
        }
    }
}

/// One press sends the opposite of what is shown. The glasses' answer decides what stays.
struct SettingSwitch: View {
    @ObservedObject var client: EvenRealitiesClient
    let action: String
    let title: String
    let detail: String?
    let value: Bool
    let id: String
    let send: (Bool) -> Void
    @State private var asked: Bool?

    var body: some View {
        Toggle(isOn: Binding(get: { asked ?? value }, set: { asked = $0; send($0) })) {
            VStack(alignment: .leading) {
                Text(title)
                if let detail { Text(detail).font(.caption).foregroundStyle(.secondary) }
            }
        }
        .accessibilityIdentifier(id)
        .onChange(of: value) { _ in asked = nil }
        .onChange(of: client.snapshot.action) { progress in
            if progress.actionId == action, progress.phase == .confirmed || progress.phase == .failed { asked = nil }
        }
    }
}

private struct SettingAmount: View {
    let title: String
    let limit: Double
    let reported: UInt64?
    let unreported: Double
    let id: String
    let send: (Int) -> Void
    @State private var draft: Double?

    var body: some View {
        let value = draft ?? min(reported.map(Double.init) ?? unreported, limit)
        VStack(alignment: .leading) {
            Text("\(title): \(Int(value)) (0 to \(Int(limit)), on the glasses: \(reported.map(String.init) ?? "unknown"))")
                .accessibilityIdentifier("\(id)-value")
            Slider(value: Binding(get: { value }, set: { draft = $0 }), in: 0...limit, step: 1) { Text(title) }
                .accessibilityValue("\(Int(value))").accessibilityIdentifier("\(id)-input")
            Button("Set \(title.lowercased())") { send(Int(value)) }.accessibilityIdentifier("\(id)-apply")
        }
        .buttonStyle(.borderless)
        .onChange(of: reported) { _ in draft = nil }
    }
}

struct BrightnessSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @Binding var draft: Double?
    static func level(_ draft: Double?, _ settings: DeviceSettings) -> Double { draft ?? min(max(settings.brightness.map(Double.init) ?? 80, 2), 100) }
    var body: some View {
        let level = Self.level(draft, client.deviceSettings)
        Section("Brightness") {
            Slider(value: Binding(get: { level }, set: { draft = $0 }), in: 2...100, step: 1) { Text("Brightness") }
                .accessibilityValue("\(Int(level))%").accessibilityIdentifier("slider-action-settings-g2-set-brightness")
            LabeledContent("Level", value: "\(Int(level))%")
        }
        .onChange(of: client.deviceSettings.brightness) { _ in draft = nil }
    }
}
