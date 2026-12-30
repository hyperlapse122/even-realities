import XCTest
import EvenRealities
@testable import EvenRealitiesExample

@MainActor final class GoMoreKeyCoordinatorTests: XCTestCase {
    private let key = String(repeating: "x", count: 64)
    private let manual = GoMoreKeyCoordinator.manualAction
    private let local = "action.glassapps.ring-activate-go-more-local"

    func testManualKeyIsSavedOnlyAfterItsAcknowledgementAndUsedAfterRestart() {
        let store = MemoryKeyStore(); let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        coordinator.prepare(client: client, emulator: true)
        coordinator.submit(client: client, action: manual, key: key, emulator: true)
        coordinator.observe(client: client, emulator: true)
        XCTAssertTrue(store.values.isEmpty)
        client.acknowledge()
        coordinator.observe(client: client, emulator: true)
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(store.values, ["emulator:ring": key, "emulator:shared": key])
        XCTAssertEqual(store.saves, 2)
        let restarted = MockGoMoreSession()
        GoMoreKeyCoordinator(vault: store).prepare(client: restarted, emulator: true)
        XCTAssertEqual(restarted.localKeys, [key])
    }

    /// The other tests keep keys in memory. This one uses the Keychain of the simulator, as a restarted app does.
    func testTheKeychainReturnsASavedKeyToALaterStoreAndRefusesAnInvalidOne() throws {
        let account = "test-\(UUID().uuidString)"
        defer { try? GoMoreKeyVault().remove(account: account) }
        XCTAssertNil(try GoMoreKeyVault().load(account: account))
        try GoMoreKeyVault().save(key, account: account)
        XCTAssertEqual(try GoMoreKeyVault().load(account: account), key)
        let newer = String(repeating: "y", count: 64)
        try GoMoreKeyVault().save(newer, account: account)
        XCTAssertThrowsError(try GoMoreKeyVault().save("short", account: account))
        XCTAssertEqual(try GoMoreKeyVault().load(account: account), newer)
        try GoMoreKeyVault().remove(account: account)
        XCTAssertNil(try GoMoreKeyVault().load(account: account))
    }

    func testRejectedOrOldGenerationNeverPersistsAKey() {
        let store = MemoryKeyStore(); let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        coordinator.submit(client: client, action: manual, key: key, emulator: true)
        client.setup.phase = .failed
        coordinator.observe(client: client, emulator: true)
        coordinator.submit(client: client, action: manual, key: key, emulator: true)
        client.setup.generation = 2
        coordinator.observe(client: client, emulator: true)
        XCTAssertTrue(store.values.isEmpty)
        XCTAssertEqual(store.saves, 0)
    }

    func testGeneratedKeyIsSavedAndReusedForAnotherRing() {
        let store = MemoryKeyStore(); let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        coordinator.prepare(client: client, emulator: true)
        XCTAssertEqual(client.localKeys, [nil])
        coordinator.submit(client: client, action: local, key: "", emulator: true)
        client.acknowledge()
        coordinator.observe(client: client, emulator: true)
        let other = MockGoMoreSession(); other.secureRingDeviceID = "other"
        GoMoreKeyCoordinator(vault: store).prepare(client: other, emulator: true)
        XCTAssertEqual(other.localKeys, [MockGoMoreSession.generated])
    }

    func testSavedRingKeyIsSuppliedOnceAndNotSavedAgain() {
        let store = MemoryKeyStore(); store.values = ["emulator:ring": key, "emulator:shared": key]
        let client = MockGoMoreSession(); let coordinator = GoMoreKeyCoordinator(vault: store)
        coordinator.prepare(client: client, emulator: true)
        coordinator.observe(client: client, emulator: true)
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(client.localKeys, [key, key])
        client.acknowledge(key)
        coordinator.observe(client: client, emulator: true)
        XCTAssertEqual(store.saves, 0)
    }

    func testLocalActivationWaitsForARing() {
        let client = MockGoMoreSession(); client.secureRingDeviceID = nil
        let coordinator = GoMoreKeyCoordinator(vault: MemoryKeyStore())
        coordinator.submit(client: client, action: local, key: "", emulator: true)
        XCTAssertEqual(coordinator.status, "Local key ready. Connect a ring to activate it.")
    }
}

@MainActor private final class MockGoMoreSession: GoMoreSecureSession {
    static let generated = String(repeating: "g", count: 64)
    var setup = GoMoreSetupSnapshot(enabled: true, generation: 1, phase: .waitingForKey, error: nil, confirmedKeyAttemptId: nil,
                                    healthSettings: nil, systemSettings: nil, settingsError: nil, keyStatus: nil,
                                    keySource: nil, keyPreview: nil, keyActive: false)
    var secureSetup: GoMoreSetupSnapshot { setup }
    var secureRingDeviceID: String? = "ring"
    var localKeys: [String?] = []
    private var attempts: UInt64 = 0
    private var offered: String?
    private var accepted: String?
    func acknowledge(_ key: String? = nil) {
        accepted = key ?? offered
        setup.phase = .readingFirmware; setup.confirmedKeyAttemptId = max(attempts, 1)
    }
    func enableSecureLocalKey(_ storedKey: String?) throws { accepted = storedKey; localKeys.append(storedKey) }
    func acknowledgedSecureKey() -> String? { accepted }
    func activateSecureLocalKey() throws -> UInt64? {
        secureRingDeviceID == nil ? nil : try submitSecureSetupKey(accepted ?? Self.generated)
    }
    func submitSecureSetupKey(_ key: String) throws -> UInt64 {
        offered = key; attempts += 1; setup.phase = .applyingKey
        return attempts
    }
}

private final class MemoryKeyStore: GoMoreKeyStoring {
    var values: [String: String] = [:]
    var saves = 0
    func load(account: String) throws -> String? { values[account] }
    func save(_ key: String, account: String) throws { saves += 1; values[account] = key }
}
