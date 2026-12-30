import Foundation

/// One monotonic domain for session ticks and received packets, including
/// bridges that omit an event timestamp or do not support a virtual clock.
struct SessionTimeline {
    private let epoch: Int64
    private var wallBase: Int64
    private var uptimeBase: Int64
    private(set) var last: Int64
    private(set) var deviceTime: Int64 = 0
    private var deviceBase: Int64?
    private var deviceWallBase: Int64?
    private(set) var usesDeviceClock: Bool

    init(epoch: Int64, uptime: Int64, virtual: Bool) {
        self.epoch = epoch; wallBase = epoch; uptimeBase = uptime; last = epoch; usesDeviceClock = virtual
    }

    mutating func timestamp(deviceMs: Int64?, uptime: Int64) -> Int64 {
        let next: Int64
        if usesDeviceClock {
            if let deviceMs {
                if deviceBase == nil {
                    deviceBase = max(0, deviceMs)
                    let elapsed = max(0, uptime - uptimeBase)
                    deviceWallBase = epoch.addingReportingOverflow(elapsed).overflow ? Int64.max : epoch + elapsed
                }
                deviceTime = max(deviceTime, deviceMs)
            }
            let elapsed = max(0, deviceTime - (deviceBase ?? deviceTime))
            let base = deviceWallBase ?? epoch
            next = base.addingReportingOverflow(elapsed).overflow ? Int64.max : base + elapsed
        } else {
            let elapsed = max(0, uptime - uptimeBase)
            next = wallBase.addingReportingOverflow(elapsed).overflow ? Int64.max : wallBase + elapsed
        }
        last = max(last, next)
        return last
    }

    /// Notifications can carry a per-device firmware timestamp. Session
    /// deadlines use the acknowledged bridge clock, not a different device's
    /// timestamp, so one peer cannot advance another peer's timeout.
    mutating func notificationTimestamp(deviceMs: Int64?, uptime: Int64) -> Int64 {
        timestamp(deviceMs: usesDeviceClock ? nil : deviceMs, uptime: uptime)
    }

    mutating func useWallClock(uptime: Int64) {
        guard usesDeviceClock else { return }
        usesDeviceClock = false
        wallBase = last
        uptimeBase = uptime
    }
}
