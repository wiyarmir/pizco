# 0001: Toolchain and Targets

- Status: Accepted
- Date: 2026-09-06

## Context

Pizca is a new Kotlin Multiplatform library (group id `eu.orellana.pizca`) starting from an
empty repository scaffold. This record fixes the toolchain versions and target set for the
initial `pizca-core` and `pizca-testing` modules so later tasks build on a stable, verified
foundation.

## Decision

Pinned toolchain versions:

- Kotlin: `2.4.0`
- kotlinx-coroutines: `1.11.0`
- kotlinx-serialization: `1.11.0`
- Android Gradle Plugin (AGP): `9.3.2`
- Turbine: `1.2.1`
- Gradle wrapper: `9.7.1`
- JDK: 21 (Temurin), `jvmTarget` 17
- Android `compileSdk`: 36, `minSdk`: 26

Targets built for `pizca-core` and `pizca-testing`:

1. `jvm()`
2. Android, via the `com.android.kotlin.multiplatform.library` AGP plugin
3. `iosArm64()`
4. `iosSimulatorArm64()`
5. `js(IR) { nodejs() }`

Wasm is deferred (not built in this scaffold).

### Android plugin

The `com.android.kotlin.multiplatform.library` plugin (AGP 9.3.2) accepted the `android { }`
block name directly inside `kotlin { }` as specified by the brief — the deprecated
`androidLibrary { }` alias was not needed. `withHostTestBuilder {}` was used to enable a JVM
("host") unit test variant; the resulting task is `testAndroidHostTest` (per module:
`pizca-core:testAndroidHostTest`, `pizca-testing:testAndroidHostTest`).

### JS test runner

JS tests run under Node.js (`js(IR) { nodejs() }`, task `jsNodeTest`). Browser-based JS testing
is deferred to milestone M4.

### Group id and license

- Group id / root package: `eu.orellana.pizca`
- License: Apache-2.0

### llama.cpp spike

The llama.cpp feasibility spike is deferred: no Android NDK is installed on the feasibility
machine, so native llama.cpp integration cannot currently be evaluated.
