import Foundation
import EvenRealities

let session = CompanionSession()
try session.startScan()
let effects = session.drainEffects()
guard effects.count == 1, effects[0].kind == .startScan else {
    fatalError("The SDK did not request a scan")
}
try session.reportDiscovered(role: .g2Right, deviceId: "consumer-test", name: "Even G2_S21_R_0201", rssi: -40)
guard session.snapshot().devices.first?.deviceId == "consumer-test" else {
    fatalError("The SDK did not publish the discovered device")
}
do {
    try session.startG2FirmwareUpdate(role: .g2Right, version: "2.5.1.12", bundle: Data([0]))
    fatalError("Invalid G2 firmware bytes were accepted")
} catch SdkError.InvalidInput {
    // The SDK checks the pinned bundle before an update can start.
} catch {
    fatalError("Unexpected G2 firmware validation error: \(error)")
}
session.shutdown()
do {
    _ = try R1FirmwareTransfer(version: "2.5.1.0007", initPacket: Data([0]), application: Data([0]))
    fatalError("Invalid R1 firmware bytes were accepted")
} catch SdkError.InvalidInput {
    // Expected: the packaged Swift/Rust boundary rejects malformed firmware.
} catch {
    fatalError("Unexpected firmware validation error: \(error)")
}
print("EvenRealities SDK scan, discovery and invalid G2/R1 firmware rejection passed")
