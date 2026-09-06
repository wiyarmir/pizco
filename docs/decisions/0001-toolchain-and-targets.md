# 0001: Toolchain and Targets

- Status: Accepted
  - Revised 2026-09-06 for milestone 1.1
- Date: 2026-09-06

## Context

Pizco is a new Kotlin Multiplatform library (group id `es.wiyarmir.pizco`) starting from an
empty repository scaffold. This record fixes the toolchain versions and target set for the
initial `pizco-core` and `pizco-testing` modules so later tasks build on a stable, verified
foundation.

## Decision

Pinned toolchain versions:

- Kotlin: `2.4.10`
- kotlinx-coroutines: `1.11.0`
- kotlinx-serialization: `1.11.0`
- Android Gradle Plugin (AGP): `9.4.0`
- Turbine: `1.2.1`
- Arrow: `2.2.3`
- Gradle wrapper: `9.7.1`
- JDK: 21 (Temurin), `jvmTarget` 17
- Android `compileSdk`: 36, `minSdk`: 26

Targets built for `pizco-core` and `pizco-testing`:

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
`pizco-core:testAndroidHostTest`, `pizco-testing:testAndroidHostTest`).

### JS test runner

JS tests run under Node.js (`js(IR) { nodejs() }`, task `jsNodeTest`). Browser-based JS testing
is deferred to milestone M4.

### Arrow dependency and context parameters

Arrow `2.2.3` is added to `pizco-core` commonMain as
`api(project.dependencies.platform(libs.arrow.stack))` followed by `api(libs.arrow.core)` — the
BOM/platform form worked directly in KMP commonMain, no catalog fallback to an explicit
`arrow-core` version was needed. `pizco-testing` receives Arrow transitively through
`api(project(":pizco-core"))`.

Kotlin 2.4.10's context parameters (`context(_: Raise<E>)`, `arrow.core.raise.context.ensure`)
compiled and ran across all five targets with **no** `-Xcontext-parameters` compiler flag. No
change was needed to either module's `compilerOptions.freeCompilerArgs`.

### AGP 9.4.0

Bumping AGP from `9.3.2` to `9.4.0` required no changes: the `android { }` block name, the
`withHostTestBuilder {}` API, and the `testAndroidHostTest` task name are unchanged.

### Group id and license

- Group id / root package: `es.wiyarmir.pizco`
- License: Apache-2.0

### llama.cpp spike

The llama.cpp feasibility spike is deferred: no Android NDK is installed on the feasibility
machine, so native llama.cpp integration cannot currently be evaluated.

### Code style

Code style is enforced by the `com.ncorti.ktfmt.gradle` plugin, version `0.27.0` (latest stable
on the Gradle plugin portal at the time of adoption), which bundles ktfmt `0.64`. All three
projects (root and both modules) apply `ktfmt { googleStyle() }` (Google style: 2-space
indentation, 100-column lines) — Kotlin's
default `kotlinlangStyle()` was explicitly not used, per R-27. A root `.editorconfig` mirrors the
same indent size and column limit and enforces `insert_final_newline` for all tracked text files.
`ktfmtCheck` runs as the first Gradle step in CI, before any test target; `ktfmtFormat` is the
local reformat command. The plugin picked up all Kotlin Multiplatform source sets
(`src/*/kotlin`) without additional `srcSetPathExclusionPattern` configuration — `ktfmtCheck`
failed on the pre-ktfmt tree (43 files reported) and passes after `ktfmtFormat`.
