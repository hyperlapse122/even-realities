# EvenRealities

An **unofficial** Rust SDK, firmware emulator and native examples for Even Realities G2 glasses and the R1 ring. This interoperability research project is not affiliated with Even Realities. No license to third-party materials is granted. See [third-party notices](THIRD_PARTY_NOTICES.md).

This migration is in progress. See the [Korean migration report](docs/migration/report.ko.md) for installation examples, scope and remaining work. The [verification record](docs/migration/verification.md) separates current results from the original application's results. The 43 navigation entries and 154 action IDs are a contract. A matching entry alone says nothing about the corresponding native handler. Physical compatibility is unverified. See [hardware validation](https://github.com/hyperlapse122/even-realities/issues/1).

Run `bash tools/verify-checkout.sh` with a populated Cargo cache to reproduce the offline Rust source check in a clean temporary directory. Add `EVEN_REQUIRE_RENODE=1` to include firmware-backed health comparison. The [native action table](docs/migration/parity/native.tsv) records the remaining application backlog.

## Application identifiers

Both examples use `dev.h82.evenrealities.example`. The Kotlin namespace and Maven group are `dev.h82.evenrealities`. The Android consumer uses `dev.h82.evenrealities.consumer`. The iOS test harness uses `dev.h82.evenrealities.testharness`. The GPUI application uses `dev.h82.evenrealities.emulator`. A bundle ID change creates a separate app sandbox. Existing local data from earlier IDs is not migrated.

## Build from source

Use a Mac with Xcode and its command line tools for Apple builds. Android builds require JDK 17, SDK 36, Build Tools 36.0.0, the Android NDK 29.0.14206865, and ANDROID_HOME. Set ANDROID_NDK_HOME to override the NDK path. Install rustup, Python 3.11+ and a C compiler. The repository pins Rust and the UniFFI runtime and generator. Cargo.lock pins the dependency graph. Run commands at the root.

```sh
rustup show
rustup target add aarch64-apple-darwin x86_64-apple-darwin aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios
rustup target add aarch64-linux-android armv7-linux-androideabi i686-linux-android x86_64-linux-android
cargo test --locked -p even-protocol -p even-sdk -p even-lc3
python3 tools/bindings.py
```

With the [firmware inputs](docs/emulator/consumer.md) available on macOS, run
`bash tools/verify-host.sh` for the Kotlin/JVM and Swift host tests. This checks
the generated host bindings against their Rust sources before running each
suite. A debug build needs `bash tools/verify-host.sh --debug`.

Use `python3 tools/bindings.py mobile` to build both mobile packages from a single source snapshot. For one target use `android`, `apple` or `host`. Build the host fixture separately if you selected only mobile targets. Use `--debug` for faster local iterations. The generator reads the compiled UniFFI metadata and writes disposable output under `target/dist` and `apple/Generated`. Each Android build stages a matching library for JVM unit tests under `target/dist/android/jvm`. Never patch generated files. Rebuild all affected binaries and bindings together after changing an export.

### Android

```sh
cd android
./gradlew :sdk:publish :testing:publish :host-testing:publish :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew -p consumer assembleDebug assembleDebugAndroidTest -PevenRepository="$PWD/sdk/build/repo" -PevenVersion=0.2.0
./gradlew -p host-consumer test -PevenRepository="$PWD/sdk/build/repo" -PevenVersion=0.2.0
```

In the consuming Gradle project's dependency repositories add `maven { url = uri("/absolute/path/to/android/sdk/build/repo") }`. Use `implementation("dev.h82.evenrealities:evenrealities:0.2.0")`. Keep the Maven metadata and its transitive dependencies alongside the AAR. The AAR includes arm64-v8a, armeabi-v7a, x86_64 and x86 native libraries. The minimum SDK is 26.

```kotlin
import dev.h82.evenrealities.EmulatorGattTransport
import dev.h82.evenrealities.EvenRealities

val sdk = EvenRealities(EmulatorGattTransport(url, token))
sdk.startScan()
// Collect sdk.snapshot in the screen's lifecycle. On device selection:
sdk.connect(device.role, device.deviceId)
// When the owner is destroyed:
sdk.close()
```

For BLE, use the Android BLE transport after obtaining the relevant Bluetooth permissions. See the [Compose example](android/app/src/main/kotlin/dev/h82/evenrealities/example/MainActivity.kt) and [Android build notes](android/README.md).

### Apple

```sh
xcrun swift test --package-path apple
xcrun swift test --package-path apple/ExampleData
xcrun swift run --package-path apple/Consumer
xcodebuild -project apple/Example/EvenRealitiesExample.xcodeproj -scheme EvenRealitiesExample -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

In Xcode, add the local `apple` package and select the `EvenRealities` product. The package uses a local XCFramework with arm64 iOS and arm64/x86_64 simulator slices. SwiftPM also supports a local path, as in [Consumer](apple/Consumer/Package.swift). For distribution, keep the manifest, Sources and generated core files together. Platform minimums are iOS 16 and macOS 13. The host testing product is a separate [package](apple/HostTesting/Package.swift).

```swift
import Foundation
import EvenRealities

@MainActor
func start(url: URL, token: String) throws -> EvenRealitiesClient {
    let client = EvenRealitiesClient(transport: try EmulatorTransport(url: url, token: token))
    client.startScan()
    return client
}
// Retain the client, observe its snapshot and call client.connect(device).
// At teardown call await client.close().
```

Use the [SwiftUI example](apple/Example/EvenRealitiesExample/ConnectionScreen.swift) for CoreBluetooth or emulator discovery. Keep pairing codes, tokens, recordings, health data and device identifiers out of logs.

### Verify and install the local distribution

After generating all bindings, publishing all three Maven components and provisioning the firmware below, run the following from the root on macOS.

```sh
python3 tools/packages.py --verify
```

The verifier checks both AARs, the JVM fixture JAR and XCFramework slices. It installs the Swift and Gradle consumers in a temporary directory and runs both host testing suites. A successful run stages the `target/dist/packages` directory with licenses and a SHA-256 inventory. Keep the Swift package directory structure and the relative link in HostTesting intact. Point Maven at the staged `maven/` and SwiftPM at `apple/` or `apple/HostTesting/`. No package is uploaded.

## Run the firmware

Install Renode and make `renode` available on PATH or set EVEN_RENODE. A test host requires the simulator and authorized firmware input. SDK consumers use built packages without Rust, a binding generator, Node.js or Expo. Source builds do not download firmware implicitly.

```sh
python3 knowledge/tools/update/fetch_firmware.py ensure --device all
python3 knowledge/tools/update/fetch_firmware.py ensure --device g2 --version 2.5.1.12
python3 knowledge/tools/update/fetch_firmware.py ensure --device r1 --version 2.5.1.0007
cargo run --locked -p even-emulator-cli -- doctor
cargo run --locked -p even-emulator-cli -- test --all --out target/evidence/scenarios
python3 tools/firmware_tests.py --logs target/evidence/firmware-tests
cargo run --locked -p even-emulator-gpui -- --bridge loopback
```

The ordinary Rust and Kotlin suites skip tests that need firmware, Renode or a private host. `tools/firmware_tests.py` runs them, starts the private hosts itself, and fails if a test fails or is still skipped. It lists the benchmarks and fixture writers that it leaves out. The Kotlin SDK and app suites run side by side, with as many app tests at once as the free CPU allows. Each part keeps its log, test results and firmware events, so a failure can be read without a new run. Use `--suite` and `--only` to run a part, `--jobs` to limit the parallel Renode sessions, and a new `--logs` directory for each run.

The [firmware metadata](knowledge/specs/firmware/README.md) records versions and hashes. Keep all firmware and private research files outside the checkout. The cache defaults to `~/.cache/odd-realities/firmware` for continuity. Set EVEN_FIRMWARE_CACHE to relocate it. Supply an explicit version for comparisons. A default session selects the latest available firmware. The [OTA cold boot suite](docs/emulator/renode-g2.md) additionally needs the 2.4.1.4 source image. See [the emulator manual](docs/emulator/README.md) for HTTP, SSE, stdio, CLI, GPUI, scenarios and board limitations.

Read the [firmware transfer guide](docs/migration/firmware-transfers.md) for the G2 OTA and R1 DFU tests and the supported R1 bindings.

## Test a mobile client

```sh
cargo run --locked -p even-testing --bin even-test-host
```

This starts one firmware session with both lenses. Treat its startup JSON as private. Use `url` and `token` for raw GATT and give only the test runner `controlUrl` and `controlToken`. An Android emulator reaches the host through 10.0.2.2. An iOS simulator can use 127.0.0.1. Stop the host with SIGINT. See [the test API and fixture examples](docs/emulator/consumer.md).

### Run the firmware on another computer

Renode keeps about five CPU threads busy for each session. A computer that also runs simulators can use the firmware of another one on a private network. On the computer with the firmware:

```sh
export EVEN_HOST_KEY="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
python3 tools/host_server.py --listen 192.168.1.10
```

On the client, set the same key and pass `tools/remote-test-host` wherever a tool takes a firmware host:

```sh
export EVEN_HOST_SERVER=192.168.1.10:47820 EVEN_HOST_KEY=...
python3 tools/parity/live.py --host tools/remote-test-host --output target/matrix/ios --udid SIMULATOR_UDID
python3 tools/firmware_tests.py --suite swift --host tools/remote-test-host --logs target/evidence/swift --udid SIMULATOR_UDID
```

The client sees loopback addresses, as with a local host, and the host stops when the client does. Build both sides from the same commit. The key lets a client start firmware sessions, and the traffic is not encrypted, so listen only on a network that you trust or on a VPN address. Repeat `--listen` for more networks. `--limit` sets how many hosts can run at once. The `HostTesting` packages start Renode in their own process and always need it on the client.

To connect a phone or another app directly, start [`even-emu bridge --lan`](docs/emulator/gatt-bridge.md) or the GPUI workbench instead.

## Project map

| Area | Source |
| --- | --- |
| Protocol, frames, updates and service codecs | [even-protocol](crates/even-protocol/src/lib.rs) |
| Session, commands and UniFFI API | [even-sdk](crates/even-sdk/README.md) |
| Audio decoder and vectors | [even-lc3](crates/even-lc3) |
| Test-only host and control protocol | [even-testing](crates/even-testing) |
| Binding generator | [even-bindgen](crates/bindgen) |
| [Rust workspace](Cargo.toml), [board models](assets/renode), [scenarios](scenarios) and [validation scripts](scripts/emulator) | [Configuration](crates/even-emulator-core/src/config.rs) |
| Host engine, CLI, GATT bridge and GPUI | [emulator](docs/emulator/ARCHITECTURE.md) |
| Application libraries, examples and consumers | [Android](android) and [Apple](apple) |
| Research records and confidence levels | [knowledge](knowledge/docs/README.md) |
| Design decisions and references | [architecture](docs/migration/architecture.md) |
| Original file objects, test inventory and actions | [files](docs/migration/files.tsv), [tests](docs/migration/tests.tsv), [navigation](docs/migration/parity/navigation.md), [actions](docs/migration/parity/native.tsv) |
| Reproducibility, updates and audit | [maintenance](docs/maintenance.md) |

Code is Apache-2.0. Original narrative documentation is CC BY 4.0. See [NOTICE](NOTICE), [third-party terms](THIRD_PARTY_NOTICES.md), [LICENSE](LICENSE) and [LICENSE-DOCS](LICENSE-DOCS).
