import XCTest
import EvenRealitiesTesting

final class BridgeControlTests: XCTestCase {
    func testControlReadsFirmwareBackedSession() async throws {
        let environment = ProcessInfo.processInfo.environment
        guard let address = environment["EVEN_TEST_CONTROL_URL"], let url = URL(string: address),
              let token = environment["EVEN_TEST_CONTROL_TOKEN"], !token.isEmpty else {
            throw XCTSkip("Start even-test-host and pass its control URL and token to the test scheme.")
        }
        let control = EmulatorControl(url: url, token: token)
        let value = try await control.command("status")
        guard case .object(let state) = value else { return XCTFail("Expected emulator status") }
        XCTAssertEqual(state["backend"], .string("renode"))
        XCTAssertEqual(state["executes_firmware"], .bool(true))
    }
}
