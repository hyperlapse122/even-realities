import SwiftUI
import EvenRealities
import EvenExampleData

struct EvenAiControlSection: View {
    @ObservedObject var controller: EvenAiController
    @ObservedObject var observation: EvenAiObservation
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var history: AssistantHistory
    @SwiftUI.AppStorage("aiSpeechSource") private var speechSource = "apple"
    @State private var skillID: UInt32 = 1
    @State private var skillInstance: UInt32 = 1000
    @StateObject private var demo = EvenAiObservation()
    @State private var demoGeneration: UInt64?
    @State private var selected: [UInt32: [UInt32]] = [:]
    @State private var suggestion: UInt32 = 1
    @State private var anchor = "0"
    @State private var requestID: UInt32 = 0
    @State private var inputError: String?

    private var ready: Bool { client.snapshot.links.contains { $0.role == .g2Right && $0.phase == .ready } }

    var body: some View {
        Section("Even AI session") {
            LabeledContent("Right lens", value: ready ? "Ready" : "Not connected")
            LabeledContent("Session", value: observation.active ? "Wake observed" : "Not active")
            LabeledContent("Status", value: controller.status)
            LabeledContent("Session ID", value: "\(observation.sessionID)")
            if let command = observation.lastCommand { LabeledContent("Last device command", value: "\(command)") }
            Picker("Speech transcription", selection: $speechSource) {
                Text("Apple on device").tag("apple")
                Text("Local host bridge").tag("host")
                Text("Off").tag("off")
            }
            if speechSource == "host" { Text("Glasses audio is sent to the local speech bridge on port 17865.").font(.footnote).foregroundStyle(.secondary) }
            if controller.transcribing { ProgressView("Transcribing glasses audio…"); Button("Cancel transcription") { controller.cancelWork() } }
            Button(observation.voiceEnabled == true ? "Disable wake word" : "Enable wake word") {
                controller.send("action.ai.g2-even-ai-set-voice-wake", fields: ["enable": observation.voiceEnabled != true])
            }.disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-set-voice-wake")
            if let enabled = observation.voiceEnabled { LabeledContent("Wake word from device", value: enabled ? "On" : "Off") }
            Button("Try Hey Even") { controller.send("action.ai.g2-even-ai-simulate-hey-even") }
                .disabled(!ready || controller.renode || observation.active)
                .accessibilityIdentifier("action-ai-g2-even-ai-simulate-hey-even")
            if controller.renode { Text("Use the emulator's Hey Even input to start a firmware session.").font(.footnote).foregroundStyle(.secondary) }
            Button("Send scroll event") { controller.send("action.ai.g2-even-ai-send-event", fields: ["event": 1]) }
                .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-send-event")
            Button("End session") { controller.send("action.ai.g2-even-ai-exit") }
                .disabled(!ready || !observation.active).accessibilityIdentifier("action-ai-g2-even-ai-exit")
            Button("Cancel pending question") {
                controller.cancelWork()
                controller.send("action.ai.g2-even-ai-cancel-ask")
            }.disabled(!ready)
            if let error = controller.error ?? observation.error { Text(error).foregroundStyle(.red) }
        }
        .onReceive(client.$snapshot) { snapshot in
            let generation = snapshot.links.first(where: { $0.role == .g2Right && $0.phase == .ready })?.generation
            if generation != demoGeneration { demo.reset(); selected.removeAll(); demoGeneration = generation }
        }
        Section("AI agents") {
            let agents = observation.agents.isEmpty ? demo.agents : observation.agents
            if agents.isEmpty { Text("No device agent menu received.").foregroundStyle(.secondary) }
            if observation.agents.isEmpty && !demo.agents.isEmpty { Text("Demo menu requested; device selection is not yet confirmed.").font(.caption).foregroundStyle(.secondary) }
            ForEach(agents) { agent in
                Button(agent.name) { controller.selectAgent(id: agent.id, name: agent.name) }
                    .disabled(!ready || observation.agentSwitchPending)
                    .accessibilityIdentifier("action-ai-g2-even-ai-select-agent-\(agent.id)")
                if observation.currentAgentID == agent.id { Text("Selected by device").font(.caption).foregroundStyle(.secondary) }
            }
            if observation.agentSwitchPending { ProgressView("Waiting for device agent response…") }
            Button("Send demo agent menu") {
                let action = "action.ai.g2-even-ai-send-agent-menu"
                if controller.send(action) { loadDemo(action, fields: [:]) }
            }
                .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-send-agent-menu")
            Button("Send home screen") { controller.send("action.ai.g2-even-ai-home") }
                .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-home")
            if let inputError { Text(inputError).foregroundStyle(.red) }
        }
        Section("Skills") {
            Picker("Demo skill", selection: $skillID) {
                Text("Brightness").tag(UInt32(1)); Text("Translate").tag(UInt32(2))
                Text("Quicklist").tag(UInt32(7)); Text("Notes").tag(UInt32(9)); Text("Calendar").tag(UInt32(10))
            }
            Button("Send demo skill") {
                skillInstance = skillInstance == UInt32.max ? 1000 : skillInstance + 1
                let action = "action.ai.g2-even-ai-send-demo-skill"
                let fields: [String: Any] = ["skillId": skillID, "instanceId": skillInstance]
                if controller.send(action, fields: fields) { loadDemo(action, fields: fields) }
            }
                .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-send-demo-skill")
            if let skill = observation.skill ?? demo.skill {
                if observation.skill == nil { Text("Locally requested demo; device state is not yet confirmed.").font(.caption).foregroundStyle(.secondary) }
                Text("Skill \(skill.skillID), instance \(skill.instanceID)").font(.headline)
                if !skill.active { Text("This skill has ended.").font(.caption).foregroundStyle(.secondary) }
                if !skill.title.isEmpty { Text(skill.title) }
                if !skill.subtitle.isEmpty { Text(skill.subtitle).foregroundStyle(.secondary) }
                if !skill.text.isEmpty { Text(skill.text) }
                ForEach(skill.actions) { action in
                    let chosen = selected[skill.instanceID] ?? skill.defaultSelection
                    Button { selected[skill.instanceID] = skill.toggling(action.id, in: chosen) } label: {
                        Label(action.text, systemImage: chosen.contains(action.id) ? "checkmark.circle.fill" : "circle")
                    }.disabled(!ready || !skill.active)
                }
                Button("Confirm selected actions") {
                    controller.send("action.ai.g2-even-ai-confirm-skill", fields: ["instanceId": skill.instanceID, "selectedActionIds": selected[skill.instanceID] ?? skill.defaultSelection])
                }.disabled(!ready || !skill.active).accessibilityIdentifier("action-ai-g2-even-ai-confirm-skill")
                Button("Cancel selection") { controller.send("action.ai.g2-even-ai-cancel-skill", fields: ["instanceId": skill.instanceID]) }
                    .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-cancel-skill")
                Button("Simulate timeout") { controller.send("action.ai.g2-even-ai-skill-timeout", fields: ["instanceId": skill.instanceID]) }
                    .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-skill-timeout")
            } else { Text("No skill received from the device.").foregroundStyle(.secondary) }
            Stepper("Suggestion ID: \(suggestion)", value: $suggestion, in: 1...255)
            Button("Confirm suggestion") { controller.send("action.ai.g2-even-ai-suggestion-confirm", fields: ["suggestionId": suggestion]) }
                .disabled(!ready).accessibilityIdentifier("action-ai-g2-even-ai-suggestion-confirm")
        }
        Section("Glasses conversation history") {
            if let summary = observation.historySummary { Text(summary) }
            ForEach(observation.deviceHistory) { turn in
                DisclosureGroup(turn.question.isEmpty ? "History item" : turn.question) {
                    Text(turn.answer).textSelection(.enabled)
                    if let created = turn.createdAt { Text(Date(timeIntervalSince1970: TimeInterval(created)), style: .date).font(.caption) }
                }
            }
            TextField("History anchor ID", text: $anchor).keyboardType(.numberPad)
            Button("Request latest") { requestHistory(1) }.disabled(!ready)
                .accessibilityIdentifier("action-ai-g2-even-ai-request-history")
            Button("Request older") { requestHistory(2) }.disabled(!ready)
            Button("Request newer") { requestHistory(3) }.disabled(!ready)
            Button("Send local history to glasses") { serveHistory() }.disabled(!ready)
                .accessibilityIdentifier("action-ai-g2-even-ai-serve-local-history")
            if let inputError { Text(inputError).foregroundStyle(.red) }
            Text("Requests are queued; device history is shown only after it is received.").font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func nextRequest() -> UInt32 { requestID = requestID == UInt32.max ? 1 : requestID + 1; return requestID }
    private func loadDemo(_ action: String, fields: [String: Any]) {
        do {
            let bytes = try JSONSerialization.data(withJSONObject: fields)
            guard let payload = String(data: bytes, encoding: .utf8) else { throw CocoaError(.coderInvalidValue) }
            let json = try evenAiDemoPacket(actionId: action, payloadJson: payload)
            try demo.observe(json: json, generation: 1)
            inputError = nil
        } catch { inputError = "Could not prepare the demo: \(error.localizedDescription)" }
    }
    private func requestHistory(_ direction: UInt32) {
        guard let id = UInt64(anchor) else { inputError = "Enter a valid nonnegative anchor ID."; return }
        inputError = nil
        controller.requestHistory(requestID: nextRequest(), direction: direction, anchorID: id)
    }
    private func serveHistory() {
        controller.serveHistory(requestID: nextRequest(), direction: 1, anchorID: 0, maxRecords: 20)
    }
}
