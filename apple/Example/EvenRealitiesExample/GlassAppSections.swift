import SwiftUI
import EvenRealities
import EvenExampleData

struct ObservedDeviceSettingsSection: View {
    @ObservedObject var client: EvenRealitiesClient
    private func yesNo(_ value: Bool?) -> String { value.map { $0 ? "On" : "Off" } ?? "Not reported" }
    private func number(_ value: UInt64?) -> String { value.map(String.init) ?? "Not reported" }
    var body: some View {
        let settings = client.deviceSettings
        Section("Settings reported by glasses") {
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
            LabeledContent("Left firmware", value: settings.firmwareLeft ?? "Not reported")
            LabeledContent("Right firmware", value: settings.firmwareRight ?? "Not reported")
            if settings.pending { Text("Waiting for a settings response.") }
            if let ack = settings.lastAck { Text("\(ack.label): \(ack.ok ? "acknowledged" : (ack.error ?? "failed"))") }
            if let refresh = settings.lastRefresh { Text("Refresh: \(refresh.ok ? "complete" : (refresh.error ?? "failed"))") }
            Text("Values appear only after the glasses report them. Draft controls below are saved separately on this phone.").font(.footnote).foregroundStyle(.secondary)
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
    @State private var work: Task<Void, Never>?
    @State private var progress: LocalizedStringKey = "Preparing glasses microphone…"
    @State private var status: LocalizedStringKey?
    @State private var failure: String?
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

    private var hasText: Bool { !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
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
            if let submittedText { Text(submittedText).textSelection(.enabled) }
            if let stream {
                if !stream.turns.isEmpty {
                    Text(stream.turns.joined(separator: stream.demo ? "\n" : "")).textSelection(.enabled)
                }
                if !stream.tags.isEmpty { LabeledContent("Tags", value: stream.tags.joined(separator: ", ")) }
                if let result = stream.summary {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(stream.demo ? "Demo summary" : stream.summaryIsPreview ? "Summary preview" : "Summary")
                            .font(.headline)
                        Text(result).textSelection(.enabled)
                    }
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
        .onChange(of: client.snapshot.transcribeClose) { phase in
            guard !conversation else { return }
            if phase == .failed {
                status = nil; failure = "The glasses did not confirm the stop. You can retry."
            } else if phase == .confirmed {
                status = "Transcription stopped on the glasses."; failure = nil
            }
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
        .onDisappear { work?.cancel() }

        Section("Manual transcript") {
            TextField("Transcript", text: $text, axis: .vertical).lineLimit(3...8)
            if !audio.transcription.isEmpty { Button("Use phone transcription") { text = audio.transcription } }
            if conversation { TextField("Summary (optional)", text: $summary, axis: .vertical) }
            Button("Send transcript") { start(.typed) }.disabled(!canStart || !hasText)
            if conversation {
                Button("Summarize transcript and send") { start(.summarize) }.disabled(!canStart || !hasText)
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
    }

    private enum Input {
        case microphone, demo, typed, summarize
    }

    private func start(_ input: Input) {
        guard canStart, let generation = rightGeneration else { return }
        failure = nil
        status = nil
        submittedText = nil
        showsConversation = false
        stopRequested = false

        let draft = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let manualSummary = summary.trimmingCharacters(in: .whitespacesAndNewlines)
        let source = speechSource
        let language = speechLanguage
        let inferenceProvider = provider
        progress = input == .summarize ? "Summarizing transcript…" : "Preparing glasses microphone…"
        work = Task {
            defer { work = nil }
            do {
                try Task.checkCancellation()
                var fields: [String: Any]
                if input == .demo {
                    if conversation {
                        fields = ["demo": true]
                    } else {
                        fields = ["text": mockTranscribeText(
                            utterance: "Hello. Starting the Even dictation demo. Try recording today's meeting notes."
                        )]
                    }
                } else {
                    let transcript: String
                    if input == .microphone {
                        transcript = try await audio.transcribeGlassesSpeech(
                            client: client, source: source, language: language,
                            onListening: { progress = "Listening for 4 seconds…" },
                            onRecognizing: { progress = "Recognizing speech…" }
                        )
                    } else {
                        transcript = draft
                    }
                    fields = ["text": transcript]
                    if conversation && (input == .summarize || input == .microphone) {
                        progress = "Summarizing transcript…"
                        fields["summary"] = try await summarize(transcript, provider: inferenceProvider)
                    } else if conversation && !manualSummary.isEmpty {
                        fields["summary"] = manualSummary
                    }
                }
                try Task.checkCancellation()
                guard rightGeneration == generation else {
                    throw SpeechFailure.message("The glasses connection changed. Reconnect and try again.")
                }
                sendGlassAction(client, conversation ? "conversate-start" : "transcribe-start", fields)
                if let error = client.error { throw SpeechFailure.message(error) }
                showsConversation = conversation
                if !conversation {
                    submittedText = fields["text"] as? String
                    status = input == .demo ? "Dictation demo queued for glasses" : "Transcript queued for glasses"
                }
            } catch {
                if !Task.isCancelled { failure = error.localizedDescription }
            }
        }
    }

    private func summarize(_ transcript: String, provider: String) async throws -> String {
        guard provider == "apple" || provider == "host" else {
            throw SpeechFailure.message("Select Apple Intelligence or the local host bridge as the inference provider to summarize real speech.")
        }
        assistant.generate(text: transcript, instruction: "Summarize the supplied transcript in a few concise sentences. Return only the summary.", provider: provider)
        defer { if Task.isCancelled { assistant.cancel() } }
        while assistant.running { try await Task.sleep(for: .milliseconds(100)) }
        try Task.checkCancellation()
        if let error = assistant.error { throw SpeechFailure.message(error) }
        let result = assistant.result.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !result.isEmpty else { throw SpeechFailure.message("The inference provider returned no summary. Try again.") }
        return result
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
            }
            Picker("Inference provider", selection: $provider) {
                Text("Apple Intelligence").tag("apple"); Text("Local host bridge").tag("host"); Text("Mock sample").tag("mock")
            }
            TextField("Question", text: $prompt, axis: .vertical).lineLimit(2...6)
            if !audio.transcription.isEmpty { Button("Use phone transcription") { prompt = audio.transcription } }
            Stepper("Session: \(sessionID)", value: $sessionID, in: 1...9999)
            Button("Ask and send answer") {
                let question = prompt
                let current = sessionID
                assistant.generate(text: question, instruction: "Answer briefly for a glasses display.", provider: provider) { answer in
                    sendGlassAction(client, "terminal-ask", ["prompt": question, "answer": answer, "sessionId": current])
                }
            }.disabled(assistant.running || prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            if assistant.running { Button("Cancel answer") { assistant.cancel() } }
            if !assistant.result.isEmpty { Text(assistant.result).textSelection(.enabled) }
            if let error = assistant.error ?? client.error { Text(error).foregroundStyle(.red) }
            Button("Close terminal") { assistant.cancel(); sendGlassAction(client, "terminal-close") }
            Text("An answer is sent only after the selected provider finishes. The glasses result is not confirmed until observed.").font(.footnote).foregroundStyle(.secondary)
        }.onDisappear { assistant.cancel() }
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
            TextField("Prompt", text: $prompt)
            Button("Start report") { sendGlassAction(client, "audio-report-start", ["prompt": prompt]) }
            Button("Stop report") { sendGlassAction(client, "audio-report-stop") }
            Stepper("Simulated result: \(result)", value: $result, in: 0...2)
            Button("Simulate report end") { sendGlassAction(client, "simulate-audio-report-end", ["result": result]) }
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
            TextField("Simulated draft text", text: $draft, axis: .vertical)
            Button("Simulate list request") { send("note-simulate-list-request") }
            Button("Simulate detail request") { send("note-simulate-detail-request") }.disabled(!hasSelected)
            Button("Simulate page request") { send("note-simulate-page-request") }.disabled(!hasSelected)
            Button("Save and simulate draft") { saveDraft() }.disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Refresh notes on glasses") { send("note-refresh") }
            Button("Close glasses notes") { send("note-close") }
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
    var body: some View {
        Section("Navigation transport") {
            LabeledContent("SDK navigation", value: client.snapshot.navigation.active ? "Active" : "Inactive")
            if !client.snapshot.navigation.destination.isEmpty { LabeledContent("Destination", value: client.snapshot.navigation.destination) }
            if !client.snapshot.navigation.instruction.isEmpty { Text(client.snapshot.navigation.instruction) }
            if client.snapshot.navigation.arrived { Text("Arrival recorded by SDK") }
            LabeledContent("Remaining", value: "\(client.snapshot.navigation.remainingMeters) m")
            Picker("Transport", selection: $method) {
                Text("Walk (unverified)").tag(1); Text("Cycle (unverified)").tag(2); Text("Advanced: code 0").tag(0)
            }
            Button("Switch transport") { sendGlassAction(client, "navigation-switch-transport", ["method": method]) }
            Text("The switch is sent without waiting for a device acknowledgement.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct DashboardLayoutSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @State private var position = 0
    @State private var sequence = 1
    @State private var name = ""
    @State private var mini = false
    @State private var x = 0
    @State private var y = 0
    @State private var height = 1
    @State private var length = 1
    @State private var menuName = ""
    @State private var processID = 0
    @State private var steps = 0
    @State private var heartRate = 0
    @State private var calories = 0
    @State private var oxygen = 0
    @State private var hrv = 0
    var body: some View {
        Section("Dashboard layout") {
            Button("Send dashboard demo") { sendGlassAction(client, "push-dashboard-demo") }
            Button("Read layout from glasses") { sendGlassAction(client, "request-dashboard-ext-info") }
            Picker("Position", selection: $position) { Text("Left").tag(0); Text("Center").tag(1); Text("Right").tag(2) }
            LabeledContent("SDK layout position", value: "\(client.snapshot.dashboard.pos)")
            LabeledContent("SDK widgets", value: client.snapshot.dashboard.widgets.map(String.init).joined(separator: ", "))
            LabeledContent("Transfer", value: "\(client.snapshot.dashboard.phase) · \(client.snapshot.dashboard.progress)%")
            LabeledContent("File size", value: "\(client.snapshot.dashboard.fileSize) bytes")
            if let exists = client.snapshot.dashboard.fileExists { LabeledContent("Glasses file", value: exists ? "Exists" : "Absent") }
            if let error = client.snapshot.dashboard.error { Text(error).foregroundStyle(.red) }
            Button("Set position") { sendGlassAction(client, "dashboard-ext-set-pos", ["pos": position]) }
            Stepper("Widget sequence: \(sequence)", value: $sequence, in: 0...255)
            Button("Toggle widget") { sendGlassAction(client, "dashboard-ext-toggle-widget", ["seq": sequence]) }
            Button("Move widget forward") { sendGlassAction(client, "dashboard-ext-move-widget", ["seq": sequence, "forward": true]) }
            Button("Move widget back") { sendGlassAction(client, "dashboard-ext-move-widget", ["seq": sequence, "forward": false]) }
            TextField("Custom widget name", text: $name)
            Toggle("Compact widget", isOn: $mini)
            Stepper("X: \(x)", value: $x, in: 0...255)
            Stepper("Y: \(y)", value: $y, in: 0...255)
            Stepper("Height: \(height)", value: $height, in: 1...255)
            Stepper("Length: \(length)", value: $length, in: 1...255)
            Button("Set custom widget") { sendGlassAction(client, "dashboard-ext-set-user-ext", ["name": name, "mini": mini, "layoutX": x, "layoutY": y, "layoutHeight": height, "layoutLength": length]) }
                .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Preview layout") { sendGlassAction(client, "preview-dashboard-ext-layout") }
            Button("Upload layout") { sendGlassAction(client, "upload-dashboard-ext-layout") }
            Button("Request sync information") { sendGlassAction(client, "request-sync-info") }
            TextField("Menu item name", text: $menuName)
            Button("Send one menu item") { sendGlassAction(client, "push-menu-info", ["items": [["itemName": menuName, "itemType": 0, "iconNum": 0, "itemAppId": 0]]]) }
                .disabled(menuName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Stepper("Onboarding process: \(processID)", value: $processID, in: 0...4)
            Button("Send onboarding process") { sendGlassAction(client, "send-onboarding", ["processId": processID]) }
            Stepper("Sample steps: \(steps)", value: $steps, in: 0...100000, step: 100)
            Stepper("Sample heart rate: \(heartRate)", value: $heartRate, in: 0...250)
            Stepper("Sample calories: \(calories)", value: $calories, in: 0...10000, step: 10)
            Stepper("Sample oxygen: \(oxygen)", value: $oxygen, in: 0...100)
            Stepper("Sample HRV: \(hrv)", value: $hrv, in: 0...250)
            Button("Send sample health snapshot") { sendGlassAction(client, "push-health-snapshot", ["steps": steps, "heartRate": heartRate, "calories": calories, "spo2": oxygen, "hrv": hrv]) }
            if let error = client.error { Text(error).foregroundStyle(.red) }
            Text("Edits and uploads are requests. Inspect the returned layout and transfer status before assuming they were applied.").font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct TranslatePairSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @SwiftUI.AppStorage("translateLanguagePair") private var pair = "en-ja"
    @SwiftUI.AppStorage("translateUseAudio") private var useAudio = true
    @State private var draft = ""
    var body: some View {
        Section("Glasses language pair") {
            TextField("Language pair, for example en-ja", text: $draft).textInputAutocapitalization(.never).autocorrectionDisabled()
            LabeledContent("Saved pair", value: pair)
            Toggle("Use audio", isOn: $useAudio)
            Button("Save language pair") {
                pair = draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "en-ja" : draft.trimmingCharacters(in: .whitespacesAndNewlines)
                sendGlassAction(client, "translate-set-language-pair", ["languagePair": pair, "useAudio": useAudio])
            }
                .accessibilityIdentifier("action-glassapps-g2-translate-set-language-pair")
            let state = client.snapshot.translation
            LabeledContent("Session", value: state.active ? (state.paused ? "Paused" : "Active") : "Inactive")
            LabeledContent("SDK language pair", value: state.languagePair)
            if let source = state.lastSource { Text("Source: \(source)") }
            if let target = state.lastTarget { Text("Translation: \(target)") }
            if let error = state.error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("The pair is saved on this phone and sent to the shared session. Check the device response before assuming it was applied.").font(.footnote).foregroundStyle(.secondary)
        }.onAppear { draft = pair }
    }
}

