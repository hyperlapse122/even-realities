import XCTest
import EvenRealities
@testable import EvenRealitiesExample

@MainActor final class GoMoreStorageTests: XCTestCase {
    func testSubmittedR1OperationDoesNotClaimAcknowledgement() {
        let state = R1ActionStatus(attemptId: 1, generation: 2, module: 1, cmd: 0, sub: 10, serial: 3, phase: .submitted, error: nil, errorCode: nil, provisioning: nil, firmwareVersion: nil)
        XCTAssertEqual(r1OperationText(state), "R1 write submitted; waiting for device acknowledgement.")
    }

    func testDisconnectedR1OperationShowsFailedReason() {
        let state = R1ActionStatus(attemptId: 1, generation: 2, module: 2, cmd: 0, sub: 1, serial: 3, phase: .cancelled, error: "R1 disconnected", errorCode: .cancelled, provisioning: nil, firmwareVersion: nil)
        XCTAssertEqual(r1OperationText(state), "R1 operation failed: R1 disconnected")
    }

    func testLegacyHistoryExcludesNonHealthModulesFromExport() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url); try? FileManager.default.removeItem(at: url.appendingPathExtension("storage")) }
        let health = GoMoreFrame(epochMs: 1_700_000_000_000, moduleWire: 2, cmdWire: 1, subWire: 2, status: 0, metric: "heartRate", time: "12:00:00", summary: "Health", values: [], hex: "00")
        let unrelated = GoMoreFrame(epochMs: 1_700_000_000_001, moduleWire: 9, cmdWire: 1, subWire: 2, status: 0, metric: "other", time: "12:00:01", summary: "Unrelated", values: [], hex: "01")
        try Data((goMoreFormatFrame(frame: health) + "\n" + goMoreFormatFrame(frame: unrelated) + "\n").utf8).write(to: url)
        let store = GoMoreFeatures(url: url)
        XCTAssertEqual(store.count, 1)
        let output = try XCTUnwrap(store.rawExport())
        XCTAssertTrue(output.contains("Health"))
        XCTAssertFalse(output.contains("Unrelated"))
    }
    func testRestoresAndExportsSharedObservedAnalysis() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url); try? FileManager.default.removeItem(at: url.appendingPathExtension("storage")) }
        let frame = GoMoreFrame(epochMs: 1_700_000_000_000, moduleWire: 2, cmdWire: 1, subWire: 2,
                                status: 0, metric: "heartRate", time: "12:00:00", summary: "Observed",
                                values: [GoMoreValue(key: "bpm", value: 77)], hex: "00")
        try Data((goMoreFormatFrame(frame: frame) + "\n").utf8).write(to: url)
        let store = GoMoreFeatures(url: url)
        XCTAssertEqual(store.count, 1)
        store.analyze()
        XCTAssertTrue(store.summary.contains("1 of 1"))
        XCTAssertTrue(try XCTUnwrap(store.presentation?.vitals).contains("77 bpm"))
        XCTAssertTrue(try XCTUnwrap(store.presentation?.pairing).contains("unconfirmed"))
        XCTAssertEqual(store.presentation?.skinTemperature, "No data")
        let json = try XCTUnwrap(store.readyExport())
        XCTAssertTrue(json.contains("77"))
        let exported = try XCTUnwrap(store.rawExport())
        let sharedExport = url.appendingPathExtension("storage").appendingPathComponent("go_more_raw_export.hardware.tsv")
        XCTAssertTrue(FileManager.default.fileExists(atPath: sharedExport.path))
        let external = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: external) }
        try Data(exported.utf8).write(to: external)
        store.syntheticDemo(seed: "test")
        XCTAssertNotNil(store.syntheticJSON)
        store.clear()
        XCTAssertEqual(GoMoreFeatures(url: url).count, 0)
        XCTAssertNil(store.rawExport())
        XCTAssertNil(store.syntheticJSON)
        XCTAssertEqual(store.summary, "RAW cleared.")
        XCTAssertFalse(FileManager.default.fileExists(atPath: sharedExport.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: url.path), "Original pre-migration file is preserved")
        XCTAssertEqual(try String(contentsOf: external, encoding: .utf8), exported)
    }
    func testCorruptHistoryIsNotOverwritten() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url); try? FileManager.default.removeItem(at: url.appendingPathExtension("storage")) }
        let data = Data("bad raw data".utf8); try data.write(to: url)
        let store = GoMoreFeatures(url: url)
        XCTAssertNotNil(store.error)
        store.clear()
        XCTAssertEqual(try Data(contentsOf: url), data)
    }
    func testCorruptSharedRawFileIsPreservedAndNotExported() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let directory = url.appendingPathExtension("storage")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("go_more_raw.hardware.tsv")
        let damaged = Data("invalid raw history".utf8); try damaged.write(to: file)
        let store = GoMoreFeatures(url: url)
        XCTAssertNotNil(store.error)
        XCTAssertNil(store.rawExport())
        store.clear()
        XCTAssertEqual(try Data(contentsOf: file), damaged)
    }
}
