import XCTest
import EvenExampleData

final class TelepromptTests: XCTestCase {
    // Port of local-engine.test.ts:104–122; verifies source page boundaries and keys.
    func testCustomScriptPagesMatchOriginal() {
        let script = TelepromptScript.custom(title: "Launch script", body: "one\ntwo\nthree\nfour\nfive\nsix\nseven\neight\nnine")
        XCTAssertEqual(script.id, "custom")
        XCTAssertEqual(script.pages.map(\.key), ["teleprompt:custom:page:0", "teleprompt:custom:page:1", "teleprompt:custom:page:2"])
        XCTAssertEqual(script.pages.map(\.lineCount), [4, 4, 1])
        XCTAssertEqual(script.pages[2].text, "nine")
    }

    func testCustomScriptDefaultsAreExplicit() {
        let script = TelepromptScript.custom(title: "  ", body: "  ")
        XCTAssertEqual(script.title, "Custom script")
        XCTAssertEqual(script.body, "No teleprompt content to display.")
    }
}
