import EvenRealities
import XCTest
@testable import EvenRealitiesExample

final class FirmwareResetTests: XCTestCase {
    @MainActor func testResetCancelsBothAcquisitionsAndR1BeforeClearingG2() {
        let coordinator = FirmwareResetCoordinator()
        var calls: [String] = []
        coordinator.cancelG2Acquisition = { calls.append("g2 acquisition") }
        coordinator.cancelR1Acquisition = { calls.append("r1 acquisition") }
        coordinator.resetR1 = { calls.append("r1") }
        coordinator.reset { calls.append("g2") }
        XCTAssertEqual(calls, ["g2 acquisition", "r1 acquisition", "r1", "g2"])
    }

    func testResetFencesOldCallbackWithoutFencingNewJob() {
        var epoch = FirmwareJobEpoch()
        let old = epoch.next()
        _ = epoch.next() // reset
        let new = epoch.next()
        XCTAssertFalse(epoch.isCurrent(old))
        XCTAssertTrue(epoch.isCurrent(new))
    }

    @MainActor func testResetClearsAFailedRingUpdate() async throws {
        let ring = HeldRing()
        let (client, model) = try await connected(ring)
        model.initData = Data([1]); model.appData = Data([2])
        model.start(client: client, url: "ws://127.0.0.1:1/", token: "ABCD2345")
        try await wait { !model.active }
        XCTAssertTrue(model.message.hasPrefix("Update failed"), model.message)
        XCTAssertEqual(ring.releases, 0, "Damaged files must not cost the ring its link")
        model.reset()
        assertIdle(model)
        await client.close()
    }

    /// The ring's session link is held while the first update waits for its release.
    @MainActor func testResetReturnsAtOnceAndLeavesTheNextRingUpdateAlone() async throws {
        let cache = ProcessInfo.processInfo.environment["EVEN_FIRMWARE_CACHE"] ?? NSHomeDirectory() + "/.cache/odd-realities/firmware"
        let folder = URL(fileURLWithPath: cache).appendingPathComponent("r1/\(R1FirmwareScreenModel().version)")
        guard let initPacket = try? Data(contentsOf: folder.appendingPathComponent("application.dat")),
              let image = try? Data(contentsOf: folder.appendingPathComponent("application.bin")) else {
            throw XCTSkip("Pinned R1 firmware is unavailable")
        }
        let ring = HeldRing()
        ring.holdsRelease = true
        let (client, model) = try await connected(ring)
        model.initData = initPacket; model.appData = image
        // Nothing listens there, so the second update ends with its own error once the ring is released.
        model.start(client: client, url: "ws://127.0.0.1:1/", token: "ABCD2345")
        try await wait { ring.releases == 1 }
        XCTAssertEqual(model.ringBlocked, "Ring update in progress. Wait for it to finish, or stop it in Firmware.")
        model.reset()
        XCTAssertNil(model.ringBlocked)
        assertIdle(model)
        model.start(client: client, url: "ws://127.0.0.1:1/", token: "ABCD2345")
        XCTAssertTrue(model.active, "A new update may start while the old one still settles")
        var messages: [String] = []
        let subscription = model.$message.sink { messages.append($0) }
        ring.release()
        try await wait { !model.active }
        subscription.cancel()
        XCTAssertTrue(model.message.hasPrefix("Update failed"), model.message)
        XCTAssertFalse(messages.contains { $0.contains("cancelled") }, "The old update still wrote to the screen: \(messages)")
        await client.close()
    }

    /// firmware-owners 633: one reset ends the G2 and the ring update that run side by side, and neither comes back.
    @MainActor func testResetEndsBothRunningUpdates() async throws {
        let cache = URL(fileURLWithPath: ProcessInfo.processInfo.environment["EVEN_FIRMWARE_CACHE"] ?? NSHomeDirectory() + "/.cache/odd-realities/firmware")
        let ringFiles = cache.appendingPathComponent("r1/\(R1FirmwareScreenModel().version)")
        guard let bundle = try? Data(contentsOf: cache.appendingPathComponent("g2/2.5.1.12/bundle.bin")),
              let initPacket = try? Data(contentsOf: ringFiles.appendingPathComponent("application.dat")),
              let image = try? Data(contentsOf: ringFiles.appendingPathComponent("application.bin")) else {
            throw XCTSkip("Pinned firmware is unavailable")
        }
        let ring = HeldRing()
        let (client, model) = try await connected(ring)
        let lens = Device(id: "g2_r", name: "Even G2_S21_R_0201", role: .right)
        ring.onEvent?(.device(lens))
        client.connect(lens)
        try await wait { client.snapshot.links.first { $0.role == .g2Right }?.phase == .authenticating }
        ring.holdsRelease = true
        model.initData = initPacket; model.appData = image
        model.start(client: client, url: "ws://127.0.0.1:1/", token: "ABCD2345")
        client.startG2FirmwareInstall(role: .right, deviceId: lens.id, version: "2.5.1.12", bundle: bundle)
        try await wait { ring.releases == 2 }
        XCTAssertNil(client.error)
        XCTAssertNotNil(client.snapshot.g2OtaPhase)
        XCTAssertTrue(model.active)

        let coordinator = FirmwareResetCoordinator()
        coordinator.resetR1 = { model.reset() }
        coordinator.reset { client.clearFirmwareState() }
        try await wait { client.snapshot.g2OtaPhase == nil }
        assertIdle(model)
        ring.release()
        // The next connection is an ordinary one. A cleared update that went on would open its own firmware link first.
        client.connect(lens)
        try await wait { client.snapshot.links.first { $0.role == .g2Right }?.phase == .authenticating }
        XCTAssertNil(client.snapshot.g2OtaPhase)
        XCTAssertNil(client.snapshot.g2OtaError)
        XCTAssertNil(client.snapshot.g2Installation)
        XCTAssertEqual(ring.connections, 3, "A cleared update still opened a firmware link")
        assertIdle(model)
        await client.close()
    }

    @MainActor private func connected(_ ring: HeldRing) async throws -> (EvenRealitiesClient, R1FirmwareScreenModel) {
        let client = EvenRealitiesClient(transport: ring)
        let device = Device(id: "r1", name: "EVEN R1_000101", role: .ring)
        client.startScan()
        ring.onEvent?(.device(device))
        client.connect(device)
        try await wait { (try? client.r1FirmwareTarget()) != nil }
        XCTAssertEqual(try client.r1FirmwareTarget(), "r1")
        return (client, R1FirmwareScreenModel())
    }

    @MainActor private func assertIdle(_ model: R1FirmwareScreenModel, line: UInt = #line) {
        XCTAssertFalse(model.active, line: line)
        XCTAssertEqual(model.progress, 0, line: line)
        XCTAssertEqual(model.diagnostics, [], line: line)
        XCTAssertEqual(model.message, "Firmware state reset.", line: line)
    }

    @MainActor private func wait(_ condition: () -> Bool, line: UInt = #line) async throws {
        let deadline = Date().addingTimeInterval(20)
        while !condition() && Date() < deadline { try await Task.sleep(nanoseconds: 5_000_000) }
        XCTAssertTrue(condition(), line: line)
    }
}

/// An emulated ring whose session link closes only when the test allows it.
@MainActor
private final class HeldRing: DeviceTransport, DeviceClockTransport {
    var onEvent: ((TransportEvent) -> Void)?
    var holdsRelease = false
    private(set) var releases = 0
    private(set) var connections = 0
    private var held: [CheckedContinuation<Void, Never>] = []

    func release() { holdsRelease = false; held.forEach { $0.resume() }; held = [] }
    func startScan() async throws {}
    func stopScan() async throws {}
    func connect(_ device: Device) async throws -> GattConnection {
        connections += 1
        return GattConnection(id: device.id, role: device.role, mtu: 247)
    }
    func disconnect(_ connection: GattConnection) async throws {
        releases += 1
        if holdsRelease { await withCheckedContinuation { held.append($0) } }
    }
    func subscribe(_ connection: GattConnection, characteristic: String, enabled: Bool) async throws {}
    func read(_ connection: GattConnection, characteristic: String) async throws -> Data { Data() }
    func write(_ connection: GattConnection, characteristic: String, data: Data, withResponse: Bool) async throws {}
    func close() async { release() }
    func waitForDeviceTime(untilMs: Int64) async throws -> Int64 {
        throw TransportError.bridge(code: "UNKNOWN_COMMAND", message: "unknown command wait_clock")
    }
}
