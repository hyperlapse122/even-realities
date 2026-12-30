import EvenRealities
import EvenRealitiesHostTesting
import Foundation

struct SmokeFailure: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

func checkSessionShutdown() throws {
    let session = CompanionSession()
    defer { session.shutdown() }
    try session.startScan()
    guard session.snapshot().scanning,
          session.drainEffects().map(\.kind) == [.startScan] else {
        throw SmokeFailure(message: "The packaged SDK did not start scanning.")
    }
    session.shutdown()
    let closed = session.snapshot()
    guard closed.closed, !closed.scanning,
          session.drainEffects().map(\.kind) == [.stopScan] else {
        throw SmokeFailure(message: "Shutdown did not close the session and stop scanning.")
    }
    do {
        try session.startScan()
        throw SmokeFailure(message: "The closed session accepted a new scan.")
    } catch SdkError.Closed {
        // A closed session must reject further operations.
    }
    session.shutdown()
    guard session.drainEffects().isEmpty else {
        throw SmokeFailure(message: "Repeated shutdown emitted extra effects.")
    }
}

func checkMissingFirmware(directory: String) throws {
    do {
        let fixture = try EmulatorFixture(config: ["firmwareDir": .string(directory)])
        fixture.close()
        throw SmokeFailure(message: "The packaged fixture opened without firmware.")
    } catch where error.localizedDescription.contains("kind: \"FirmwareUnavailable\"") {
        // The public fixture propagates the native firmware error to the caller.
    }
}

@MainActor
func checkR1(app: String, dat: String, renode: String) async throws {
    let fixture = try EmulatorFixture(config: [
        "r1App": .string(app), "r1Dat": .string(dat), "renode": .string(renode),
    ])
    defer { fixture.close() }
    let bridge = try fixture.startBridge()
    guard bridge.emulator.backend == "renode", bridge.emulator.executesFirmware else {
        throw SmokeFailure(message: "The packaged fixture did not start firmware on Renode.")
    }
    let transport = try EmulatorTransport(url: bridge.url, token: bridge.token)
    do {
        var ring: Device?
        transport.onEvent = { event in
            if case let .device(device) = event, device.role == .ring { ring = device }
        }
        try await transport.startScan()
        try await transport.stopScan()
        guard let ring else {
            throw SmokeFailure(message: "The packaged SDK did not discover the emulated R1.")
        }
        let connection = try await transport.connect(ring)
        try await transport.disconnect(connection)
    } catch {
        await transport.close()
        throw error
    }
    await transport.close()
}

do {
    try checkSessionShutdown()
    try checkMissingFirmware(directory: CommandLine.arguments[1])
    print("Packaged Swift session shutdown and missing firmware checks passed.")
    if CommandLine.arguments.count == 5 {
        let arguments = CommandLine.arguments
        try await checkR1(app: arguments[2], dat: arguments[3], renode: arguments[4])
        print("The packaged Swift SDK discovered, connected to and disconnected from the emulated R1.")
    }
} catch {
    FileHandle.standardError.write(Data("Consumer smoke failed. \(error.localizedDescription)\n".utf8))
    exit(1)
}
