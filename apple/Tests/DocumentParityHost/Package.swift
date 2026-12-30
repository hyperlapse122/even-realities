// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "DocumentParityHost",
    platforms: [.macOS(.v13)],
    dependencies: [.package(path: "../.."), .package(path: "../../ExampleData")],
    targets: [
        .testTarget(name: "DocumentParityTests", dependencies: [
            .product(name: "EvenRealities", package: "apple"),
            .product(name: "EvenExampleData", package: "ExampleData"),
        ]),
    ]
)
