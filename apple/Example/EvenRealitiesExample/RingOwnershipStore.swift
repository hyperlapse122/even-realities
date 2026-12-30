import Foundation
import EvenRealities

/// Keep hardware and emulator ownership separate; failed reads never overwrite data.
@MainActor
final class RingOwnershipStore {
    private struct Record: Codable {
        var revision: UInt64
        var pairedRingAddress: String?
        var pairedRingName: String?
        var linkedToGlasses: Bool
        var lastG2Address: String?
        var lastG2Name: String?
        init(_ value: RingOwnership) {
            revision = value.revision; pairedRingAddress = value.pairedRingAddress; pairedRingName = value.pairedRingName
            linkedToGlasses = value.linkedToGlasses; lastG2Address = value.lastG2Address; lastG2Name = value.lastG2Name
        }
        var value: RingOwnership {
            RingOwnership(revision: revision, pairedRingAddress: pairedRingAddress, pairedRingName: pairedRingName,
                          linkedToGlasses: linkedToGlasses, lastG2Address: lastG2Address, lastG2Name: lastG2Name)
        }
    }
    private let url: URL
    private var last: RingOwnership?
    private var writable = true
    private(set) var error: String?
    init(filename: String) {
        url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent(filename)
    }
    func restore(to client: EvenRealitiesClient) {
        do {
            let bytes = try Data(contentsOf: url)
            let saved = try JSONDecoder().decode(Record.self, from: bytes).value
            try client.restoreRingOwnership(saved)
            last = client.snapshot.ringOwnership
        } catch let failure as NSError where failure.domain == NSCocoaErrorDomain && failure.code == NSFileReadNoSuchFileError {
            last = client.snapshot.ringOwnership
        } catch {
            writable = false
            self.error = "Could not restore paired-device information: \(error.localizedDescription)"
        }
    }
    func saveIfChanged(_ value: RingOwnership) {
        guard writable, value != last else { return }
        do {
            try JSONEncoder().encode(Record(value)).write(to: url, options: [.atomic, .completeFileProtection])
            last = value; error = nil
        } catch { self.error = "Could not save paired-device information: \(error.localizedDescription)" }
    }
}
