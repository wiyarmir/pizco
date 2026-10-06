// swift-tools-version:6.0
//
// Local package for the M3.3 iPhone feasibility spike. It exists so the spike consumes the
// upstream llama.cpp XCFramework the way the shipping code will: a SwiftPM `binaryTarget` pinned
// by release URL and checksum, never a vendored binary.
//
// The checksum is the one `swift package compute-checksum llama-b10978-xcframework.zip` printed
// for the asset of release b10978.
import PackageDescription

let package = Package(
    name: "LlamaSpikeKit",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "LlamaSpikeKit", targets: ["LlamaSpikeKit"])
    ],
    targets: [
        .binaryTarget(
            name: "llama",
            url: "https://github.com/ggml-org/llama.cpp/releases/download/b10978/llama-b10978-xcframework.zip",
            checksum: "0ff03118782dcdc7d0b949baa3378a3801585359c20640d450a293b55c4d260d"
        ),
        .target(name: "LlamaSpikeKit", dependencies: ["llama"]),
    ]
)
