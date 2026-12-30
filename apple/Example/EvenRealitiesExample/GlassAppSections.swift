import SwiftUI
import UIKit
import EvenRealities
import EvenExampleData

struct ObservedDeviceSettingsSection: View {
    @ObservedObject var client: EvenRealitiesClient
    private func yesNo(_ value: Bool?) -> String { value.map { $0 ? "On" : "Off" } ?? "Not reported" }
    private func number(_ value: UInt64?) -> String { value.map(String.init) ?? "Not reported" }
    var body: some View {
        let settings = client.deviceSettings
        Section("Settings reported by glasses") {
            if client.snapshot.ready(.g2Right) {
                Text(settings.batteryText).accessibilityIdentifier("settings-battery")
                Text(settings.chargingText).accessibilityIdentifier("settings-charging")
                Text(settings.firmwareText).accessibilityIdentifier("settings-firmware")
            } else {
                Text("Connect the right lens to change settings.").foregroundStyle(.secondary).accessibilityIdentifier("settings-ready-state")
            }
            Text(settings.acknowledgementText)
                .foregroundStyle(settings.lastAck?.ok == false && !settings.pending ? Color.red : .secondary)
                .accessibilityIdentifier("settings-last-ack")
            Button("Refresh settings from glasses") { client.performAction("action.settings.g2-refresh-config") }
            LabeledContent("Brightness", value: number(settings.brightness))
            LabeledContent("Automatic brightness", value: yesNo(settings.autoBrightness))
            LabeledContent("Silent mode", value: yesNo(settings.silentMode))
            LabeledContent("Wear detection", value: yesNo(settings.wearDetection))
            LabeledContent("X / Y position", value: "\(number(settings.xCoordinate)) / \(number(settings.yCoordinate))")
            LabeledContent("Head-up", value: yesNo(settings.headUpSwitch))
            LabeledContent("Head-up angle", value: number(settings.headUpAngle))
            LabeledContent("App page", value: number(settings.appPage))
            LabeledContent("Dominant hand code", value: number(settings.dominantHand))
            LabeledContent("Unit / distance codes", value: "\(number(settings.unitFormat)) / \(number(settings.distanceUnit))")
            LabeledContent("Time / date codes", value: "\(number(settings.timeFormat)) / \(number(settings.dateFormat))")
            LabeledContent("Temperature code", value: number(settings.temperatureUnit))
            if let refresh = settings.lastRefresh { Text("Refresh: \(refresh.ok ? "complete" : (refresh.error ?? "failed"))") }
            Text("Values appear only after the glasses report them.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

@MainActor private func sendGlassAction(_ client: EvenRealitiesClient, _ suffix: String, _ fields: [String: Any] = [:]) {
    guard let data = try? JSONSerialization.data(withJSONObject: fields), let json = String(data: data, encoding: .utf8) else { return }
    client.performAction("action.glassapps.g2-\(suffix)", payload: json)
}

@MainActor
struct TranscriptionAppSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var audio: AudioFeatures
    let conversation: Bool

    @SwiftUI.AppStorage("aiSpeechSource") private var speechSource = "apple"
    @SwiftUI.AppStorage("speechLanguage") private var speechLanguage = ""
    @SwiftUI.AppStorage("inferenceProvider") private var provider = "apple"
    @StateObject private var assistant = OnDeviceAssistant()
    @State private var text = ""
    @State private var summary = ""
    @State private var command = 2
    @EnvironmentObject private var screenWork: ScreenWork
    @State private var work: Task<Void, Never>?
    @State private var progress: LocalizedStringKey = "Preparing glasses microphone…"
    @State private var status: LocalizedStringKey?
    @State private var failure: String?
    @State private var note: String?
    @State private var submittedText: String?
    @State private var showsConversation = false
    @State private var stopRequested = false

    private var rightGeneration: UInt64? {
        client.snapshot.links.first { $0.role == .g2Right && $0.phase == .ready }?.generation
    }

    private var stream: ConversateSnapshot? {
        conversation && showsConversation ? client.conversateSnapshot() : nil
    }

    private var canStart: Bool {
        rightGeneration != nil && work == nil && stream?.active != true && (conversation || !client.snapshot.transcribeActive)
    }

    private var draft: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var manualSummary: String { summary.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var hasText: Bool { !draft.isEmpty }
    private var controlPending: Bool {
        client.snapshot.pendingAppService == (conversation ? 11 : 10) || (!conversation && client.snapshot.transcribeClose == .pending)
    }
    private var transcribeControls: TranscriptionControlsPolicy {
        TranscriptionControlsPolicy(active: client.snapshot.transcribeActive, pending: controlPending,
                                    closeFailed: client.snapshot.transcribeClose == .failed, connected: rightGeneration != nil)
    }

    var body: some View {
        Section(conversation ? "Conversation on glasses" : "Transcription on glasses") {
            Button(conversation ? "Record and summarize" : "Transcribe speech") { start(.microphone) }
                .accessibilityIdentifier(conversation ? "action-glassapps-g2-conversate-start" : "action-glassapps-g2-transcribe-start")
                .disabled(!canStart)
            if rightGeneration != nil, let reason = glassesAudioUnavailable(client) { Text(reason).font(.footnote).foregroundStyle(.secondary) }
            Button(conversation ? "Start conversation demo" : "Send sample transcript") { start(.demo) }
                .accessibilityIdentifier(conversation ? "conversate-demo-recovery" : "transcribe-demo-recovery")
                .disabled(!canStart)
            if rightGeneration == nil {
                Text("Connect the glasses to start.").foregroundStyle(.secondary)
            }
            if work != nil {
                ProgressView(progress)
                Button("Cancel") {
                    status = "Cancelled"
                    work?.cancel()
                }
            } else if let stream, stream.active {
                if stream.paused {
                    Text("Conversation paused")
                } else {
                    ProgressView(stream.demo ? "Sending conversation demo…" : "Sending conversation transcript…")
                }
            } else if let status {
                Text(status)
            }
            if let failure { Text(failure).foregroundStyle(.red) }
            if let note { Text(note).accessibilityIdentifier("speech-note") }
            if let submittedText { Text(submittedText).textSelection(.enabled) }
            if let stream {
                if !stream.turns.isEmpty {
                    Text(stream.turns.suffix(6).joined(separator: stream.demo ? "\n" : "")).textSelection(.enabled)
                    InfoRow("Transcript", "\(stream.turns.count) turns", id: "conversate-turn-count")
                }
                if !stream.tags.isEmpty { InfoRow("Tags", stream.tags.suffix(5).joined(separator: ", "), id: "conversate-tags") }
                if let result = stream.summary {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(stream.demo ? "Demo summary" : stream.summaryIsPreview ? "Summary preview" : "Summary")
                            .font(.headline)
                        Text(result).textSelection(.enabled)
                    }
                    .accessibilityElement(children: .combine).accessibilityIdentifier("apps-conversate-summary")
                }
            }
        }
        .onChange(of: rightGeneration) { _ in
            if work != nil || stream?.active == true {
                failure = "The glasses connection changed. Reconnect and try again."
                status = nil
                work?.cancel()
            }
            showsConversation = false
        }
        .onChange(of: ObjectIdentifier(client)) { _ in
            work?.cancel()
            status = nil
            showsConversation = false
            submittedText = nil
        }
        .onChange(of: stream) { newValue in
            guard let newValue, !newValue.active, !stopRequested else { return }
            if newValue.summary == nil {
                status = nil
                failure = "The conversation ended before the transcript finished sending. Try again."
            } else {
                status = newValue.demo ? "Conversation demo queued for glasses" : "Conversation transcript queued for glasses"
            }
        }

        Section("Manual transcript") {
            TextField("Transcript", text: $text, axis: .vertical).lineLimit(3...8).accessibilityIdentifier("transcript-text")
            if !audio.transcription.isEmpty { Button("Use phone transcription") { text = audio.transcription } }
            if conversation { TextField("Summary (optional)", text: $summary, axis: .vertical).accessibilityIdentifier("transcript-summary") }
            Button("Send transcript") { start(.typed(draft, summary: manualSummary.isEmpty ? nil : manualSummary)) }.disabled(!canStart || !hasText).accessibilityIdentifier("transcript-send")
            if conversation {
                Button("Summarize transcript and send") { start(.summarize(draft)) }.disabled(!canStart || !hasText)
            }
        }
        PhoneAudioSection(audio: audio)

        Section("Glasses controls") {
            Picker("Control", selection: $command) {
                if conversation {
                    Text("Stop").tag(2)
                    Text("Pause").tag(3)
                    Text("Resume").tag(4)
                    Text("Update settings").tag(5)
                } else {
                    Text("Pause").tag(2)
                    Text("Resume").tag(3)
                    Text("Stop").tag(4)
                }
            }
            .disabled(!conversation && !transcribeControls.enabled)
            Button("Send control") { sendControl() }
                .accessibilityIdentifier(conversation ? "action-glassapps-g2-conversate-control" : "action-glassapps-g2-transcribe-control")
                .disabled(conversation ? (rightGeneration == nil || controlPending) : !transcribeControls.enabled)
            Button("Stop on glasses") { sendControl(stop: true) }
                .accessibilityIdentifier(conversation ? "action-glassapps-g2-conversate-control-close" : "action-glassapps-g2-transcribe-stop")
                .disabled(conversation ? (rightGeneration == nil || controlPending) : !transcribeControls.enabled)
            if controlPending { ProgressView("Waiting for the glasses…") }
            if let error = client.error, error != failure { Text(error).foregroundStyle(.red) }
        }
        .onChange(of: client.snapshot.transcribeClose) { phase in
            guard !conversation else { return }
            if phase == .failed {
                status = nil; failure = "The glasses did not confirm the stop. You can retry."
            } else if phase == .confirmed {
                status = "Transcription stopped on the glasses."; failure = nil
            }
        }
    }

    private func start(_ input: GlassesSpeechWorkflow.Input) {
        guard canStart, let generation = rightGeneration else { return }
        failure = nil
        note = nil
        status = nil
        submittedText = nil
        showsConversation = false
        stopRequested = false

        let source = speechSource
        let language = speechLanguage
        let inferenceProvider = provider
        progress = input == .summarize(draft) ? "Summarizing transcript…" : "Preparing glasses microphone…"
        work = screenWork.own(Task {
            defer { work = nil }
            do {
                try Task.checkCancellation()
                let workflow = GlassesSpeechWorkflow(
                    recognize: {
                        let heard = try await audio.transcribeGlassesSpeech(
                            client: client, source: source, language: language,
                            onListening: { progress = "Listening for 4 seconds…" },
                            onRecognizing: { progress = "Recognizing speech…" }
                        )
                        if conversation { progress = "Summarizing transcript…" }
                        return heard
                    },
                    summarize: { request in
                        guard inferenceProvider != "mock" else {
                            throw SpeechFailure.message("Select Apple Intelligence or the local host bridge as the inference provider to summarize real speech.")
                        }
                        return try await assistant.infer(request, provider: inferenceProvider, demo: { mockConversateSummary(turns: [request.text]) })
                    },
                    demoText: { mockTranscribeText(utterance: "Hello. Starting the Even dictation demo. Try recording today's meeting notes.") }
                )
                let result = try await workflow.run(input, conversation: conversation)
                var fields: [String: Any] = result.demo && conversation ? ["demo": true] : ["text": result.transcript]
                if let summary = result.summary { fields["summary"] = summary }
                try Task.checkCancellation()
                guard rightGeneration == generation else {
                    throw SpeechFailure.message("The glasses connection changed. Reconnect and try again.")
                }
                sendGlassAction(client, conversation ? "conversate-start" : "transcribe-start", fields)
                if let error = client.error { throw SpeechFailure.message(error) }
                showsConversation = conversation
                note = result.note
                if !conversation {
                    submittedText = fields["text"] as? String
                    status = result.demo ? "Dictation demo queued for glasses" : "Transcript queued for glasses"
                }
            } catch {
                if !Task.isCancelled { failure = error.localizedDescription }
            }
        })
    }

    private func sendControl(stop: Bool = false) {
        let isStopping = stop || command == (conversation ? 2 : 4)
        if isStopping { work?.cancel() }
        failure = nil
        if !conversation && stop {
            sendGlassAction(client, "transcribe-stop")
        } else {
            sendGlassAction(client, conversation ? "conversate-control" : "transcribe-control", ["cmd": stop ? 2 : command])
        }
        if let error = client.error {
            failure = error
        } else if isStopping {
            stopRequested = true
            status = conversation ? "Conversation stop requested" : "Transcription stop requested"
        }
    }
}

struct GlassTerminalSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var assistant: OnDeviceAssistant
    @ObservedObject var audio: AudioFeatures
    @SwiftUI.AppStorage("inferenceProvider") private var provider = "apple"
    @State private var agents = "Assistant"
    @State private var prompt = ""
    @State private var sessionID = 1
    var body: some View {
        Section("Terminal on glasses") {
            if let current = client.snapshot.terminalSession { LabeledContent("SDK session", value: "\(current)") }
            TextField("Agent names, separated by commas", text: $agents)
            Button("Open terminal") {
                let names = agents.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
                sendGlassAction(client, "terminal-open-demo", ["agents": names])
            }.accessibilityIdentifier("action-glassapps-g2-terminal-open-demo")
            Picker("Inference provider", selection: $provider) {
                Text("Apple Intelligence").tag("apple"); Text("Local host bridge").tag("host"); Text("Mock sample").tag("mock")
            }
            TextField("Question", text: $prompt, axis: .vertical).lineLimit(2...6).accessibilityIdentifier("terminal-question")
            if !audio.transcription.isEmpty { Button("Use phone transcription") { prompt = audio.transcription } }
            Stepper("Session: \(sessionID)", value: $sessionID, in: 1...9999)
            Button("Ask and send answer") {
                let question = prompt
                let current = sessionID
                assistant.generate(InferenceRequest(text: question, instruction: "Answer briefly for a glasses display."), provider: provider) { answer in
                    sendGlassAction(client, "terminal-ask", ["prompt": question, "answer": answer, "sessionId": current])
                }
            }.disabled(assistant.running || prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("action-glassapps-g2-terminal-ask")
            if assistant.running { Button("Cancel answer") { assistant.cancel() } }
            if !assistant.result.isEmpty { Text(assistant.result).textSelection(.enabled) }
            if let error = assistant.error ?? client.error { Text(error).foregroundStyle(.red) }
            Button("Close terminal") { assistant.cancel(); sendGlassAction(client, "terminal-close") }.accessibilityIdentifier("action-glassapps-g2-terminal-close")
            Text("An answer is sent only after the selected provider finishes. The glasses result is not confirmed until observed.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct GlassAudioReportSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var prompt = "Even audio report"
    @State private var result = 0
    var body: some View {
        Section("Glasses audio report") {
            LabeledContent("SDK report active", value: client.snapshot.audioReportActive ? "Yes" : "No")
            if let result = client.snapshot.audioReportResult {
                LabeledContent("Report result", value: result == 1 ? "Completed" : result == 2 ? "Cancelled" : "\(result)")
            }
            if let failure = client.snapshot.audioReportErrorCode {
                Text(failure == .timeout ? "The glasses did not respond to the audio report." : "The glasses rejected the audio report.")
                    .foregroundStyle(.red)
            }
            TextField("Prompt", text: $prompt).accessibilityIdentifier("audio-report-prompt")
            Button("Start report") { sendGlassAction(client, "audio-report-start", ["prompt": prompt]) }.accessibilityIdentifier("action-glassapps-g2-audio-report-start")
            Button("Stop report") { sendGlassAction(client, "audio-report-stop") }.accessibilityIdentifier("action-glassapps-g2-audio-report-stop")
            Stepper("Simulated result: \(result)", value: $result, in: 0...2).accessibilityIdentifier("audio-report-result")
            Button("Simulate report end") { sendGlassAction(client, "simulate-audio-report-end", ["result": result]) }.accessibilityIdentifier("action-glassapps-g2-simulate-audio-report-end")
            Text("The simulated result is local test data; it does not confirm a device response.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct GlassNotesSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var store: LocalFeatureStore
    @State private var selected = ""
    @State private var requestID = 1
    @State private var pageID = 0
    @State private var draft = ""
    @State private var draftStatus = ""
    private var notes: [[String: Any]] { store.notes.map { ["id": $0.id.uuidString, "title": $0.title, "body": $0.body] } }
    var body: some View {
        Section("Glasses notes requests") {
            Picker("Note", selection: $selected) {
                Text("Select a note").tag("")
                ForEach(store.notes) { note in Text(note.title).tag(note.id.uuidString) }
            }
            Stepper("Request ID: \(requestID)", value: $requestID, in: 1...65535)
            Stepper("Page: \(pageID)", value: $pageID, in: 0...65535)
            TextField("Simulated draft text", text: $draft, axis: .vertical).accessibilityIdentifier("note-draft")
            Button("Simulate list request") { send("note-simulate-list-request") }.accessibilityIdentifier("action-glassapps-g2-note-simulate-list-request")
            Button("Simulate detail request") { send("note-simulate-detail-request") }.disabled(!hasSelected).accessibilityIdentifier("action-glassapps-g2-note-simulate-detail-request")
            Button("Simulate page request") { send("note-simulate-page-request") }.disabled(!hasSelected).accessibilityIdentifier("action-glassapps-g2-note-simulate-page-request")
            Button("Save and simulate draft") { saveDraft() }.disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("action-glassapps-g2-note-simulate-draft-save")
            Button("Refresh notes on glasses") { send("note-refresh") }.accessibilityIdentifier("action-glassapps-g2-note-refresh")
            Button("Close glasses notes") { send("note-close") }.accessibilityIdentifier("action-glassapps-g2-note-close")
            if let error = client.error { Text(error).foregroundStyle(.red) }
            if !draftStatus.isEmpty { Text(draftStatus).font(.footnote) }
            Text("Simulation uses the saved notes and selected request values. A queued request is not a confirmed device result.").font(.footnote).foregroundStyle(.secondary)
        }
    }
    private var hasSelected: Bool { store.notes.contains { $0.id.uuidString == selected } }
    private func send(_ action: String) {
        sendGlassAction(client, action, ["notes": notes, "noteId": selected, "pageId": pageID, "requestId": requestID, "text": draft])
    }
    private func saveDraft() {
        let before = store.notes.count
        store.addNote(title: "Draft", body: draft)
        guard store.error == nil, store.notes.count > before, let note = store.notes.first else {
            draftStatus = store.error ?? "Draft could not be saved."
            return
        }
        selected = note.id.uuidString
        send("note-simulate-draft-save")
        draftStatus = "Draft saved on this phone. Glasses confirmation has not been observed."
        draft = ""
    }
}

struct NavigationModeSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var method = 1
    @State private var destination = ""
    @State private var instruction = "Go straight, then turn right"
    var body: some View {
        Section("Start navigation") {
            TextField("Destination", text: $destination).accessibilityIdentifier("navigation-destination")
            TextField("First instruction", text: $instruction).accessibilityIdentifier("apps-navigation-instruction-input")
            Button("Start navigation") { sendGlassAction(client, "navigation-start", ["destination": destination, "instruction": instruction.trimmingCharacters(in: .whitespacesAndNewlines)]) }
                .disabled(destination.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty).accessibilityIdentifier("action-glassapps-g2-navigation-start")
        }
        Section("Navigation transport") {
            LabeledContent("SDK navigation", value: client.snapshot.navigation.active ? "Active" : "Inactive")
            if !client.snapshot.navigation.destination.isEmpty { LabeledContent("Destination", value: client.snapshot.navigation.destination).accessibilityIdentifier("navigation-state") }
            if !client.snapshot.navigation.instruction.isEmpty { Text(client.snapshot.navigation.instruction) }
            if client.snapshot.navigation.arrived { Text("Arrival recorded by SDK") }
            LabeledContent("Remaining", value: "\(client.snapshot.navigation.remainingMeters) m")
            LabeledContent("Requested transport code", value: "\(client.snapshot.navigation.method)").accessibilityIdentifier("navigation-transport")
            Picker("Transport", selection: $method) {
                Text("Walk (unverified)").tag(1); Text("Cycle (unverified)").tag(2); Text("Advanced: code 0").tag(0)
            }
            Button("Switch transport") { sendGlassAction(client, "navigation-switch-transport", ["method": method]) }.accessibilityIdentifier("action-glassapps-g2-navigation-switch-transport")
            Text("The switch is sent without waiting for a device acknowledgement.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct DashboardLayoutSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var moving: Int?
    @State private var name = "Widget"
    @State private var mini = true
    @State private var x = 0
    @State private var y = 0
    @State private var height = 32
    @State private var length = 144
    @State private var menuName = ""
    @State private var steps = 0
    @State private var heartRate = 0
    @State private var calories = 0
    @State private var oxygen = 0
    @State private var hrv = 0
    private var widgets: [Int] { client.snapshot.dashboard.widgets.map(Int.init) }
    private var selected: Int? { moving.flatMap { widgets.contains($0) ? $0 : nil } ?? widgets.first }
    private var nameMissing: Bool { name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private func applyCustomWidget() {
        sendGlassAction(client, "dashboard-ext-set-user-ext", ["name": name, "mini": mini, "layoutX": x, "layoutY": y, "layoutHeight": height, "layoutLength": length])
    }
    var body: some View {
        let layout = client.snapshot.dashboard
        Section("Dashboard on glasses") {
            GlassesDashboardReport(status: client.glassesStatus)
            Button("Request sync information") { sendGlassAction(client, "request-sync-info") }.accessibilityIdentifier("action-glassapps-g2-request-sync-info")
        }
        Section("Setup guide on the glasses") {
            setupStep("Begin setup", "", ["processId": 1])
            setupStep("Practice opening the menu", "-touch", ["processId": 2, "subProcessId": 5])
            setupStep("Practice raising your head", "-head-up", ["processId": 3])
            setupStep("Finish setup", "-finish", ["processId": 4])
        }
        Section("Widget layout") {
            InfoRow("Upload", "\(layout.phase) · \(layout.progress)%", id: "dashboard-upload")
            InfoRow("File on glasses", layout.fileExists.map { $0 ? "Present" : "Absent" }, id: "dashboard-file-exists")
            InfoRow("Last file", layout.fileSize == 0 ? nil : "\(layout.fileSize) bytes · \((Int(layout.fileSize) + 4093) / 4094) fragments", id: "dashboard-last-file")
            InfoRow("Layout hash", String(layout.hash.prefix(24)), id: "dashboard-hash")
            InfoRow("Current order", widgets.map(widgetName).joined(separator: " → "), id: "dashboard-order")
            if let error = layout.error { Text(error).foregroundStyle(.red) }
            Picker("Watch face position", selection: Binding(get: { Int(layout.pos) }, set: { sendGlassAction(client, "dashboard-ext-set-pos", ["pos": $0]) })) {
                Text("Left").tag(0); Text("Center").tag(1); Text("Right").tag(2)
            }.accessibilityIdentifier("action-glassapps-g2-dashboard-ext-set-pos")
            ForEach([0, 1, 2, 3, 4, 6, 7], id: \.self) { code in
                Toggle(widgetName(code), isOn: Binding(get: { widgets.contains(code) }, set: { _ in sendGlassAction(client, "dashboard-ext-toggle-widget", ["seq": code]) }))
                    .accessibilityIdentifier("action-glassapps-g2-dashboard-ext-toggle-widget" + (code == 0 ? "" : "-widget-\(code)"))
            }
            if let current = selected {
                Picker("Widget to move", selection: Binding(get: { current }, set: { moving = $0 })) {
                    ForEach(widgets, id: \.self) { Text(widgetName($0)).tag($0) }
                }
                Button("Move \(widgetName(current)) forward") { sendGlassAction(client, "dashboard-ext-move-widget", ["seq": current, "forward": true]) }
                    .accessibilityIdentifier("action-glassapps-g2-dashboard-ext-move-widget")
                Button("Move \(widgetName(current)) backward") { sendGlassAction(client, "dashboard-ext-move-widget", ["seq": current, "forward": false]) }
                    .accessibilityIdentifier("action-glassapps-g2-dashboard-ext-move-widget-backward")
            }
        }
        Section("Custom widget") {
            TextField("Widget name", text: $name).accessibilityIdentifier("apps-dashboard-user-ext-name")
            Toggle("Small widget", isOn: $mini).accessibilityIdentifier("action-glassapps-g2-dashboard-ext-set-user-ext-toggle-mini")
            Stepper("Horizontal offset: \(x)", value: $x, in: 0...576).accessibilityIdentifier("apps-dashboard-user-ext-x")
            Stepper("Vertical offset: \(y)", value: $y, in: 0...288).accessibilityIdentifier("apps-dashboard-user-ext-y")
            Stepper("Height: \(height)", value: $height, in: 0...144, step: 8).accessibilityIdentifier("apps-dashboard-user-ext-height")
            Stepper("Length: \(length)", value: $length, in: 0...576, step: 8).accessibilityIdentifier("apps-dashboard-user-ext-length")
            Button("Apply widget changes") { applyCustomWidget() }
                .disabled(nameMissing).accessibilityIdentifier("action-glassapps-g2-dashboard-ext-set-user-ext")
            Button("Check saved layout") { sendGlassAction(client, "request-dashboard-ext-info") }.accessibilityIdentifier("action-glassapps-g2-request-dashboard-ext-info")
            Button("Preview layout") { sendGlassAction(client, "preview-dashboard-ext-layout") }.accessibilityIdentifier("action-glassapps-g2-preview-dashboard-ext-layout")
            Button("Upload layout") { applyCustomWidget(); sendGlassAction(client, "upload-dashboard-ext-layout") }
                .disabled(nameMissing).accessibilityIdentifier("action-glassapps-g2-upload-dashboard-ext-layout")
            ActionConstraint(id: "action.glassapps.g2-upload-dashboard-ext-layout")
        }
        Section("Sample dashboard data") {
            Button("Send dashboard demo") { sendGlassAction(client, "push-dashboard-demo") }.accessibilityIdentifier("action-glassapps-g2-push-dashboard-demo")
            TextField("Menu item name", text: $menuName).accessibilityIdentifier("menu-item-name")
            Button("Send one menu item") { sendGlassAction(client, "push-menu-info", ["items": [["itemName": menuName, "itemType": 0, "iconNum": 0, "itemAppId": 0]]]) }
                .disabled(menuName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("action-glassapps-g2-push-menu-info")
            Stepper("Sample steps: \(steps)", value: $steps, in: 0...100000, step: 100)
            Stepper("Sample heart rate: \(heartRate)", value: $heartRate, in: 0...250)
            Stepper("Sample calories: \(calories)", value: $calories, in: 0...10000, step: 10)
            Stepper("Sample oxygen: \(oxygen)", value: $oxygen, in: 0...100)
            Stepper("Sample HRV: \(hrv)", value: $hrv, in: 0...250)
            Button("Send sample health snapshot") { sendGlassAction(client, "push-health-snapshot", ["steps": steps, "heartRate": heartRate, "calories": calories, "spo2": oxygen, "hrv": hrv]) }.accessibilityIdentifier("action-glassapps-g2-push-health-snapshot")
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("Edits and uploads are requests. Inspect the returned layout and transfer status before assuming they were applied.").font(.footnote).foregroundStyle(.secondary)
        }
    }
    private func setupStep(_ title: String, _ suffix: String, _ fields: [String: Any]) -> some View {
        Button(title) { sendGlassAction(client, "send-onboarding", fields) }.accessibilityIdentifier("action-glassapps-g2-send-onboarding\(suffix)")
    }
}

@MainActor
struct TranslatePairSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var assistant: OnDeviceAssistant
    @ObservedObject var audio: AudioFeatures
    @SwiftUI.AppStorage("translateLanguagePair") private var pair = "en-ja"
    @SwiftUI.AppStorage("translateUseAudio") private var useAudio = true
    @SwiftUI.AppStorage("aiSpeechSource") private var speechSource = "apple"
    @SwiftUI.AppStorage("inferenceProvider") private var provider = "apple"
    @State private var draft: String?
    @State private var source = ""
    @State private var target = ""
    @State private var status = ""
    @EnvironmentObject private var screenWork: ScreenWork
    @State private var work: Task<Void, Never>?
    private var ready: Bool { client.snapshot.links.contains { $0.role == .g2Right && $0.phase == .ready } }

    var body: some View {
        Section("Translate on glasses") {
            let state = client.snapshot.translation
            InfoRow("Session", state.active ? (state.paused ? "Paused" : "Active") : "Not active", id: "translate-session")
            InfoRow("Language pair on glasses", state.languagePair)
            InfoRow("Original", state.lastSource, id: "translate-last-source")
            InfoRow("Translation", state.lastTarget, id: "translate-last-target")
            if let error = state.error ?? client.error { Text(error).foregroundStyle(.red).accessibilityIdentifier("translate-error") }
            Picker("Languages", selection: Binding(get: { pair }, set: choose)) {
                Text("English to Japanese").tag("en-ja"); Text("English to Chinese").tag("en-zh"); Text("English to English").tag("en-en")
                if !["en-ja", "en-zh", "en-en"].contains(pair) { Text(pair).tag(pair) }
            }
            TextField("Language pair, for example en-ja", text: Binding(get: { draft ?? pair }, set: { draft = $0 })).textInputAutocapitalization(.never).autocorrectionDisabled()
                .accessibilityIdentifier("translate-pair")
            Button("Save language pair") { choose(draft ?? pair) }.accessibilityIdentifier("action-glassapps-g2-translate-set-language-pair")
            Toggle("Use glasses audio", isOn: $useAudio)
            Button("Start") { start() }.disabled(!ready).accessibilityIdentifier("action-glassapps-g2-translate-control")
            ForEach([("Pause", 3), ("Resume", 4), ("Stop", 2)], id: \.1) { title, command in
                Button(title) {
                    if command == 2 { work?.cancel(); status = "" }
                    sendGlassAction(client, "translate-control", fields(command))
                }.disabled(!ready).accessibilityIdentifier("action-glassapps-g2-translate-control-\(command)")
            }
            Button("Firmware mode code 0") { sendGlassAction(client, "translate-mode-switch", ["mode": 0]) }
                .disabled(!ready).accessibilityIdentifier("action-glassapps-g2-translate-mode-switch")
            Button("Firmware mode code 1") { sendGlassAction(client, "translate-mode-switch", ["mode": 1]) }
                .disabled(!ready).accessibilityIdentifier("action-glassapps-g2-translate-mode-switch-mode-1")
        }
        Section {
            TextField("Original text", text: $source, axis: .vertical).accessibilityIdentifier("translate-source")
            TextField("Your translation (optional)", text: $target, axis: .vertical).accessibilityIdentifier("translate-target")
            Button("Send translation") { run { try await deliver(source, translated: target) } }
                .disabled(!ready || source.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("action-glassapps-g2-translate-send-result")
            if !status.isEmpty { Text(status).accessibilityIdentifier("translate-status") }
        } header: { Text("Send a translation") } footer: {
            Text("The selected inference provider translates text and glasses speech. Mock sample sends sample translations.")
        }
        .onChange(of: status) { value in if !value.isEmpty { UIAccessibility.post(notification: .announcement, argument: value) } }
    }

    private func fields(_ command: Int) -> [String: Any] { ["command": command, "languagePair": pair, "useAudio": useAudio] }
    private func choose(_ value: String) {
        let clean = value.trimmingCharacters(in: .whitespacesAndNewlines)
        pair = clean.isEmpty ? "en-ja" : clean
        draft = nil
        status = "Language pair saved on this phone."
        sendGlassAction(client, "translate-set-language-pair", ["languagePair": pair, "useAudio": useAudio, "demo": provider == "mock"])
    }
    private func start() {
        run {
            guard provider != "mock" else {
                sendGlassAction(client, "translate-control", fields(1).merging(["demo": true]) { $1 })
                return
            }
            sendGlassAction(client, "translate-control", fields(1).merging(["samples": [[String: String]]()]) { $1 })
            let heard = try await audio.transcribeGlassesSpeech(
                client: client, source: speechSource, language: pair.split(separator: "-").first.map(String.init) ?? "en",
                onListening: { status = "Listening through the glasses…" }, onRecognizing: { status = "Translating…" })
            source = heard
            try await deliver(heard, translated: "")
        }
    }
    private func deliver(_ text: String, translated: String) async throws {
        status = "Translating…"
        var answer = (text: translated.trimmingCharacters(in: .whitespacesAndNewlines), note: String?.none)
        if answer.text.isEmpty {
            let language = pair.split(separator: "-").dropFirst().first.map(String.init) ?? "en"
            answer = try await assistant.translate(text, to: language, provider: provider)
        }
        try Task.checkCancellation()
        sendGlassAction(client, "translate-send-result", ["source": text, "target": answer.text, "endFlag": true])
        if let error = client.error { throw SpeechFailure.message(error) }
        status = answer.note.map { "\($0) A sample translation was sent." } ?? "Translation sent. The glasses do not confirm it."
    }
    private func run(_ operation: @escaping @MainActor () async throws -> Void) {
        work?.cancel()
        status = ""
        work = screenWork.own(Task {
            do { try await operation() }
            catch { if !Task.isCancelled { status = error.localizedDescription } }
        })
    }
}

/// Ring requests that belong with the health controls. The console has the same requests.
struct RingToolsSection: View {
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        let ready = client.snapshot.links.contains { $0.role == .r1 && $0.phase == .ready }
        Section("Ring tools") {
            ForEach([("Send time", "ring-time-sync"), ("Read configuration", "ring-read-config"), ("Start HRV test", "ring-start-hrv")], id: \.1) { title, action in
                Button(title) { client.performAction("action.console.\(action)") }
                    .disabled(!ready).accessibilityIdentifier("action-console-\(action)")
            }
            if !ready { Text("Connect the ring to use these controls.").font(.footnote).foregroundStyle(.secondary) }
        }
    }
}
