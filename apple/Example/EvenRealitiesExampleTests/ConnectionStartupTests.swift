import XCTest
import EvenRealities
@testable import EvenRealitiesExample

@MainActor
final class ConnectionStartupTests: XCTestCase {
    func testHardwareFactoryOnlyRunsWhenPolicySelectsHardware() {
        let hardware = selectConnectionFromEnvironment(url: "", token: "", persisted: nil)
        let invalid = selectConnectionFromEnvironment(url: "not a websocket URL", token: "", persisted: nil)
        let emulator = selectConnectionFromEnvironment(url: "ws://example.local:47811/", token: "ABCDEFGH", persisted: nil)
        var hardwareCalls = 0
        var pendingCalls = 0
        func choose(_ selection: ConnectionSelection) {
            _ = startupTransport(selection: selection, hardware: { hardwareCalls += 1; return StartupTestTransport() }, pending: { pendingCalls += 1; return StartupTestTransport() })
        }
        choose(invalid)
        XCTAssertTrue(invalid.locked)
        XCTAssertEqual(hardwareCalls, 0)
        XCTAssertEqual(pendingCalls, 1)
        choose(emulator)
        XCTAssertEqual(hardwareCalls, 0)
        XCTAssertEqual(pendingCalls, 2)
        choose(hardware)
        XCTAssertEqual(hardwareCalls, 1)
        XCTAssertEqual(pendingCalls, 2)
    }
}

@MainActor
private final class StartupTestTransport: DeviceTransport {
    var onEvent: ((TransportEvent) -> Void)?
    func startScan() async throws {}
    func stopScan() async throws {}
    func connect(_ device: Device) async throws -> GattConnection { throw TransportError.connectionClosed }
    func disconnect(_ connection: GattConnection) async throws {}
    func subscribe(_ connection: GattConnection, characteristic: String, enabled: Bool) async throws {}
    func read(_ connection: GattConnection, characteristic: String) async throws -> Data { Data() }
    func write(_ connection: GattConnection, characteristic: String, data: Data, withResponse: Bool) async throws {}
    func close() async {}
}
