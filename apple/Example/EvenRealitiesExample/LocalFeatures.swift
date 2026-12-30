import Foundation
import SwiftUI
import EvenRealities
import EvenExampleData

struct NotesEditor: View {
    @ObservedObject var store: LocalFeatureStore
    @ObservedObject var client: EvenRealitiesClient
    @State private var title = ""
    @State private var bodyText = ""

    var body: some View {
        Section("Notes on this phone") {
            TextField("Title", text: $title)
            TextField("Note", text: $bodyText, axis: .vertical).lineLimit(2...6).accessibilityIdentifier("note-body")
            Button("Add note") {
                let before = store.notes.count
                store.addNote(title: title, body: bodyText)
                if store.notes.count != before { title = ""; bodyText = "" }
            }
            .accessibilityIdentifier("action-tools-mock-add-note")
            ForEach(store.notes) { note in
                NoteRow(note: note, store: store, client: client)
            }
            if let error = store.error { Text(error).foregroundStyle(.red) }
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("Notes are saved on this phone. Showing a note sends it to the glasses.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct QuicklistEditor: View {
    @ObservedObject var store: LocalFeatureStore
    @ObservedObject var client: EvenRealitiesClient
    var syncOnChanges = false
    @State private var text = ""

    var body: some View {
        Section("Quicklist on this phone") {
            TextField("New item", text: $text).accessibilityIdentifier("quicklist-draft")
            Button("Add item") {
                let before = store.items.count
                store.addItem(text)
                if store.items.count != before {
                    text = ""
                    if syncOnChanges, ready, let added = store.items.last { sendItems([added], action: "action.glassapps.g2-quicklist-add") }
                }
            }
            .accessibilityIdentifier(syncOnChanges ? "action-glassapps-g2-quicklist-add" : "action-tools-mock-add-quick-item")
            ForEach(store.items) { item in
                QuickItemRow(item: item, store: store, syncOnChanges: syncOnChanges, afterToggle: {
                    if syncOnChanges, ready, store.error == nil, let index = store.items.firstIndex(where: { $0.id == item.id }) {
                        sendToggle(store.items[index], index: index)
                    }
                })
            }
            Button("Sync list to glasses") {
                sendItems(store.items, action: "action.glassapps.g2-quicklist-sync")
            }
            .accessibilityIdentifier("action-glassapps-g2-quicklist-sync")
            Button("Show list on glasses") {
                let body = mockQuicklistText(items: store.items.map { MockQuickItem(text: $0.title, done: $0.done) })
                showOnGlasses(client, title: "Quicklist", body: body)
            }
            .accessibilityIdentifier("action-tools-mock-show-quicklist")
            if syncOnChanges { QuicklistReport(report: client.glassesStatus.quicklist, action: client.snapshot.action) }
            if let error = store.error { Text(error).foregroundStyle(.red) }
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text(syncOnChanges ? "Changes are saved on this phone. When connected, add and toggle request a device update; acceptance is not confirmed here." : "Changes are saved on this phone. Sync sends the current list to the glasses.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    private var ready: Bool { client.snapshot.links.contains { $0.role == .g2Right && $0.phase == .ready } }
    private func sendItems(_ list: [LocalItem], action: String) {
        let items = list.map { ["uid": $0.wireID, "completed": $0.done, "timestamp": $0.timestamp, "title": $0.title] as [String: Any] }
        guard let data = try? JSONSerialization.data(withJSONObject: ["items": items]),
              let payload = String(data: data, encoding: .utf8) else { return }
        client.performAction(action, payload: payload)
    }
    private func sendToggle(_ item: LocalItem, index: Int) {
        let fields: [String: Any] = ["uid": item.wireID, "index": index, "completed": item.done, "timestamp": item.timestamp, "title": item.title]
        guard let data = try? JSONSerialization.data(withJSONObject: fields), let payload = String(data: data, encoding: .utf8) else { return }
        client.performAction("action.glassapps.g2-quicklist-toggle", payload: payload)
    }
}

private struct NoteRow: View {
    let note: LocalNote
    @ObservedObject var store: LocalFeatureStore
    @ObservedObject var client: EvenRealitiesClient
    @State private var editing = false
    @State private var title = ""
    @State private var bodyText = ""
    var body: some View {
        VStack(alignment: .leading) {
            if editing {
                TextField("Title", text: $title)
                TextField("Note", text: $bodyText, axis: .vertical)
                Button("Save") { store.editNote(note.id, title: title, body: bodyText); if !bodyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { editing = false } }
                Button("Cancel") { editing = false }
            } else {
                Text(note.title).font(.headline)
                Text(note.body).foregroundStyle(.secondary)
                Button("Edit") { title = note.title; bodyText = note.body; editing = true }
                Button("Show on glasses") { showOnGlasses(client, title: "Notes · \(note.title)", body: note.body) }
                    .accessibilityIdentifier("action-tools-mock-show-note")
                Button("Delete", role: .destructive) { store.deleteNote(note.id) }
                    .accessibilityIdentifier("action-tools-mock-delete-note")
            }
        }
        .buttonStyle(.borderless)
    }
}

private struct QuickItemRow: View {
    let item: LocalItem
    @ObservedObject var store: LocalFeatureStore
    let syncOnChanges: Bool
    let afterToggle: () -> Void
    @State private var editing = false
    @State private var text = ""
    var body: some View {
        VStack(alignment: .leading) {
            if editing {
                TextField("Item", text: $text)
                Button("Save") { store.renameItem(item.id, title: text); if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { editing = false } }
                Button("Cancel") { editing = false }
            } else {
                Button { store.toggleItem(item.id); afterToggle() } label: {
                    Label(item.title, systemImage: item.done ? "checkmark.circle.fill" : "circle")
                }.accessibilityValue(item.done ? "Completed" : "Not completed")
                    .accessibilityIdentifier(syncOnChanges ? "action-glassapps-g2-quicklist-toggle" : "action-tools-mock-toggle-quick-item")
                Button("Edit") { text = item.title; editing = true }
                Button("Delete", role: .destructive) { store.deleteItem(item.id) }
            }
        }
        .buttonStyle(.borderless)
    }
}

@MainActor func showOnGlasses(_ client: EvenRealitiesClient, title: String, body: String) {
    let fields = ["title": String(title.prefix(28)), "body": String(body.prefix(420))]
    guard let data = try? JSONSerialization.data(withJSONObject: fields), let payload = String(data: data, encoding: .utf8) else { return }
    client.performAction("action.console.g2-even-hub-show", payload: payload)
}
