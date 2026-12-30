// swift-tools-version: 5.9
import PackageDescription

// Local persistence and preview state for the example app, not part of the SDK.
let package = Package(
    name: "EvenExampleData",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "EvenExampleData", targets: ["EvenExampleData"])],
    targets: [
        .target(name: "EvenExampleData"),
        .testTarget(name: "EvenExampleDataTests", dependencies: ["EvenExampleData"]),
    ]
)
