// swift-tools-version: 6.0
import PackageDescription

let package = Package(
  name: "PizcoSwift",
  platforms: [.iOS(.v17), .macOS(.v14)],
  // Keep the static Kotlin runtime in the final host binary. Automatic linkage can promote
  // overlapping products to separate frameworks, each embedding that runtime (R-229).
  products: [
    .library(name: "PizcoSwift", type: .static, targets: ["PizcoSwift"]),
    .library(name: "PizcoScripted", type: .static, targets: ["PizcoScripted"]),
    // Embedded llama.cpp inference. Device and Mac only: the pinned upstream XCFramework has no
    // iOS Simulator slice (R-152), so nothing that links it can build for the simulator, and this
    // product is left out of the `PizcoSwift-Simulator` scheme. `PizcoSwift` and `PizcoScripted`
    // link no engine and build everywhere.
    .library(name: "PizcoLlama", type: .static, targets: ["PizcoLlama"]),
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
    // llama.cpp itself, at the pinned build. Fetched from the pinned release URL and verified
    // against `pizco-model-llama/pinned.properties`'s checksum by
    // `./gradlew :pizco-model-llama:buildNativeApple`, which also builds the shim beside it.
    .binaryTarget(
      name: "llama",
      path: "../../pizco-model-llama/build/llama-b10978.xcframework"
    ),
    // `pizco-model-llama/native/pizco_llama.{h,c}` — the one C shim, compiled for ios-arm64 and
    // macos-arm64 from the same CMake project as the two JNI libraries.
    .binaryTarget(
      name: "PizcoLlamaC",
      path: "../../pizco-model-llama/build/PizcoLlamaC.xcframework"
    ),
    .target(
      name: "PizcoScripted",
      dependencies: ["PizcoSwift"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
    .target(
      name: "PizcoLlama",
      dependencies: ["PizcoSwift", "PizcoKotlin", "PizcoLlamaC", "llama"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
    .testTarget(
      name: "PizcoSwiftTests",
      dependencies: ["PizcoSwift", "PizcoScripted", "PizcoKotlin"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
    .testTarget(
      name: "PizcoLlamaTests",
      dependencies: ["PizcoLlama", "PizcoSwift"],
      swiftSettings: [.swiftLanguageMode(.v6)]
    ),
  ]
)
