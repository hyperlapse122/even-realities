import XCTest
import EvenRealities
@testable import EvenRealitiesExample

@MainActor final class GoMoreKeyCoordinatorTests: XCTestCase {
    func testManualKeyPersistsOnlyForMatchingConfirmedAttempt() {
        let store = MemoryKeyStore(); let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        let key = String(repeating: "x", count: 64)
        coordinator.submit(client: client, action: "manual", key: key, emulator: true)
        client.setup.confirmedKeyAttemptId = 99
        coordinator.observe(client: client, emulator: true)
        XCTAssertNil(store.values["emulator:ring"])
        client.setup.confirmedKeyAttemptId = 1
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(store.values["emulator:ring"], key)
        XCTAssertEqual(store.saves, 1)
    }

    func testRejectedOrOldGenerationNeverPersistsManualKey() {
        let store = MemoryKeyStore(); let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        let key = String(repeating: "x", count: 64)
        coordinator.submit(client: client, action: "manual", key: key, emulator: true)
        client.setup.phase = .failed
        coordinator.observe(client: client, emulator: true)
        XCTAssertNil(store.values["emulator:ring"])
        coordinator.submit(client: client, action: "manual", key: key, emulator: true)
        client.setup.generation = 2; client.setup.confirmedKeyAttemptId = 2
        coordinator.observe(client: client, emulator: true)
        XCTAssertNil(store.values["emulator:ring"])
        XCTAssertEqual(store.saves, 0)
    }

    func testRestoreRunsOncePerGenerationWithoutResavingAndLeavesDailyToSdk() {
        let store = MemoryKeyStore(); let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        let key = String(repeating: "k", count: 64)
        store.values["emulator:ring"] = key
        coordinator.observe(client: client, emulator: true)
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(client.keys, [key])
        client.setup.phase = .readingFirmware; client.setup.confirmedKeyAttemptId = 1
        coordinator.observe(client: client, emulator: true)
        client.setup.phase = .readingDaily
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(client.keys, [key])
        XCTAssertEqual(store.saves, 0)
        client.setup.generation = 2; client.setup.phase = .waitingForKey; client.setup.confirmedKeyAttemptId = nil
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(client.keys, [key, key])
    }
}

@MainActor private final class MockGoMoreSession: GoMoreSecureSession {
    var setup = GoMoreSetupSnapshot(enabled: true, generation: 1, phase: .waitingForKey, error: nil, confirmedKeyAttemptId: nil)
    var secureSetup: GoMoreSetupSnapshot { setup }
    var secureRingDeviceID: String? = "ring"
    var keys: [String] = []
    func submitSecureSetupKey(_ key: String) throws -> UInt64 { keys.append(key); setup.phase = .applyingKey; return UInt64(keys.count) }
}

private final class MemoryKeyStore: GoMoreKeyStoring {
    var values: [String: String] = [:]
    var saves = 0
    func load(account: String) throws -> String? { values[account] }
    func save(_ key: String, account: String) throws { saves += 1; values[account] = key }
}
