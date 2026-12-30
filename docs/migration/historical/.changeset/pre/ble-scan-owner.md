> Historical evidence from Odd Realities at `15e8ddf`. Paths, examples, package names and test results refer to the source snapshot. Use the repository README for current instructions.

---
"@hyperlapse122/odd-realities-react-native": patch
---

Prevent overlapping scans from replacing the active BLE listener. Restarting after cancellation waits for cleanup, and disposal stops the scan once.
