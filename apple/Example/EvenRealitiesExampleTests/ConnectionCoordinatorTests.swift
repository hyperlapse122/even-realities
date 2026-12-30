import EvenRealities
import XCTest
@testable import EvenRealitiesExample

@MainActor
final class ConnectionCoordinatorTests: XCTestCase {
    func testDiscoveredEndpointSwitchSavesSelectionAndClosesPreviousClient() async throws {
        let fixture = Fixture()
        let coordinator = fixture.makeCoordinator()
        let old = coordinator.client
        let endpoint = "ws://192.168.1.21:47811/emu"
        let switchTask = try XCTUnwrap(coordinator.chooseEmulator(address: endpoint, code: "abcd-2345", discovered: true, advertisedName: "studio"))
        await switchTask.value

        XCTAssertEqual(fixture.probes.map(\.url), [endpoint])
        XCTAssertEqual(fixture.probes.map(\.token), ["ABCD2345"])
        XCTAssertEqual(fixture.emulatorURLs, [endpoint])
        XCTAssertEqual(coordinator.target, .emulator(url: endpoint, token: "ABCD2345", label: "studio", source: .mdns))
        XCTAssertEqual(decodeUserTarget(text: fixture.saved), coordinator.target)
        XCTAssertFalse(coordinator.client === old)
        XCTAssertEqual(fixture.configured, [ObjectIdentifier(old), ObjectIdentifier(coordinator.client)])
        XCTAssertEqual(fixture.hardware[0].closes, 1)
        XCTAssertEqual(fixture.emulators[0].closes, 0)
        await coordinator.client.close()
    }

    func testRestoredManualTargetSuppliesCredentialsAndCanSwitchBackToHardware() async throws {
        let fixture = Fixture(saved: manual)
        let coordinator = fixture.makeCoordinator()
        XCTAssertEqual(coordinator.target, manual)
        let initial = try XCTUnwrap(coordinator.connectInitialEmulator())
        await initial.value
        XCTAssertEqual(fixture.probes.map(\.url), ["ws://10.0.0.2:47811/"])
        XCTAssertEqual(fixture.probes.map(\.token), ["ABCD2345"])
        XCTAssertEqual(fixture.saves, 0)

        let switchTask = try XCTUnwrap(coordinator.chooseHardware())
        await switchTask.value
        XCTAssertEqual(coordinator.target, .hardware)
        XCTAssertNil(fixture.saved)
        XCTAssertEqual(fixture.emulators[0].closes, 1)
        await coordinator.client.close()
    }

    func testCancelIgnoresLateProbeSuccessAndKeepsCurrentConnection() async throws {
        let fixture = Fixture()
        let started = expectation(description: "Probe began")
        var completion: CheckedContinuation<Void, Never>?
        fixture.verify = { _, _ in
            await withCheckedContinuation { continuation in
                completion = continuation
                started.fulfill()
            }
        }
        let coordinator = fixture.makeCoordinator()
        let old = coordinator.client
        let switchTask = try XCTUnwrap(coordinator.chooseEmulator(address: "10.0.0.9", code: "ABCD2345"))
        await fulfillment(of: [started], timeout: 5)
        XCTAssertTrue(coordinator.probing)
        XCTAssertNil(coordinator.chooseHardware())
        coordinator.cancelProbe()
        completion?.resume()
        await switchTask.value

        XCTAssertFalse(coordinator.probing)
        XCTAssertTrue(coordinator.client === old)
        XCTAssertEqual(coordinator.target, .hardware)
        XCTAssertEqual(fixture.saves, 0)
        XCTAssertTrue(fixture.emulators.isEmpty)
        await coordinator.client.close()
    }

    func testRejectedProbeExplainsFailureAndRetainsCurrentClient() async throws {
        let fixture = Fixture()
        fixture.verify = { _, _ in
            throw TransportError.bridge(code: "PROBE_FAILED", message: "The bridge rejected the pairing code.")
        }
        let coordinator = fixture.makeCoordinator()
        let old = coordinator.client
        let switchTask = try XCTUnwrap(coordinator.chooseEmulator(address: "10.0.0.2", code: "ABCD2345"))
        await switchTask.value

        XCTAssertTrue(coordinator.error?.contains("The bridge rejected the pairing code.") == true)
        XCTAssertFalse(coordinator.probing)
        XCTAssertTrue(coordinator.client === old)
        XCTAssertEqual(fixture.saves, 0)
        XCTAssertTrue(fixture.emulators.isEmpty)
        await coordinator.client.close()
    }

    func testFailedSaveStillSwitchesToHardwareAndPublishesError() async throws {
        let fixture = Fixture(saved: manual)
        fixture.failWrite = true
        let coordinator = fixture.makeCoordinator()
        let initial = try XCTUnwrap(coordinator.connectInitialEmulator())
        await initial.value
        let switchTask = try XCTUnwrap(coordinator.chooseHardware())
        await switchTask.value

        XCTAssertEqual(coordinator.target, .hardware)
        XCTAssertEqual(decodeUserTarget(text: fixture.saved), manual)
        XCTAssertTrue(coordinator.error?.contains("disk full") == true)
        XCTAssertEqual(fixture.emulators[0].closes, 1)
        XCTAssertEqual(fixture.configured.count, 3)
        await coordinator.client.close()
    }

    func testBuildOverrideStartsOnlyItsOwnTargetAndRejectsSwitches() async throws {
        let fixture = Fixture(saved: manual)
        let coordinator = fixture.makeCoordinator(url: "ws://127.0.0.1:9000/", token: "build-token")
        let initial = try XCTUnwrap(coordinator.connectInitialEmulator())
        await initial.value
        let locked = coordinator.target
        let client = coordinator.client

        XCTAssertTrue(coordinator.locked)
        XCTAssertTrue(fixture.hardware.isEmpty)
        XCTAssertNil(coordinator.chooseHardware())
        XCTAssertNil(coordinator.chooseEmulator(address: "10.0.0.9", code: "ABCD2345"))
        XCTAssertEqual(fixture.probes.map(\.url), ["ws://127.0.0.1:9000/"])
        XCTAssertEqual(fixture.probes.map(\.token), ["build-token"])
        XCTAssertEqual(fixture.saves, 0)
        XCTAssertEqual(decodeUserTarget(text: fixture.saved), manual)
        XCTAssertEqual(coordinator.target, locked)
        XCTAssertTrue(coordinator.client === client)
        await coordinator.client.close()
    }

    private let manual = ConnectionTarget.emulator(url: "ws://10.0.0.2:47811/", token: "ABCD2345", label: "Manual emulator", source: .manual)

    @MainActor
    private final class Fixture {
        var saved: String?
        var saves = 0
        var failWrite = false
        var probes: [(url: String, token: String)] = []
        var emulatorURLs: [String] = []
        var hardware: [Transport] = []
        var emulators: [Transport] = []
        var configured: [ObjectIdentifier] = []
        var verify: (String, String) async throws -> Void = { _, _ in }

        init(saved: ConnectionTarget? = nil) {
            self.saved = saved.flatMap { encodeUserTarget(target: $0) }
        }

        func makeCoordinator(url: String? = nil, token: String? = nil) -> ConnectionCoordinator {
            ConnectionCoordinator(
                selection: selectConnectionFromEnvironment(url: url, token: token, persisted: saved),
                hardware: {
                    let transport = Transport()
                    self.hardware.append(transport)
                    return transport
                },
                emulator: { url, _ in
                    let transport = Transport()
                    self.emulatorURLs.append(url.absoluteString)
                    self.emulators.append(transport)
                    return transport
                },
                verify: { url, token in
                    self.probes.append((url, token))
                    try await self.verify(url, token)
                },
                save: { value in
                    if self.failWrite { throw DiskFull() }
                    self.saves += 1
                    self.saved = value
                },
                clear: {
                    if self.failWrite { throw DiskFull() }
                    self.saved = nil
                },
                configureClient: { self.configured.append(ObjectIdentifier($0)) }
            )
        }
    }

    private struct DiskFull: LocalizedError {
        var errorDescription: String? { "disk full" }
    }

    @MainActor
    private final class Transport: DeviceTransport {
        var onEvent: ((TransportEvent) -> Void)?
        var closes = 0
        func startScan() async throws {}
        func stopScan() async throws {}
        func connect(_ device: Device) async throws -> GattConnection { throw TransportError.connectionClosed }
        func disconnect(_ connection: GattConnection) async throws {}
        func subscribe(_ connection: GattConnection, characteristic: String, enabled: Bool) async throws {}
        func read(_ connection: GattConnection, characteristic: String) async throws -> Data { Data() }
        func write(_ connection: GattConnection, characteristic: String, data: Data, withResponse: Bool) async throws {}
        func close() async { closes += 1 }
    }
}
