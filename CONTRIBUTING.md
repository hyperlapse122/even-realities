# Contributing

Start with [the build instructions](README.md) and [maintenance checks](docs/maintenance.md). Keep code, platform packages and their tests in the same change. Update the current evidence separately from any historical record.

Use a synthetic vector for each new frame codec. Exercise firmware interactions on Renode and distinguish a transport write, a protocol reply, and a device state change. A skipped test or an emulator-only result cannot establish physical compatibility. Record the SDK revision, firmware version, OS, emulator model, exact commands and outstanding failures. For device changes, review [the hardware checklist](docs/migration/physical-ble.md).

Never commit firmware, app dumps, pairing codes, credentials, recordings, health exports or logs containing private data. Keep derived research inputs outside this tree. Follow [the security reporting policy](SECURITY.md), the [code of conduct](CODE_OF_CONDUCT.md) and the terms listed in [NOTICE](NOTICE).
