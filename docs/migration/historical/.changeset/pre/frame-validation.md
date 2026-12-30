> Historical evidence from Odd Realities at `15e8ddf`. Paths, examples, package names and test results refer to the source snapshot. Use the repository README for current instructions.

---
"@hyperlapse122/odd-realities-protocol": patch
"@hyperlapse122/odd-realities-react-native": patch
---

Respect small G2 ATT write limits and reject fragment overflow and single-frame truncation. Protocol CRC16 uses a lookup table, and trailing padding and punctuation are processed in a single pass. The mock discovery backend rejects invalid hosts.
