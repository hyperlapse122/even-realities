// swift-tools-version: 5.9
import PackageDescription

#if os(Linux)
let combine: [Target] = [.target(name: "Combine", path: "LinuxSupport/Combine")]
#else
let combine: [Target] = []
#endif

// Local persistence and preview state for the example app, not part of the SDK.
let package = Package(
    name: "EvenExampleData",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "EvenExampleData", targets: ["EvenExampleData"])],
    targets: combine + [
        .target(name: "EvenExampleData", dependencies: combine.map { .target(name: $0.name) }),
        .testTarget(name: "EvenExampleDataTests", dependencies: ["EvenExampleData"]),
    ]
)
