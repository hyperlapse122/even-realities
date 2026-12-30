import EvenRealities
import EvenRealitiesTesting
import XCTest
@testable import EvenRealitiesExample

/// The ring key through the real session and the original ring firmware. Only the Keychain is replaced.
/// Covers health-owner 321, 682, 694 and 706. The Keychain itself has a test in GoMoreKeyCoordinatorTests.
@MainActor
final class GoMoreFirmwareTests: XCTestCase {
    private let store = SharedKeyStore()
    private let local = "action.glassapps.ring-activate-go-more-local"
    private let offline = "action.glassapps.ring-send-offline-algo-key"

    func testAcknowledgedKeysAreSavedAndSentAgainAfterARestart() async throws {
        let environment = ProcessInfo.processInfo.environment
        let values = ["EVEN_UI_BRIDGE_URL", "EVEN_UI_BRIDGE_TOKEN", "EVEN_TEST_CONTROL_URL", "EVEN_TEST_CONTROL_TOKEN"].map { environment[$0] ?? "" }
        guard let url = URL(string: values[0]), let controlURL = URL(string: values[2]), values.allSatisfy({ !$0.isEmpty }) else {
            throw XCTSkip("Start a private even-test-host and pass its bridge and control addresses to the test scheme.")
        }
        let control = EmulatorControl(url: controlURL, token: values[3])

        // This firmware reports that it already has a key, so setup does not send one by itself.
        try await appRun(url, values[1]) { client, keys in
            try await self.until("the generated key is saved", { "\(keys.status) \(client.gomoreSetup)" }) {
                keys.submit(client: client, action: self.local, key: "", emulator: true)
                return self.store.values.count == 2
            }
        }
        let generated = try XCTUnwrap(store.values.values.first)
        XCTAssertEqual(Set(store.values.values), [generated])
        XCTAssertEqual(generated.utf8.count, 64)

        let typed = String(repeating: "k", count: 64)
        let restarted = try await mark(control)
        try await appRun(url, values[1]) { client, keys in
            try await self.until("the generated key is sent again", { keys.status }) {
                keys.submit(client: client, action: self.local, key: "", emulator: true)
                return try await self.received(control, since: restarted, generated)
            }
            try await self.until("the typed key is saved", { keys.status }) {
                keys.submit(client: client, action: GoMoreKeyCoordinator.manualAction, key: typed, emulator: true)
                return Set(self.store.values.values) == [typed]
            }
            let sent = try await self.received(control, since: restarted, typed)
            XCTAssertTrue(sent, "The typed key was saved without reaching the ring")
        }

        let again = try await mark(control)
        try await appRun(url, values[1]) { client, keys in
            try await self.until("the typed key is preferred", { keys.status }) {
                keys.submit(client: client, action: self.offline, key: "", emulator: true)
                return try await self.received(control, since: again, typed)
            }
            let old = try await self.received(control, since: again, generated)
            XCTAssertFalse(old, "The generated key replaced the typed one")
            try await self.until("the settings are read", { "\(client.gomoreSetup)" }) {
                client.gomoreSetup.confirmedKeyAttemptId != nil && client.gomoreSetup.healthSettings != nil && client.gomoreSetup.systemSettings != nil
            }
            let setup = client.gomoreSetup
            XCTAssertTrue(setup.healthSettings?.contains("health_enable=") == true, setup.healthSettings ?? "nil")
            XCTAssertTrue(setup.systemSettings?.contains("sw_type=") == true, setup.systemSettings ?? "nil")
            XCTAssertLessThan(try XCTUnwrap(setup.keyPreview).count, 20)
            for published in ["\(client.snapshot)", "\(client.sessionReport)", "\(client.diagnostics)", "\(setup)"] {
                XCTAssertFalse(published.contains(typed), "The key is readable outside the Keychain")
            }
        }
    }

    /// One run of the app: a new session and a new coordinator that only share the stored keys.
    private func appRun(_ url: URL, _ token: String, _ use: (EvenRealitiesClient, GoMoreKeyCoordinator) async throws -> Void) async throws {
        let client = EvenRealitiesClient(transport: try EmulatorTransport(url: url, token: token))
        let keys = GoMoreKeyCoordinator(vault: store)
        client.setGomoreAutoSetupEnabled(true)
        keys.prepare(client: client, emulator: true)
        let observing = client.$snapshot.sink { _ in keys.observe(client: client, emulator: true) }
        defer { observing.cancel() }
        do {
            client.startScan()
            try await until("the ring is found") { client.snapshot.devices.contains { $0.role == .r1 } }
            client.stopScan()
            let found = try XCTUnwrap(client.snapshot.devices.first { $0.role == .r1 })
            client.connect(Device(id: found.deviceId, name: found.name, role: .ring, rssi: Int(found.rssi)))
            try await until("the ring is ready") { client.snapshot.links.contains { $0.role == .r1 && $0.phase == .ready } }
            try await use(client, keys)
        } catch {
            await client.close()
            throw error
        }
        await client.close()
    }

    private func events(_ control: EmulatorControl, since: Double) async throws -> [[String: JSONValue]] {
        guard case .array(let events) = try await control.command("events", params: ["since": .number(since), "limit": .number(100_000)]) else { return [] }
        return events.compactMap { if case .object(let event) = $0 { return event } else { return nil } }
    }

    private func mark(_ control: EmulatorControl) async throws -> Double {
        try await events(control, since: 0).compactMap { if case .number(let sequence)? = $0["seq"] { return sequence } else { return nil } }.max() ?? 0
    }

    /// True once the ring firmware received the whole key in one frame.
    private func received(_ control: EmulatorControl, since: Double, _ key: String) async throws -> Bool {
        let wanted = key.utf8.map { String(format: "%02x", $0) }.joined()
        return try await events(control, since: since).contains { event in
            guard event["kind"] == .string("wire_in"), case .object(let data)? = event["data"], data["peer"] == .string("r1"),
                  case .string(let hex)? = data["hex"] else { return false }
            return hex.lowercased().contains(wanted)
        }
    }

    private func until(_ what: String, _ state: () -> String = { "" }, _ condition: () async throws -> Bool) async throws {
        let deadline = Date().addingTimeInterval(120)
        while try await !condition() {
            guard Date() < deadline else {
                throw NSError(domain: "GoMoreFirmwareTests", code: 1, userInfo: [NSLocalizedDescriptionKey: "Timed out: \(what). \(state())"])
            }
            try await Task.sleep(nanoseconds: 50_000_000)
        }
    }
}

private final class SharedKeyStore: GoMoreKeyStoring {
    var values: [String: String] = [:]
    func load(account: String) throws -> String? { values[account] }
    func save(_ key: String, account: String) throws { values[account] = key }
}
