import Foundation
import Combine

/// Coordinates only the jobs belonging to the firmware screen.
@MainActor
final class FirmwareResetCoordinator: ObservableObject {
    var cancelG2Acquisition: () -> Void = {}
    var cancelR1Acquisition: () -> Void = {}
    var resetR1: () -> Void = {}

    func reset(clearG2: () -> Void) {
        cancelG2Acquisition()
        cancelR1Acquisition()
        resetR1()
        clearG2()
    }
}

/// Separates callbacks belonging to a reset job from a subsequent job.
struct FirmwareJobEpoch {
    private(set) var value: UInt64 = 0
    mutating func next() -> UInt64 { value &+= 1; return value }
    func isCurrent(_ candidate: UInt64) -> Bool { candidate == value }
}
