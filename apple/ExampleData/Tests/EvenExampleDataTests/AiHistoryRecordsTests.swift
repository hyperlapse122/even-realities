import XCTest
import EvenExampleData

final class AiHistoryRecordsTests: XCTestCase {
    private func packet(reply: Int, created: Int, title: String) -> String {
        #"{"history":{"pageItem":{"requestId":1,"direction":2,"topic":{"topicId":5,"anchorId":6,"title":"\#(title)"},"record":{"createdAtUtcS":\#(created),"ask":{"id":\#(reply - 1),"text":"Q"},"reply":{"id":\#(reply),"text":"A"},"skill":{"skillId":7,"skillInstanceId":3},"agentSwitchInfo":{"primaryText":"Helper"}}}}}"#
    }

    func testNewestFirstAndRepeatedRecordsAreReplaced() {
        let records = AiHistoryRecord.list(packets: [packet(reply: 2, created: 100, title: "Old"), packet(reply: 4, created: 200, title: "New"),
                                                     packet(reply: 2, created: 100, title: "Old again"), "not json"])
        XCTAssertEqual(records.map(\.stableID), [4, 2])
        XCTAssertEqual(records.last?.topic, "Old again")
        XCTAssertEqual(records.first?.skill, "Quicklist")
        XCTAssertEqual(records.first?.agent, "Helper")
        XCTAssertEqual(records.first?.direction, "Older")
        XCTAssertEqual(records.first?.anchorID, 6)
    }

    func testRecordsBeyondDoublePrecisionStayDistinct() {
        let records = AiHistoryRecord.list(packets: [packet(reply: 9_007_199_254_740_995, created: 1, title: "First"), packet(reply: 9_007_199_254_740_996, created: 1, title: "Second")])
        XCTAssertEqual(records.first { $0.id == "9007199254740995:1" }?.topic, "First")
        XCTAssertEqual(records.first { $0.id == "9007199254740996:1" }?.topic, "Second")
        XCTAssertNil(records.first { $0.id == "missing" })
    }

    func testMissingReplyUsesTheNextIDAndMissingTextStaysMissing() {
        let records = AiHistoryRecord.list(packets: [#"{"history":{"pageItem":{"direction":1,"record":{"createdAtUtcS":9,"ask":{"id":7},"prompt":{"text":"Prompt"}}}}}"#])
        XCTAssertEqual(records.first?.stableID, 8)
        XCTAssertEqual(records.first?.question, "Prompt")
        XCTAssertNil(records.first?.reply)
    }
}
