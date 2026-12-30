import EvenRealities
import XCTest
@testable import EvenRealitiesExample

/// Pairing records stay on the phone when the session restarts.
@MainActor
final class RingOwnershipStoreTests: XCTestCase {
    private let filename = "ring-ownership.test-\(UUID().uuidString).json"
    private var file: URL { FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(filename) }
    private let paired = RingOwnership(revision: 3, pairedRingAddress: "02:00:00:00:00:77", pairedRingName: "EVEN R1_0077",
                                       linkedToGlasses: true, lastG2Address: "02:00:00:00:00:55", lastG2Name: "Even G2")

    override func tearDown() async throws { try? FileManager.default.removeItem(at: file) }

    func testSavedOwnershipReturnsInTheNextSessionAndAnUnpairedRingStaysRemoved() async throws {
        RingOwnershipStore(filename: filename).saveIfChanged(paired)
        let client = EvenRealitiesClient(transport: IdleTransport())
        let store = RingOwnershipStore(filename: filename)
        store.restore(to: client)
        XCTAssertNil(store.error)
        XCTAssertEqual(client.snapshot.ringOwnership.pairedRingAddress, paired.pairedRingAddress)
        XCTAssertEqual(client.snapshot.ringOwnership.lastG2Name, paired.lastG2Name)
        XCTAssertTrue(client.snapshot.ringOwnership.linkedToGlasses)

        store.saveIfChanged(RingOwnership(revision: 4, pairedRingAddress: nil, pairedRingName: nil, linkedToGlasses: false,
                                          lastG2Address: paired.lastG2Address, lastG2Name: paired.lastG2Name))
        let next = EvenRealitiesClient(transport: IdleTransport())
        RingOwnershipStore(filename: filename).restore(to: next)
        XCTAssertNil(next.snapshot.ringOwnership.pairedRingAddress)
        XCTAssertFalse(next.snapshot.ringOwnership.linkedToGlasses)
        XCTAssertEqual(next.snapshot.ringOwnership.lastG2Address, paired.lastG2Address)
        await client.close(); await next.close()
    }

    func testAnUnreadableRecordIsReportedAndNeverOverwritten() async throws {
        let damaged = Data("{not json".utf8)
        try damaged.write(to: file)
        let client = EvenRealitiesClient(transport: IdleTransport())
        let store = RingOwnershipStore(filename: filename)
        store.restore(to: client)
        XCTAssertNotNil(store.error)
        store.saveIfChanged(paired)
        XCTAssertEqual(try Data(contentsOf: file), damaged)
        await client.close()
    }

    private final class IdleTransport: DeviceTransport {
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
}
