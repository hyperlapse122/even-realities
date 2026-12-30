import XCTest
@testable import EvenRealitiesExample

final class FormatDraftTests: XCTestCase {
    func testUnknownObservedValuesArePreservedAndEditedFieldsWin() {
        var draft = FormatDraft()
        XCTAssertEqual(draft.current("unitFormat", observed: 44), 44)
        draft.values["unitFormat"] = 1
        XCTAssertEqual(draft.current("unitFormat", observed: 44), 1)
        XCTAssertEqual(draft.current("distanceUnit", observed: 45), 45)
        XCTAssertEqual(draft.completeValues(fields: ["unitFormat", "distanceUnit"], observed: ["unitFormat": 44, "distanceUnit": 45]), ["unitFormat": 1, "distanceUnit": 45])
        XCTAssertNil(draft.completeValues(fields: ["unitFormat", "temperatureUnit"], observed: ["unitFormat": 44]))
    }
    func testAcknowledgementRemovesOnlyFieldsActuallyConfirmed() {
        var draft = FormatDraft(values: ["unitFormat": 1, "distanceUnit": 2])
        draft.acknowledge(observed: ["unitFormat": 1, "distanceUnit": 0])
        XCTAssertNil(draft.values["unitFormat"])
        XCTAssertEqual(draft.values["distanceUnit"], 2)
    }
}
