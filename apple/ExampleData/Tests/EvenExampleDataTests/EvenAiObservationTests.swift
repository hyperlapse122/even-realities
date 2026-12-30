import XCTest
import EvenExampleData

@MainActor
final class EvenAiObservationTests: XCTestCase {
    func testWakeVadAndExitComeFromDevicePackets() throws {
        let state = EvenAiObservation()
        XCTAssertFalse(state.active)
        XCTAssertEqual(try state.observe(json: #"{"commandId":1,"sessionId":42,"ctrl":{"status":1,"errorCode":0}}"#, generation: 3), .wake)
        XCTAssertTrue(state.active)
        XCTAssertEqual(state.sessionID, 42)
        XCTAssertEqual(try state.observe(json: #"{"commandId":2,"vad":{"vadStatus":1,"errorCode":0}}"#, generation: 3), .speechStart)
        XCTAssertEqual(try state.observe(json: #"{"commandId":2,"vad":{"vadStatus":2,"errorCode":0}}"#, generation: 3), .speechEnd)
        XCTAssertNil(try state.observe(json: #"{"commandId":1,"ctrl":{"status":3,"errorCode":0}}"#, generation: 2))
        XCTAssertTrue(state.active, "An earlier connection must not end the current session")
        XCTAssertEqual(try state.observe(json: #"{"commandId":1,"ctrl":{"status":3,"errorCode":0}}"#, generation: 3), .exit)
        XCTAssertFalse(state.active)
    }

    func testErrorsDoNotMarkWakeOrVoiceActivitySuccessful() throws {
        let state = EvenAiObservation()
        XCTAssertNil(try state.observe(json: #"{"commandId":1,"ctrl":{"status":1,"errorCode":7}}"#, generation: 1))
        XCTAssertFalse(state.active)
        XCTAssertNotNil(state.error)
        XCTAssertNil(try state.observe(json: #"{"commandId":2,"vad":{"vadStatus":2,"errorCode":9}}"#, generation: 1))
        XCTAssertNotNil(state.error)
    }

    func testVoiceSwitchUsesDeviceInvertedConvention() throws {
        let state = EvenAiObservation()
        try state.observe(json: #"{"commandId":1,"config":{"voiceSwitch":0}}"#, generation: 1)
        XCTAssertEqual(state.voiceEnabled, true)
        try state.observe(json: #"{"commandId":1,"config":{"voiceSwitch":1}}"#, generation: 1)
        XCTAssertEqual(state.voiceEnabled, false)
        try state.observe(json: #"{"commandId":10,"config":{"streamSpeed":30}}"#, generation: 1)
        XCTAssertEqual(state.voiceEnabled, true, "The glasses leave a zero out")
    }

    func testObservedAgentsAndSkillActionsAreNotFabricated() throws {
        let state = EvenAiObservation()
        let json = #"{"commandId":9,"agentMenu":{"currentAgentId":2,"items":[{"agentId":2,"name":"Guide"}]},"skill":{"skillInstanceId":1001,"skillId":4,"text":"Choose","actionUi":{"primaryText":"Options","actions":[{"actionId":7,"text":"Confirm"}]}}}"#
        try state.observe(json: json, generation: 1)
        XCTAssertEqual(state.agents.first?.name, "Guide")
        XCTAssertEqual(state.currentAgentID, 2)
        XCTAssertEqual(state.skill?.instanceID, 1001)
        XCTAssertEqual(state.skill?.actions.first?.id, 7)
        XCTAssertEqual(state.skill?.active, true)
        try state.observe(json: #"{"commandId":10,"event":{"skillAction":{"skillInstanceId":1001,"selectedActionIds":[7]}}}"#, generation: 1)
        XCTAssertEqual(state.skill?.active, false)
        XCTAssertEqual(state.skill?.selectedIDs, [7])
    }

    func testSkillSelectionFollowsTheDeviceLimits() throws {
        func skill(_ ui: String) throws -> EvenAiObservedSkill {
            let state = EvenAiObservation()
            try state.observe(json: #"{"commandId":9,"skill":{"skillInstanceId":1,"skillId":4,"actionUi":{\#(ui),"actions":[{"actionId":1,"text":"A"},{"actionId":2,"text":"B"},{"actionId":3,"text":"C"}]}}}"#, generation: 1)
            return try XCTUnwrap(state.skill)
        }
        let single = try skill(#""focusedActionId":1"#)
        XCTAssertEqual(single.defaultSelection, [1])
        XCTAssertEqual(single.toggling(2, in: [1]), [2])
        XCTAssertEqual(single.confirming([]), [1]); XCTAssertEqual(single.confirming(nil), [1])
        let multi = try skill(#""selectionMode":1,"maxSelectionCount":2,"focusedActionId":1,"selectedActionIds":[1]"#)
        XCTAssertEqual(multi.defaultSelection, [1])
        XCTAssertEqual(multi.toggling(2, in: [1]), [1, 2])
        XCTAssertEqual(multi.toggling(3, in: [1, 2]), [2, 3])
        XCTAssertEqual(multi.toggling(1, in: [1, 3]), [3])
        XCTAssertEqual(multi.confirming([1, 3]), [1, 3])
        let cleared = try skill(#""selectionMode":1,"maxSelectionCount":2,"focusedActionId":3,"selectedActionIds":[1]"#)
        XCTAssertEqual(cleared.confirming(nil), [1]); XCTAssertEqual(cleared.confirming([]), [3])
        let unlimited = try skill(#""selectionMode":1,"maxSelectionCount":0"#)
        XCTAssertEqual(unlimited.toggling(2, in: []), [2]); XCTAssertEqual(unlimited.confirming([]), [])
    }

    func testHistoryAcceptsOnlyMatchingRequestAndConnection() throws {
        let state = EvenAiObservation()
        state.expectHistory(requestID: 4, direction: 1, generation: 9)
        let unrelated = #"{"commandId":9,"history":{"pageItem":{"requestId":5,"direction":1,"itemIndex":0,"record":{"ask":{"text":"Wrong"}}}}}"#
        try state.observe(json: unrelated, generation: 9)
        XCTAssertTrue(state.deviceHistory.isEmpty)
        let related = #"{"commandId":9,"history":{"pageItem":{"requestId":4,"direction":1,"itemIndex":0,"record":{"createdAtUtcS":100,"ask":{"text":"Question"},"reply":{"text":"Answer"}}}}}"#
        try state.observe(json: related, generation: 9)
        XCTAssertEqual(state.deviceHistory.first?.question, "Question")
        XCTAssertEqual(state.deviceHistory.first?.answer, "Answer")
        let end = #"{"commandId":9,"history":{"pageEnd":{"requestId":4,"direction":1,"itemCount":1,"status":0}}}"#
        try state.observe(json: end, generation: 9)
        XCTAssertEqual(state.historySummary, "Page ended: 1 records, status 0.")
    }

    func testHistoryExpiresOnlyWhileItsAnswerIsMissing() throws {
        let state = EvenAiObservation()
        state.expectHistory(requestID: 4, direction: 1, generation: 9)
        state.expireHistory(requestID: 3)
        XCTAssertEqual(state.historySummary, "History request queued.")
        state.expireHistory(requestID: 4)
        XCTAssertEqual(state.historySummary, "The history request timed out. The glasses sent no answer.")
        state.expectHistory(requestID: 5, direction: 1, generation: 9)
        try state.observe(json: #"{"commandId":9,"history":{"pageEnd":{"requestId":5,"direction":1,"itemCount":0,"status":0}}}"#, generation: 9)
        state.expireHistory(requestID: 5)
        XCTAssertEqual(state.historySummary, "Page ended: 0 records, status 0.")
    }

    func testAgentSwitchIgnoresUnmatchedResponse() throws {
        let state = EvenAiObservation()
        state.expectAgentSwitch(requestID: 10, generation: 3)
        try state.observe(json: #"{"commandId":1,"agentSwitchResponse":{"requestId":11,"result":0,"currentAgentId":2}}"#, generation: 3)
        XCTAssertTrue(state.agentSwitchPending)
        XCTAssertNil(state.currentAgentID)
        try state.observe(json: #"{"commandId":1,"agentSwitchResponse":{"requestId":10,"result":0,"currentAgentId":2}}"#, generation: 3)
        XCTAssertFalse(state.agentSwitchPending)
        XCTAssertEqual(state.currentAgentID, 2)
    }
}
