"""Device-time polling for replay and the original observation window rules."""

import math

from catalog import require

FIRST_STEP_MS = 200
LONGEST_STEP_MS = 1000
FIRMWARE_TIMEOUT_MS = 45000
FIRMWARE_SETTLE_MS = 1000
FIRMWARE_EXPECTATIONS = {"g2", "r1", "raw", "state", "drew", "restarted"}


class DeviceTime:
    """Read an offline clock source up to each polling boundary."""

    def __init__(self, sample, host_ms, stall_ms):
        require(math.isfinite(stall_ms) and stall_ms > 0, "Stall limit must be positive")
        self.sample = sample
        self.host_ms = host_ms
        self.stall_ms = stall_ms
        self.now_ms = sample(0)
        require(self.now_ms == 0, "Replay clock must start at zero")

    def advance(self, duration_ms):
        require(math.isfinite(duration_ms) and duration_ms >= 0, "Duration must be nonnegative")
        end = self.now_ms + duration_ms
        last_progress = self.host_ms()
        while self.now_ms < end:
            current = self.sample(end)
            require(self.now_ms <= current <= end, "Replay clock moved outside the requested interval")
            host_now = self.host_ms()
            if current > self.now_ms:
                last_progress = host_now
            elif host_now - last_progress > self.stall_ms:
                raise TimeoutError(f"The replay clock stood still at {current:g} ms for over {self.stall_ms:g} ms")
            self.now_ms = current

    def until(self, timeout_ms, check):
        require(math.isfinite(timeout_ms) and timeout_ms >= 0, "Timeout must be nonnegative")
        deadline = self.now_ms + timeout_ms
        step = FIRST_STEP_MS
        while True:
            last = self.now_ms >= deadline
            found = check(last)
            if found is not None or last:
                return found
            self.advance(min(step, deadline - self.now_ms))
            step = min(step * 1.5, LONGEST_STEP_MS)


def check_window(plan, capture):
    start, proof, end = (capture[key] for key in ("started_ms", "first_proof_ms", "ended_ms"))
    require(all(type(n) in (int, float) and math.isfinite(n) for n in (start, end)) and 0 <= start <= end,
            "Capture needs ordered device times")
    if proof is None:
        return "No first proof time"
    require(type(proof) in (int, float) and math.isfinite(proof) and start <= proof <= end,
            "First proof time is outside the capture")
    expects = plan["expect"]
    timeout = plan["timeoutMs"]
    if any(e.keys() & FIRMWARE_EXPECTATIONS for e in expects):
        timeout = max(timeout, FIRMWARE_TIMEOUT_MS)
    if any(e.get("quiet") or e.get("scanStopped") for e in expects) and end - start < timeout:
        return f"Observation ended before the {timeout} ms window closed"
    if end - proof < FIRMWARE_SETTLE_MS:
        return f"Observation ended before the {FIRMWARE_SETTLE_MS} ms firmware settle interval"
    return None
