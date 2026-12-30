import Foundation
import XCTest
@testable import EvenRealities

final class SessionTimelineTests: XCTestCase {
    @MainActor func testSleepOffsetUsesEarlierInstantAcrossDaylightSaving() throws {
        let date = try XCTUnwrap(ISO8601DateFormatter().date(from: "2026-03-08T11:00:00Z"))
        let zone = try XCTUnwrap(TimeZone(identifier: "America/New_York"))
        let offsets = EvenRealitiesClient.clockOffsets(at: date, timeZone: zone)
        XCTAssertEqual(offsets.current, -240)
        XCTAssertEqual(offsets.sleep, -300)
    }

    func testPeerTimestampCannotAdvanceBridgeClockOrDeadlines() {
        var clock = SessionTimeline(epoch: 1_000_000, uptime: 10, virtual: true)
        let tick = clock.timestamp(deviceMs: 10_000, uptime: 100)
        XCTAssertEqual(clock.notificationTimestamp(deviceMs: 100_000, uptime: 110), tick)
        XCTAssertEqual(clock.deviceTime, 10_000)
        XCTAssertEqual(clock.timestamp(deviceMs: 10_250, uptime: 360), tick + 250)
        XCTAssertEqual(clock.notificationTimestamp(deviceMs: 4_000, uptime: 400), tick + 250)
        XCTAssertEqual(clock.notificationTimestamp(deviceMs: 500_000, uptime: 410), tick + 250)
        XCTAssertEqual(clock.deviceTime, 10_250)
    }

    func testVirtualNotificationsAndTicksShareOneMonotonicDomain() {
        var clock = SessionTimeline(epoch: 1_000_000, uptime: 10, virtual: true)
        XCTAssertEqual(clock.timestamp(deviceMs: 10_000, uptime: 100), 1_000_090)
        XCTAssertEqual(clock.timestamp(deviceMs: nil, uptime: 9_000_000), 1_000_090)
        XCTAssertEqual(clock.timestamp(deviceMs: 9_000, uptime: 9_000_001), 1_000_090)
        XCTAssertEqual(clock.timestamp(deviceMs: 10_050, uptime: 9_000_002), 1_000_140)
        clock.useWallClock(uptime: 9_000_002)
        XCTAssertEqual(clock.timestamp(deviceMs: 1, uptime: 9_000_252), 1_000_390)
    }
}
