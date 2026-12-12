// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "Pingset",
    platforms: [.macOS(.v14)],
    targets: [
        .executableTarget(name: "Pingset", path: "Sources")
    ]
)
