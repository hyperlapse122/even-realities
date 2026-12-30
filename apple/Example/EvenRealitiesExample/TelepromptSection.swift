import SwiftUI
import EvenRealities
import EvenExampleData

struct TelepromptSection: View {
    @ObservedObject var store: LocalFeatureStore
    @ObservedObject var client: EvenRealitiesClient
    @SwiftUI.AppStorage("telepromptDraft") private var draft = ""
    @SwiftUI.AppStorage("telepromptTitle") private var title = ""
    @SwiftUI.AppStorage("telepromptHasCustom") private var hasCustom = false

    private var scripts: [TelepromptScript] {
        var result: [TelepromptScript] = []
        if hasCustom || !draft.isEmpty { result.append(.custom(title: title, body: draft)) }
        result += store.notes.map { TelepromptScript(id: "n\($0.id.uuidString)", title: $0.title, body: $0.body) }
        if result.isEmpty { result.append(TelepromptScript(id: "demo", title: "Demo teleprompt", body: "Hello. This is the EvenRealities teleprompt demo.\nThis text appears on the glasses screen.\nPlease read it slowly.")) }
        return result
    }

    var body: some View {
        Section("Teleprompt script") {
            if let page = client.snapshot.telepromptPage { LabeledContent("SDK current page", value: "\(page + 1)") }
            TextField("Title", text: $title)
            TextEditor(text: $draft).frame(minHeight: 150).accessibilityLabel("Teleprompt script").accessibilityIdentifier("teleprompt-body")
            Button("Save custom script") { hasCustom = true }
            if hasCustom || !draft.isEmpty {
                Button("Remove custom script", role: .destructive) { hasCustom = false; title = ""; draft = "" }
            }
            ForEach(scripts) { script in
                NavigationLink("Preview \(script.title)") {
                    List(Array(script.pages.enumerated()), id: \.offset) { index, page in
                        Section("Page \(index + 1)") { Text(page.text).textSelection(.enabled) }
                    }
                    .navigationTitle(script.title)
                }
                Button("Present \(script.title) on glasses") { present(script) }
                    .disabled(script.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("action-glassapps-g2-teleprompt-present" + (script.id == scripts.first?.id ? "" : "-\(script.id)"))
            }
            Button("Send script list to glasses") { sendList() }
                .accessibilityIdentifier("action-glassapps-g2-teleprompt-request-file-list")
            // Starting always sends a script. The glasses have no separate start command.
            Button("Start") { if let script = scripts.first { present(script) } }
                .disabled(scripts.first.map { $0.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? true)
                .accessibilityIdentifier("action-glassapps-g2-teleprompt-control")
            ForEach([("Pause", 2), ("Resume", 3), ("Stop", 4)], id: \.1) { label, command in
                Button(label) { client.performAction("action.glassapps.g2-teleprompt-control", payload: "{\"command\":\(command)}") }
                    .accessibilityIdentifier("action-glassapps-g2-teleprompt-control-\(command)")
            }
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("Custom text and notes are saved on this phone. Present queues the selected script and its first page. The script list is sent on request or with the separate button. Check the device and console for the result.")
                .font(.footnote).foregroundStyle(.secondary)
        }

    }

    private func sendList() {
        let files = scripts.map { ["fileId": $0.id, "filename": $0.title] }
        guard let data = try? JSONSerialization.data(withJSONObject: ["files": files]), let json = String(data: data, encoding: .utf8) else { return }
        client.performAction("action.glassapps.g2-teleprompt-request-file-list", payload: json)
    }

    private func present(_ script: TelepromptScript) {
        let payload: [String: Any] = ["fileId": script.id, "title": script.title, "text": script.body,
                                      "files": scripts.map { ["fileId": $0.id, "filename": $0.title, "text": $0.body] }]
        guard let data = try? JSONSerialization.data(withJSONObject: payload), let json = String(data: data, encoding: .utf8) else { return }
        client.performAction("action.glassapps.g2-teleprompt-present", payload: json)
    }
}

