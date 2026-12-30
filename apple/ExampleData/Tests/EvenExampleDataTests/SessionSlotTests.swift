import XCTest
@testable import EvenExampleData

@MainActor
final class SessionSlotTests: XCTestCase {
    func testTheLimitOutlastsTheSDKsOwnCloseLimit() { XCTAssertEqual(sessionCloseLimit, .seconds(11)) }

    func testNextSessionOpensOnlyAfterThePreviousOneCloses() async {
        let slot = SessionSlot()
        var log: [String] = []
        var finish: CheckedContinuation<Void, Never>?
        let closing = expectation(description: "close began")
        let replacement = Task {
            await slot.replace(close: {
                log.append("closing")
                await withCheckedContinuation { finish = $0; closing.fulfill() }
                log.append("closed")
            }, open: { log.append("opened") })
        }
        await fulfillment(of: [closing], timeout: 5)
        XCTAssertEqual(log, ["closing"])
        finish?.resume()
        await replacement.value
        XCTAssertEqual(log, ["closing", "closed", "opened"])
    }

    func testAHungCloseHoldsTheNextSessionOnlyUntilTheLimit() async {
        let limit = Duration.milliseconds(300)
        let slot = SessionSlot(limit: limit)
        var hung: CheckedContinuation<Void, Never>?
        var opened: [ContinuousClock.Instant] = []
        let start = ContinuousClock.now
        await slot.replace(close: { await withCheckedContinuation { hung = $0 } }, open: { opened.append(.now) })
        XCTAssertEqual(opened.count, 1)
        XCTAssertGreaterThanOrEqual(opened[0] - start, limit)
        // The late finish must not open a second session.
        hung?.resume()
        await slot.replace(close: {}, open: {})
        XCTAssertEqual(opened.count, 1)
    }

    func testReplacementsRunOneAtATimeInOrder() async {
        let slot = SessionSlot()
        var log: [String] = []
        let first = Task { await slot.replace(close: { await Task.yield(); log.append("close 0") }, open: { log.append("open 1") }) }
        await Task.yield()
        let second = Task { await slot.replace(close: { await Task.yield(); log.append("close 1") }, open: { log.append("open 2") }) }
        await first.value
        await second.value
        XCTAssertEqual(log, ["close 0", "open 1", "close 1", "open 2"])
    }

    func testCancellingTheCallerStillOpensTheNextSession() async {
        let slot = SessionSlot()
        var opened = false
        let task = Task { await slot.replace(close: { await Task.yield() }, open: { opened = true }) }
        task.cancel()
        await task.value
        XCTAssertTrue(opened)
    }
}
