# Apple live consumer evidence — 2026-09-14

Tested source: `7cad9ec` (PR #8 head `3010a72` plus the live cancellation assertion).
The cancellation test waits for a model text delta before cancelling (R-114).

| Configuration | Value |
|---|---|
| Server | Local Ollama HTTP API, version `0.32.14`, `http://127.0.0.1:11434/v1` |
| Model | `qwen3.8:27b-mlx`, safetensors / MLX nvfp4 |
| Model digest | `5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e` |
| Host | macOS 26.3 (25D125), arm64 |
| Toolchain | Xcode 26.4 (17E192), Swift 6.3, Kotlin 2.4.10, Gradle 9.7.1, JDK 21 |
| Simulator | iPhone 16, iOS 18.4 |
| Artifact | Release static Pizco XCFramework, deployment targets macOS 14 / iOS 17 |
| Results | 36 tests in 5 suites passed on each destination; 4 live tests per destination, zero skips |

Commands executed from the repository root (both exit 0):

```sh
PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 PIZCO_HTTP_MODEL=qwen3.8:27b-mlx TEST_RUNNER_PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 TEST_RUNNER_PIZCO_HTTP_MODEL=qwen3.8:27b-mlx bash swift/PizcoSwift/build.sh
./gradlew ktfmtCheck jvmTest :pizco-interop-apple:macosArm64Test :pizco-interop-apple:iosSimulatorArm64Test :pizco-interop-apple:headerCheck :tools:apple-header-check:test
```

The `TEST_RUNNER_` variables explicitly forward the configuration to xcodebuild's test processes.
No API key was supplied. Each destination printed `live subset ENABLED` and zero skips.
The build script verified byte-for-byte framework identity against Gradle's output and 79 Pizco
Objective-C classes in each test executable; deployment targets were read from the binary slices.

These are compatibility checks: a Swift tool executes and is recorded, text deltas arrive,
cancellation ends a run after model output, and recreation advances the stored revision.
They establish local HTTP interoperability through Ktor Darwin on macOS and iOS Simulator.
They do not establish physical-device behavior, process-death recovery, embedded inference,
model quality, or repeated-run reliability.

## Test output excerpts

### macos

```text
[pizco] live subset ENABLED on macOS: PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 PIZCO_HTTP_MODEL=qwen3.8:27b-mlx
✔ Test "live: streamed deltas arrive" passed after 5.609 seconds.
✔ Test "live: cancelling ends a real run" passed after 10.359 seconds.
✔ Test "live: a Swift tool round trip against a real model" passed after 11.427 seconds.
✔ Test "live: a recreated session advances the revision" passed after 12.486 seconds.
✔ Test run with 36 tests in 5 suites passed after 12.496 seconds.
```

### ios

```text
[pizco] live subset ENABLED on iOS Simulator: PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 PIZCO_HTTP_MODEL=qwen3.8:27b-mlx
✔ Test "live: cancelling ends a real run" passed after 2.783 seconds.
✔ Test "live: streamed deltas arrive" passed after 3.967 seconds.
✔ Test "live: a recreated session advances the revision" passed after 5.551 seconds.
✔ Test "live: a Swift tool round trip against a real model" passed after 6.419 seconds.
✔ Test run with 36 tests in 5 suites passed after 6.441 seconds.
```

## CI evidence

[Self-hosted CI run 34834999329](https://github.com/wiyarmir/pizco/actions/runs/34834999329)
passed at `3010a7270658a6aadf366ef4549e6c27c2e4df72`, including Apple facade,
Swift consumer, Swift probe and unchanged probe-log checks. This CI run predates R-114;
the local run above exercises that additional assertion. CI is separate from live-model evidence.
