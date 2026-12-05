# Added runtime size (M5 Task 21)

Label: **build-product sizes on the macOS host, agent run pending acceptance.** This record measures
what the Pizco runtime adds to an Android app and to an iOS app, from paired probes with identical
build settings (P-15). It is not a device measurement and not a store download size. The Android and
iOS figures are separate measurements; no figure combines them.

- Run: 2026-12-05, on the maintainer's macOS host (the self-hosted CI runner, idle per
  `waitidle.sh`), at commit `827f87e` (`feat(examples): size probes in CI`), working tree clean
  (`size.json` records `"workingTree": "clean"`). This page and the files beside it were committed
  in the following commit.
- Pizco `0.2.0`, built from that commit and published into a fresh temporary Maven repository for
  the Android probes. The iOS probes link the local `Pizco.xcframework` and llama.cpp XCFrameworks
  built from that commit (R-512).
- Toolchains: AGP 9.4.0, R8 9.4.14, Gradle 9.7.1, Kotlin 2.4.10; `xcodebuild -version` → Xcode 27.2,
  Build version 27B52.
- Weights: none bundled. `size.sh` fails if either probe carries a `.gguf`; neither did. A model
  is a path given at launch (an intent extra or a launch argument), never an asset.

## Command

```
zsh docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh && examples/size.sh m5 docs/evidence/2026-12-05-runtime-size
```

Exit 0. It wrote [`size.json`](2026-12-05-runtime-size/size.json) and the paired settings files
below.

## The probes

Each pair differs only in the Pizco dependencies and one source file that reaches the runtime
(R-509). Both members of a pair share an entry point that calls `reach`. In the baseline, `reach`
is empty. In the Pizco member, `reach` opens a `Session` and sends one message twice: once over the
HTTP adapter and once over a `LlamaAdapter` from a loaded engine. Each path runs only when its
launch input is present, so the compiler and R8 keep both paths, as they would in a host's build.

- Android: `examples/android/sizeprobe`, flavors `bare` and `pizco` (dimension `runtime`), build
  type `benchmark`. This is `:app`'s build type without signing: release, R8 on, not debuggable,
  profileable. The APKs are unsigned. The only keep file of its own is `proguard-sizeprobe.pro`,
  shared by both flavors, and it holds no rule.
- iOS: `examples/ios` targets `SizeProbeBare` and `SizeProbePizco`, `Perf` configuration, built for
  `generic/platform=iOS` with `CODE_SIGNING_ALLOWED=NO` and `DEPLOYMENT_POSTPROCESSING=YES`, so the
  executables are stripped the way an archive strips them (R-511).

## Paired settings

`size.sh` exits 1 if a pair's settings differ in anything except product name and identifiers.
Both pairs passed.

- Android merged flags: [`settings-android-bare.txt`](2026-12-05-runtime-size/settings-android-bare.txt),
  [`settings-android-pizco.txt`](2026-12-05-runtime-size/settings-android-pizco.txt). They differ
  only in `variant` and `applicationId`. Both have `minifyEnabled=true`, `shrinkResources=false`,
  `debuggable=false`, `profileable=true`, `jniDebuggable=false`,
  `jniLibs.useLegacyPackaging=false`, the proguard files
  `proguard-android-optimize.txt-9.4.0,proguard-sizeprobe.pro`, and `signingConfig=none`.
- Android R8 configuration (`-printconfiguration`, home and repository paths elided):
  [`settings-android-bare-r8.txt`](2026-12-05-runtime-size/settings-android-bare-r8.txt),
  [`settings-android-pizco-r8.txt`](2026-12-05-runtime-size/settings-android-pizco-r8.txt). The
  sections the probe owns are identical once flavor names are normalised. Those sections are AGP's
  optimize file, `proguard-sizeprobe.pro`, AAPT2's rule for `Probe`, and the empty `<unknown>`
  section. The remaining sections differ, and they are listed below as the keep rules behind the
  delta.
- iOS (`xcodebuild -showBuildSettings`, filtered):
  [`settings-ios-bare.txt`](2026-12-05-runtime-size/settings-ios-bare.txt),
  [`settings-ios-pizco.txt`](2026-12-05-runtime-size/settings-ios-pizco.txt). They differ only in
  `PRODUCT_NAME` and `PRODUCT_BUNDLE_IDENTIFIER`. Both have `SWIFT_OPTIMIZATION_LEVEL=-O`,
  `DEAD_CODE_STRIPPING=YES`, `STRIP_INSTALLED_PRODUCT=YES`, `STRIP_STYLE=all` and
  `DEPLOYMENT_POSTPROCESSING=YES`. `GCC_OPTIMIZATION_LEVEL` and `LLVM_LTO` do not appear in Xcode
  27.2's output for these targets, so both files record them as `<unset>`.
  The measured run compared only these keys. Fix round 1 added a comparison of each target's
  whole `-showBuildSettings` block to `size.sh`, with target names and bundle ids normalised. A
  `size.sh` run with that comparison, and the same `-showBuildSettings` invocation run by hand at
  `0a75a36`, both found the two blocks identical.

## Figures

All figures are bytes. In each table, delta = pizco − bare.

### Android (`sizeprobe-<flavor>-benchmark-unsigned.apk`)

| Figure | bare | pizco | delta |
|---|---:|---:|---:|
| `apkBytes` (file size) | 15,846 | 6,370,051 | 6,354,205 |
| `apkDownloadBytes` (`apkanalyzer apk download-size`) | 14,626 | 2,691,054 | 2,676,428 |
| `dexBytes` (uncompressed `classes*.dex`) | 1,044 | 912,516 | 911,472 |
| `nativeLibBytes` `arm64-v8a` (uncompressed `lib/arm64-v8a/*.so`) | 0 | 5,846,392 | 5,846,392 |

The only native library is `libpizco_llama_jni.so`, which comes from `pizco-model-llama`; its only
ABI is `arm64-v8a`. AGP stores native libraries uncompressed (`useLegacyPackaging=false`), so they
make up most of `apkBytes`, and the download size compresses them.

### iOS (`<target>.app`, Perf-iphoneos)

| Figure | bare | pizco | delta |
|---|---:|---:|---:|
| `appBundleBytes` (`du -sk` × 1024) | 81,920 | 13,647,872 | 13,565,952 |
| `executableTextBytes` (`size -m`, app executable `__TEXT`) | 32,768 | 4,374,528 | 4,341,760 |
| `llama.framework` binary bytes | — | 8,070,736 | 8,070,736 |
| `llama.framework` `__TEXT` | — | 4,931,584 | 4,931,584 |
| `Pizco.framework` binary bytes | — | 33,128 | 33,128 |
| `Pizco.framework` `__TEXT` | — | 16,384 | 16,384 |

The Kotlin runtime is linked statically into the app executable (R-229), which is why the
executable's `__TEXT` grows. `Pizco.framework` is a 33,128-byte dynamic framework, embedded
beside it. `llama.framework` is llama.cpp's dynamic framework at the pinned build, embedded as is.

## What contributes to each delta

### Android modules

`size.sh` reports these runtime-classpath coordinates, which only the `pizco` flavor resolves
(`contributingModules` in `size.json`). The grouping below is Gradle's dependency tree for the
`pizco` flavor,
[`dependencies-android-pizco.txt`](2026-12-05-runtime-size/dependencies-android-pizco.txt), and not
a hand grouping. A module is "through Pizco" if a path from `pizco-core`, `pizco-model-http` or
`pizco-model-llama` reaches it. It belongs to the engine if only `ktor-client-okhttp` reaches it.

- Pizco: `pizco-core`, `pizco-model-http`, `pizco-model-llama`, each with its `-android` variant,
  at `0.2.0`.
- Through Pizco: Arrow 2.2.3 (`arrow-core`, `arrow-atomic`, `arrow-annotations`,
  `arrow-exception-utils`, `arrow-stack`), kotlinx-coroutines 1.11.0 (`-core`, `-slf4j`, BOM),
  kotlinx-serialization 1.11.0 (`-core`, `-json`, BOM), kotlinx-io 0.9.1 (`-core`, `-bytestring`),
  Ktor 3.5.2 (`client-core`, `http`, `http-cio`, `io`, `network`, `events`, `serialization`, `sse`,
  `utils`, `websockets`, `websocket-serialization`), `org.slf4j:slf4j-api:2.0.18` and
  `org.jetbrains:annotations:23.0.0`. The engine also requests the Ktor modules, but Pizco needs
  them without it.
- The HTTP engine the host chooses (R-510), reached only through `io.ktor:ktor-client-okhttp:3.5.2`:
  - `ktor-client-okhttp` itself, with its `-jvm` variant;
  - OkHttp 5.3.2 (`okhttp`, `okhttp-android`);
  - Okio 3.17.0 (`okio`, `okio-jvm`);
  - `androidx.startup:startup-runtime:1.2.0`, which `okhttp-android` requests;
  - `androidx.tracing:tracing:1.0.0`, which `startup-runtime` requests;
  - `androidx.annotation:annotation(-jvm):1.9.1`, which `okhttp`, `okhttp-android`,
    `startup-runtime` and `tracing` all request.

  No Pizco module depends on any `androidx` artifact. This share is not Pizco's own, and a host
  with a different engine adds a different amount.
- `org.jetbrains:annotations` resolves at 23.0.0 instead of the baseline's 13.0
  (`replacedModules`).

`size.json` lists every coordinate exactly.

The measured run did not write the tree file. It was added in fix round 1, after the record
commit, and produced at `0a75a36` with this command:

```
zsh docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh && repo="$(mktemp -d)" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q && examples/android/gradlew -p examples/android -PpizcoRepo="$repo" -q :sizeprobe:dependencies --configuration pizcoBenchmarkRuntimeClasspath > docs/evidence/2026-12-05-runtime-size/dependencies-android-pizco.txt
```

`0a75a36` adds only this record, so the dependency declarations and the Pizco build are those of
`827f87e`, where the figures were measured. `examples/android/gradlew -p examples/android -q
:sizeprobe:dependencyInsight --configuration pizcoBenchmarkRuntimeClasspath --dependency <module>`,
run in composite mode for `androidx.tracing`, `androidx.annotation` and `androidx.startup`, gives
the same paths for all three: each one starts at `ktor-client-okhttp`, and none at a Pizco module.
`size.sh` now writes this file itself (fix round 1). A later run of that
`size.sh` into a scratch directory, with this fix applied, reproduced the same tree byte for byte
and the same figures.

### Android keep rules

The probes add no keep rule of their own. The `pizco` flavor's R8 configuration adds the rule sets
below. They are quoted in full under `contributingKeepRules` in `size.json` and in
`settings-android-pizco-r8.txt`.

Through Pizco:

- `io.ktor:ktor-utils-jvm:3.5.2`: volatile fields under `io.ktor.**` and engine containers;
- `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0`: volatile fields and the shared-flow
  `job` fields;
- `org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.11.0`: serializers and companions of
  `@Serializable` classes.

Through the host-chosen engine (R-510):

- `androidx.annotation:annotation-jvm:1.9.1`: `@Keep` and `@DoNotInline`;
- `androidx.startup:startup-runtime:1.2.0`: `Initializer` subclasses;
- `com.squareup.okhttp3:okhttp-android:5.3.2`: `-dontwarn` only;
- AAPT2, from the manifest provider of `androidx.startup`:
  `-keep class androidx.startup.InitializationProvider { <init>(); }`.

No Pizco module ships consumer keep rules.

### iOS modules

The build log shows that only `SizeProbePizco` compiles these Swift package targets:
`PizcoSwift/PizcoSwift`, `PizcoSwift/PizcoKotlin` and `PizcoSwift/PizcoLlama`. It also links the
package's binary targets, which have no compile step and so do not appear in the log:
`Pizco.xcframework` (the Kotlin runtime, statically linked, plus the embedded stub
`Pizco.framework`), `PizcoLlamaC.xcframework` (the C shim, static), and `llama-b10978.xcframework`
(embedded as `llama.framework`). iOS has no keep rules: the linker dead-strips
(`DEAD_CODE_STRIPPING=YES`).

## Limits

- These are build products, not store downloads. Play delivers per-ABI splits and recompresses
  them. The App Store thins and re-signs apps. Neither process ran here.
- `reach` registers no tools, opens a session and sends one message, so the figures cover the
  runtime a minimal host reaches. A host that registers tools or uses more of the API may keep more code.
- The baseline's empty `reach` may account for a few bytes of the baseline (R-509).
