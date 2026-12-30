import SwiftUI
import EvenRealities


struct GlassUnitsSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var draft = FormatDraft()
    @State private var language: UInt64?
    @State private var dashboard: UInt64?
    @State private var languageText = ""

    private var ready: Bool { client.snapshot.links.contains { $0.role == .g2Right && $0.phase == .ready } }
    private var settings: DeviceSettings { client.deviceSettings }
    private var observed: [String: UInt64] {
        ["unitFormat": settings.unitFormat, "distanceUnit": settings.distanceUnit, "timeFormat": settings.timeFormat,
         "dateFormat": settings.dateFormat, "temperatureUnit": settings.temperatureUnit].compactMapValues { $0 }
    }
    private let fields: [(String, String, String)] = [
        ("unitFormat", "Unit system", "unit"), ("distanceUnit", "Distance unit", "distance"),
        ("timeFormat", "Time format", "time"), ("dateFormat", "Date format", "date"),
        ("temperatureUnit", "Temperature", "temperature")
    ]
    private var complete: Bool { fields.allSatisfy { draft.current($0.0, observed: observed[$0.0]) != nil } }

    var body: some View {
        Section("Glasses units and formats") {
            choice("Glasses language", name: "language", value: language ?? settings.languageIndex) { language = $0 }
                .accessibilityIdentifier("settings-language")
            Button("Apply language") { if let language { send("action.glassapps.g2-set-language-index", ["index": language]); self.language = nil } }
                .disabled(!ready || language == nil).accessibilityIdentifier("action-settings-g2-apply-language")
            if !complete { Text("Choose a value for each format the glasses haven’t reported.").font(.footnote) }
            ForEach(fields, id: \.0) { key, title, name in
                choice(title, name: name, value: draft.current(key, observed: observed[key])) { draft.values[key] = $0 }
                    .accessibilityIdentifier("settings-\(name)")
            }
            Button("Apply units and formats") {
                if let values = draft.completeValues(fields: fields.map(\.0), observed: observed) {
                    send("action.settings.g2-set-universe", values)
                }
            }.disabled(!ready || !complete).accessibilityIdentifier("action-settings-g2-set-universe")
            choice("Dashboard auto-off", name: "dashboard", value: dashboard ?? settings.dashboardAutoClose) { dashboard = $0 }
                .accessibilityIdentifier("settings-dashboard-autoclose")
            Button("Apply dashboard auto-off") { if let dashboard { send("action.glassapps.g2-set-dashboard-auto-close", ["value": dashboard]); self.dashboard = nil } }
                .disabled(!ready || dashboard == nil).accessibilityIdentifier("action-settings-g2-set-dashboard-auto-close")
            TextField("Firmware language code (0–255)", text: $languageText).keyboardType(.numberPad)
                .accessibilityIdentifier("settings-language-input")
            Button("Set language code") { if let index = parseLanguageCode(text: languageText) { send("action.glassapps.g2-set-language-index", ["index": index]) } }
                .disabled(!ready || parseLanguageCode(text: languageText) == nil)
                .accessibilityIdentifier("action-settings-g2-set-language-index")
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("Changes are confirmed only when the glasses acknowledge them.").font(.footnote).foregroundStyle(.secondary)
        }.onChange(of: settings) { next in
            if next.lastAck?.label == "G2_UNIVERSE_TX", next.lastAck?.ok == true { draft.acknowledge(observed: observed) }
        }
    }

    @ViewBuilder private func choice(_ label: String, name: String, value: UInt64?, change: @escaping (UInt64) -> Void) -> some View {
        let options = settingOptions(name: name)
        Picker(label, selection: Binding<UInt64?>(get: { value }, set: { if let code = $0, options.contains(where: { $0.code == code }) { change(code) } })) {
            if value == nil { Text("Choose").tag(nil as UInt64?) }
            if let value, !options.contains(where: { $0.code == value }) { Text("Firmware code \(value)").tag(value as UInt64?) }
            ForEach(options, id: \.code) { option in Text(option.label).tag(option.code as UInt64?) }
        }.disabled(!ready)
    }
    private func send(_ action: String, _ payload: [String: UInt64]) {
        guard let data = try? JSONEncoder().encode(payload), let text = String(data: data, encoding: .utf8) else { return }
        client.performAction(action, payload: text)
    }
}
