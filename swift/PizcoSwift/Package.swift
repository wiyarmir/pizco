// swift-tools-version: 6.0
import PackageDescription

let package = Package(
  name: "PizcoSwift",
  platforms: [.iOS(.v17), .macOS(.v14)],
  products: [
    .library(name: "PizcoSwift", targets: ["PizcoSwift"]),
    .library(name: "PizcoScripted", targets: ["PizcoScripted"]),
  ],
  targets: [
    .binaryTarget(
      name: "Pizco",
      path: "../../pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework"
    ),
    .target(
      name: "PizcoKotlin",
      dependencies: ["Pizco"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
    .target(
      name: "PizcoSwift",
      dependencies: ["PizcoKotlin"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
    .target(
      name: "PizcoScripted",
      dependencies: ["PizcoSwift"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
    .testTarget(
      name: "PizcoSwiftTests",
      dependencies: ["PizcoSwift", "PizcoScripted", "PizcoKotlin"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
  ]
)
