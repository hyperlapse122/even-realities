import Foundation
import Combine

public enum EvenAiSignal: Equatable {
    case wake, exit, speechStart, speechEnd, speechTimeout
    case historyRequested(requestID: UInt32, direction: UInt32, anchorID: UInt64, maxRecords: UInt32)
}

public struct EvenAiHistoryRecord: Identifiable, Equatable {
    public let id: String
    public let question: String
    public let answer: String
    public let createdAt: Int64?
}

public struct EvenAiAgent: Identifiable, Equatable {
    public let id: UInt32
    public let name: String
}

public struct EvenAiSkillAction: Identifiable, Equatable {
    public let id: UInt32
    public let text: String
}

public struct EvenAiObservedSkill: Equatable {
    public let instanceID: UInt32
    public let skillID: UInt32
    public let text: String
    public let title: String
    public let subtitle: String
    public let actions: [EvenAiSkillAction]
    public let selectionMode: UInt32
    public let focusedID: UInt32
    public let maximumSelections: UInt32
    public let selectedIDs: [UInt32]
    public let textFinished: Bool
    public let active: Bool

    public var defaultSelection: [UInt32] { !selectedIDs.isEmpty ? selectedIDs : focusedID == 0 ? [] : [focusedID] }
    /// The actions to confirm: the chosen ones, or the focused one after the user cleared the choice. `nil` means untouched.
    public func confirming(_ current: [UInt32]?) -> [UInt32] {
        guard let current else { return defaultSelection }
        return !current.isEmpty ? current : focusedID == 0 ? [] : [focusedID]
    }
    public func toggling(_ id: UInt32, in current: [UInt32]) -> [UInt32] {
        guard selectionMode != 0 || maximumSelections > 1 else { return [id] }
        var next = current
        if let index = next.firstIndex(of: id) { next.remove(at: index) } else { next.append(id) }
        if maximumSelections > 0 && next.count > Int(maximumSelections) { next.removeFirst(next.count - Int(maximumSelections)) }
        return next
    }
}

/// State is updated from decoded device packets only; local requests are not acknowledgements.
@MainActor
public final class EvenAiObservation: ObservableObject {
    @Published public private(set) var active = false
    @Published public private(set) var sessionID: UInt32 = 1
    @Published public private(set) var lastCommand: UInt32?
    @Published public private(set) var lastQuestion: String?
    @Published public private(set) var lastReply: String?
    @Published public private(set) var voiceEnabled: Bool?
    @Published public private(set) var agents: [EvenAiAgent] = []
    @Published public private(set) var currentAgentID: UInt32?
    @Published public private(set) var agentSwitchPending = false
    @Published public private(set) var skill: EvenAiObservedSkill?
    @Published public private(set) var error: String?
    @Published public private(set) var historySummary: String?
    @Published public private(set) var deviceHistory: [EvenAiHistoryRecord] = []
    private var generation: UInt64?
    private var pendingHistory: (requestID: UInt32, direction: UInt32, generation: UInt64, sessionID: UInt32)?
    private var pendingAgent: (requestID: UInt32, generation: UInt64, sessionID: UInt32)?

    public init() {}

    public func reset() {
        active = false; sessionID = 1; lastCommand = nil; lastQuestion = nil; lastReply = nil
        voiceEnabled = nil; agents = []; currentAgentID = nil; skill = nil; error = nil; historySummary = nil; deviceHistory = []
        pendingHistory = nil; pendingAgent = nil; agentSwitchPending = false
        generation = nil
    }

    public func expectHistory(requestID: UInt32, direction: UInt32, generation: UInt64) {
        if self.generation != generation { reset(); self.generation = generation }
        pendingHistory = (requestID, direction, generation, sessionID)
        historySummary = "History request queued."
    }

    /// Firmware without stored conversations never answers a history request.
    public func expireHistory(requestID: UInt32) {
        guard pendingHistory?.requestID == requestID else { return }
        pendingHistory = nil
        historySummary = "The history request timed out. The glasses sent no answer."
    }

    public func expectAgentSwitch(requestID: UInt32, generation: UInt64) {
        if self.generation != generation { reset(); self.generation = generation }
        pendingAgent = (requestID, generation, sessionID)
        agentSwitchPending = true
    }

    public func expireAgentSwitch(requestID: UInt32) {
        guard pendingAgent?.requestID == requestID else { return }
        pendingAgent = nil; agentSwitchPending = false
        error = "Timed out waiting for the device agent response."
    }

    public func clearError() { error = nil }

    @discardableResult
    public func observe(json: String, generation incomingGeneration: UInt64) throws -> EvenAiSignal? {
        let packet = try JSONDecoder().decode(Packet.self, from: Data(json.utf8))
        if let generation, incomingGeneration < generation { return nil }
        if generation != incomingGeneration { reset(); generation = incomingGeneration }
        lastCommand = packet.commandId
        if let session = packet.sessionId, session != 0 { sessionID = session }
        if let code = packet.commError, code != 0 { error = "Device reported Even AI error \(code)." }
        if let ctrl = packet.ctrl, let code = ctrl.errorCode, code != 0 { error = "Device reported control error \(code)." }
        if let vad = packet.vad, let code = vad.errorCode, code != 0 { error = "Device reported voice activity error \(code)." }
        if let text = packet.ask?.text { lastQuestion = text }
        if let text = packet.reply?.text { lastReply = text }
        // The glasses leave a zero out, and zero is on.
        if let config = packet.config { voiceEnabled = (config.voiceSwitch ?? 0) == 0 }
        if let menu = packet.agentMenu {
            agents = (menu.items ?? []).compactMap { item in
                guard let id = item.agentId, let name = item.name else { return nil }
                return EvenAiAgent(id: id, name: name)
            }
            currentAgentID = menu.currentAgentId
        }
        if let response = packet.agentSwitchResponse, let pending = pendingAgent,
           response.requestId == pending.requestID, incomingGeneration == pending.generation,
           packet.sessionId == nil || packet.sessionId == 0 || packet.sessionId == pending.sessionID {
            if (response.result ?? 0) == 0 { currentAgentID = response.currentAgentId }
            else { error = "Device rejected agent switch (\(response.result ?? 0))." }
            pendingAgent = nil; agentSwitchPending = false
        }
        if let observed = packet.skill, let instance = observed.skillInstanceId, let id = observed.skillId {
            let ui = observed.actionUi
            skill = EvenAiObservedSkill(instanceID: instance, skillID: id, text: observed.text ?? "", title: ui?.primaryText ?? "", subtitle: ui?.secondaryText ?? "", actions: (ui?.actions ?? []).compactMap { action in
                guard let id = action.actionId, let text = action.text else { return nil }
                return EvenAiSkillAction(id: id, text: text)
            }, selectionMode: ui?.selectionMode ?? 0, focusedID: ui?.focusedActionId ?? 0, maximumSelections: ui?.maxSelectionCount ?? 0, selectedIDs: ui?.selectedActionIds ?? [], textFinished: (observed.fTextEnd ?? 0) != 0, active: true)
        }
        if let event = packet.event, (event.errorCode ?? 0) == 0, let current = skill {
            let instance = event.skillAction?.skillInstanceId ?? event.skillActionCancel?.skillInstanceId ?? event.skillActionConfirmTimeout?.skillInstanceId
            if instance == current.instanceID {
                skill = EvenAiObservedSkill(instanceID: current.instanceID, skillID: current.skillID, text: current.text, title: current.title, subtitle: current.subtitle, actions: current.actions, selectionMode: current.selectionMode, focusedID: current.focusedID, maximumSelections: current.maximumSelections, selectedIDs: event.skillAction?.selectedActionIds ?? current.selectedIDs, textFinished: current.textFinished, active: false)
            }
        }
        if let history = packet.history {
            if let request = history.pageRequest, let requestID = request.requestId,
               let direction = request.direction, let anchor = request.anchorId, let maximum = request.maxRecords {
                historySummary = "The glasses requested local history."
                return .historyRequested(requestID: requestID, direction: direction, anchorID: anchor, maxRecords: maximum)
            }
            if let item = history.pageItem, let pending = pendingHistory,
               item.requestId == pending.requestID, item.direction == pending.direction,
               incomingGeneration == pending.generation,
               packet.sessionId == nil || packet.sessionId == 0 || packet.sessionId == pending.sessionID {
                if let record = item.record {
                    let value = EvenAiHistoryRecord(id: "\(pending.requestID):\(item.itemIndex ?? 0)", question: record.ask?.text ?? "", answer: record.reply?.text ?? "", createdAt: record.createdAtUtcS)
                    deviceHistory.removeAll { $0.id == value.id }; deviceHistory.append(value)
                }
                historySummary = "Received history item \(item.itemIndex ?? 0)."
            }
            if let end = history.pageEnd, let pending = pendingHistory,
               end.requestId == pending.requestID, end.direction == pending.direction,
               incomingGeneration == pending.generation,
               packet.sessionId == nil || packet.sessionId == 0 || packet.sessionId == pending.sessionID {
                historySummary = "Page ended: \(end.itemCount ?? 0) records, status \(end.status ?? 0)."
                if let status = end.status, status != 0 { error = "Device history returned status \(status)." }
                pendingHistory = nil
            }
        }
        if let ctrl = packet.ctrl, (ctrl.errorCode ?? 0) == 0 {
            switch ctrl.status {
            case 1: active = true; return .wake
            case 3, 4: active = false; return .exit
            default: break
            }
        }
        if let vad = packet.vad, (vad.errorCode ?? 0) == 0 {
            switch vad.vadStatus { case 1: return .speechStart; case 2: return .speechEnd; case 3: return .speechTimeout; default: break }
        }
        return nil
    }
}

private struct Packet: Decodable {
    let commandId: UInt32
    let sessionId: UInt32?
    let commError: UInt32?
    let ctrl: Control?
    let vad: Vad?
    let ask: TextInfo?
    let reply: TextInfo?
    let config: Config?
    let agentMenu: AgentMenu?
    let agentSwitchResponse: AgentSwitchResponse?
    let event: EventInfo?
    let skill: Skill?
    let history: History?
}
private struct Control: Decodable { let status: UInt32?; let errorCode: UInt32? }
private struct Vad: Decodable { let vadStatus: UInt32?; let errorCode: UInt32? }
private struct TextInfo: Decodable { let text: String? }
private struct Config: Decodable { let voiceSwitch: UInt32? }
private struct AgentMenu: Decodable { let currentAgentId: UInt32?; let items: [AgentItem]? }
private struct AgentItem: Decodable { let agentId: UInt32?; let name: String? }
private struct AgentSwitchResponse: Decodable { let requestId: UInt32?; let result: UInt32?; let currentAgentId: UInt32? }
private struct EventInfo: Decodable { let errorCode: UInt32?; let skillAction: SkillActionEvent?; let skillActionCancel: SkillInstanceEvent?; let skillActionConfirmTimeout: SkillInstanceEvent? }
private struct SkillActionEvent: Decodable { let skillInstanceId: UInt32?; let selectedActionIds: [UInt32]? }
private struct SkillInstanceEvent: Decodable { let skillInstanceId: UInt32? }
private struct Skill: Decodable { let skillInstanceId: UInt32?; let skillId: UInt32?; let text: String?; let fTextEnd: UInt32?; let actionUi: ActionUI? }
private struct ActionUI: Decodable { let primaryText: String?; let secondaryText: String?; let actions: [Action]?; let selectionMode: UInt32?; let focusedActionId: UInt32?; let maxSelectionCount: UInt32?; let selectedActionIds: [UInt32]? }
private struct Action: Decodable { let actionId: UInt32?; let text: String? }
private struct History: Decodable { let pageRequest: PageRequest?; let pageItem: PageItem?; let pageEnd: PageEnd? }
private struct PageRequest: Decodable { let requestId: UInt32?; let direction: UInt32?; let anchorId: UInt64?; let maxRecords: UInt32? }
private struct PageItem: Decodable { let requestId: UInt32?; let direction: UInt32?; let itemIndex: UInt32?; let record: HistoryRecord? }
private struct HistoryRecord: Decodable { let createdAtUtcS: Int64?; let ask: TextInfo?; let reply: TextInfo? }
private struct PageEnd: Decodable { let requestId: UInt32?; let direction: UInt32?; let itemCount: UInt32?; let status: UInt32? }
