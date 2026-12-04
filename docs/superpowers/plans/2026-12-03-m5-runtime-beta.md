# Milestone 5 — Runtime beta — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
>
> **Execution method: subagent-driven** (the maintainer's standing instruction; do not ask). A fresh implementer subagent per task, a fresh reviewer subagent between tasks, a whole-branch review at the end. Codex is the approver at every checkpoint named **CX-n** below; the maintainer is asked for exactly one thing in this milestone, the device session of Task 22 (spec §3.3, R-447 B3).

**Goal:** Make Pizco adoptable by a real host: tagged 0.x releases of `pizco-core`, `pizco-model-http`, `pizco-testing` and the example `shared-domain` on GitHub Packages with remotely verified JVM and Android consumers and a getting-started path from them; ordered text and image parts in user messages with images by reference, capability-checked and bounded, under session format 2; and release-configuration runtime performance records from the Pixel 11 Pro and the iPhone 13 mini that close R-238.

**Architecture:** Three phases in the spec's order, each ending in a checkpoint (Phase A's closes with the executed-guide commit, P-6). Phase A adds the version generator, POM/repository configuration, release tooling (`tools/release/`), a tag-only `release` job, a new standalone `examples/jvm` consumer and a new `examples/android/remote` consumer module, and ends by tagging `v0.1.0` on today's text-only API. Phase B changes `Message.User` to ordered parts, adds `ImageRef`/`ImageSource`/`ImageLimits`/`ImageInput`, a shared session codec at format 2, HTTP parts encoding, llama refusal and the Apple/Swift bridge, and ends by tagging `v0.2.0`. Phase C adds an Android `benchmark` build type with a separate instrumentation module, an iOS `Perf` configuration and scheme, size probes, and the device session.

**Tech Stack:** Kotlin 2.4 Multiplatform (JVM, Android, iosArm64, iosSimulatorArm64, macosArm64, JS), kotlinx.serialization, coroutines, Arrow, Ktor client, Gradle `maven-publish`, GitHub Actions on the self-hosted macOS runner, GitHub Packages (Maven), Android Gradle Plugin (`com.android.application`, `com.android.test`, Gradle Managed Devices), Swift 6 / SwiftPM / XcodeGen, bash and `python3` for release and device tooling, `codex-cli` as approver.

**Spec:** `docs/superpowers/specs/2026-12-03-m5-runtime-beta-design.md` (approved by codex in the maintainer's stead, R-445…R-447). Section numbers below (§n) are the spec's. Executors read the spec, `AGENTS.md`, and this plan.

## Global Constraints

- Branch `m5-runtime-beta` (spec commit `949ac49`, roadmap row 5 `5d291c3`). One PR for the milestone, **merged with a merge commit, never squashed or rebased** (R-447 B2). Conventional-commit subjects; no AI-attribution trailers of any kind; never reply to PR comments or reviews.
- **Verification matrix (governs every task).** Every task passes `./gradlew ktfmtCheck jvmTest :evaluation:test`. A task touching any `commonMain` (including `pizco-testing`, `shared-domain`, `pizco-model-*` main sources) also passes `./gradlew testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest`. A task touching `pizco-interop-apple`, `swift/`, or any type the facade exports (core message, model or session API) also passes `./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck :tools:apple-header-check:test` and `swift/PizcoSwift/build.sh`. A task touching `examples/android` passes `examples/android/build.sh`; `examples/browser`, `examples/browser/build.sh`; `examples/ios`, `examples/ios/build.sh`; `examples/jvm`, `examples/jvm/build.sh`; `pizco-model-llama`, `:pizco-model-llama:jvmTest`; `tools/release`, `tools/release/tests/release-tools-test.sh`. **A task's own Verify step names the minimum; the matrix rows for every area the task's diff touches are always added to it, never subtracted.**
- **ktfmt:** run `./gradlew ktfmtFormat` as its own invocation first, then the verification command that starts with `ktfmtCheck`. Never put `ktfmtFormat` and `ktfmtCheck` in one Gradle invocation. The standalone builds (`examples/jvm`, `examples/android`) are formatted with their own wrapper the same way.
- **Machine discipline (the self-hosted CI runner is this Mac).** This applies to work an agent launches **locally, outside CI**: before every local Gradle, build-script, `xcodebuild`, Ollama or device invocation, `zsh docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh` exits 0; while a CI job is active, no local Gradle, build script, commit, push or tag. Scripts executed *by* CI (`build.sh`, `remote.sh`, the `release` job) never call `waitidle.sh` — inside CI it would wait on its own `Runner.Worker`.
- **Tags and releases:** tags are annotated, pushed once, **never moved, deleted or re-pushed**. GitHub Packages versions are immutable: never delete or overwrite one. Any release run that fails consumes its version; the retry bumps the patch (`0.1.0` → `0.1.1`) with the same scope and a new tag (P-3).
- **Never in a push/pull-request job:** `packages: write`. Workflow-level `permissions: contents: read`; only the `release` job widens to `contents: read, packages: write`; the dispatch-only `guide` job has `packages: read`.
- **Coordinates:** group `es.wiyarmir.pizco` (`pizcoGroup`), registry `https://maven.pkg.github.com/wiyarmir/pizco`, credentials `PIZCO_PACKAGES_USER`/`PIZCO_PACKAGES_TOKEN`, falling back to `GITHUB_ACTOR`/`GITHUB_TOKEN`. Published modules: `pizco-core`, `pizco-model-http`, `pizco-testing`, `shared-domain`. **Never published to GitHub Packages:** `pizco-model-llama`, `pizco-interop-apple`, `evaluation`.
- **Image limits (core defaults, configurable downward only):** media types `image/jpeg`, `image/png`, `image/webp`; at most **4** images per user message; at most **5 MiB** (5 242 880 bytes) per image; at most **8** images and **20 MiB** (20 971 520 bytes) per request; bytes are the compressed file bytes before base64; every occurrence counts toward request limits.
- **Session format:** `SESSION_FORMAT_VERSION = 2`; a missing `formatVersion` means **1, permanently**; every v2 write contains `"formatVersion":2` explicitly; any other value → `StoreFailure.IncompatibleFormat`.
- Tests assert domain effects (repository state, ledger, `ScriptedModelAdapter.requests.size`, persisted `SessionState`, revisions, manifest entries), not only text or wire output.
- Rulings taken during the build go to `docs/decisions/rulings.md`, numbered from **R-448** in the order taken; design goes to the new ADR 0014 (publication, image input) and ADR 0010's evidence section (performance); follow-ups to `docs/roadmap.md`; observations contradicting this plan go to its Findings log at the end. Never publish a command in a doc that was not run **before the commit that publishes it**; a command scheduled to run later (by CI, a tag, a device session) is not published until a record cites its run.
- No JVM blocking locks around coroutine-visible state; blocking file I/O on `Dispatchers.IO`.
- **Codex checkpoints.** Each CX-n step writes a prompt to `$SCRATCH/cx-<n>-prompt.md` (`$SCRATCH` is the session scratchpad, outside the repo) naming the artefacts by path and commit, quoting the spec sections that apply, and ending "Reply with your findings, then exactly one final line: `VERDICT: APPROVED` or `VERDICT: CHANGES REQUIRED`." It runs `.claude/codex-review.sh "$SCRATCH/cx-<n>.md" < "$SCRATCH/cx-<n>-prompt.md"`, or, when that wrapper is absent, `source ~/.nvm/nvm.sh && nvm use stable >/dev/null && codex exec -s read-only -C /Volumes/sourcecode/pizca --color never -o "$SCRATCH/cx-<n>.md" - < "$SCRATCH/cx-<n>-prompt.md"`. Anything but `VERDICT: APPROVED` is a review: verify each finding, fix, re-run the checkpoint. **Recording approvals (P-22):** the prompt names the exact reviewed commit SHA and, for evidence, the SHA-256 of every reviewed artefact file; the approval is recorded as a ruling ("codex, in the maintainer's stead, CX-n, <date>, reviewed `<sha>` / artefact hashes …") in the **next** commit after the reviewed one. Reviewed commits are never amended or rebased, and tags are never rewritten to include the ruling.

## Plan rulings (CX-0 decisions on the spec's open points)

Codex reviewed P-1…P-17 at CX-0 round 1 (`$SCRATCH/docs/cx0-r1.md`): P-1, P-3, P-4, P-5, P-10, P-12, P-14, P-15, P-16, P-17 accepted; P-2, P-7, P-8, P-9 accepted with the clarifications written into them below; P-6, P-11 and P-13 decided otherwise, and the text below is codex's decision; X1–X3 became P-19…P-21; P-18 and P-22 answer findings 10 and 7. Task 0 records all of them as R-449…R-470. Tasks cite them as P-n.

- **P-1 Release job and the required check.** The `release` job lives in `.github/workflows/ci.yml`, runs only when `startsWith(github.ref, 'refs/tags/v')`, and declares `needs: build`. A tag push already triggers `build` on the tagged commit (`on: push` has no filter), so a successful `needs: build` in the same tag workflow *is* the tagged-commit build gate; the job never reads the checks API.
- **P-2 Manifest provenance.** The release job publishes first to a fresh local staging repository and checks it against the expected inventory (Task 2). The manifest lists **every immutable publication payload** in staging — module metadata (`.module`), POMs, binary artifacts (`.jar`, `.aar`, `.klib`), sources jars and any other published file — and excludes exactly two classes: Maven's mutable, registry-generated `maven-metadata.xml` (and its sidecars), and derivative checksum sidecars `*.md5`, `*.sha1`, `*.sha256`, `*.sha512`. It then publishes the same build outputs (reproducible archives, up-to-date tasks) to GitHub Packages, downloads **every** manifest path from the registry and compares size and SHA-256. Any mismatch fails the release. Consumers then verify against the manifest.
- **P-3 Version consumption.** Any failed release run consumes its version, whether or not anything was uploaded, because its tag cannot be moved. The retry is the next patch with the same scope and a new tag.
- **P-4 Consumer provenance check.** One script, `tools/release/verify-provenance.py`, walks the consumer run's isolated Gradle user home (`caches/modules-2/files-2.1/es.wiyarmir.pizco/**`) — the original downloaded `.module`, `.pom`, `.jar`, `.aar`, `.klib` files, before any Android transform — and requires every file to match the manifest at its exact path (module, version, file name) and SHA-256, every version to equal the release version, and every required module to be present. It serves both consumers. The existing `:app:verifyPizcoResolution` is unchanged.
- **P-5 Android remote consumer shape.** The dedicated remote consumer is a new application module `examples/android/remote` in the same standalone build, not a product flavor of `:app` (a flavor would rename every `:app` task `build.sh`, `device.sh` and `:deathtest` depend on). `:app` and its embedded configuration stay for §3.
- **P-6 The executed guide (codex's decision).** Script membership is not execution evidence. The "From published artifacts" guide is committed only **after** its exact flow has run against the immutable release: (1) the release record commit adds `docs/evidence/<date>-release-v<x>/release-manifest.json` — this committed file is how a developer obtains the manifest (they have repository read access, R-447 B1); (2) a `workflow_dispatch` run of the `guide` job executes the guide's commands verbatim on that commit with `GITHUB_TOKEN` (`packages: read`); (3) the guide commit cites that run. Checkpoint completion requires that post-release documentation commit, and Phase B starts only after it. This is a narrow sequencing adjustment to the spec's "checkpoint holds §1.1–1.5 with docs": the tag holds §1.1–1.4 and the guide follows it in the checkpoint's closing commit.
- **P-7 Format-1 migration.** `Message.User`'s serializer is strict (no legacy `text` key). The shared codec migrates format 1 structurally: every `{"type":"user","text":t}` becomes `{"type":"user","content":[{"type":"text","text":t}]}`, preserving user text byte-exact and every unrelated payload untouched, then decodes as format 2. The seven llama prepare fixtures under `pizco-model-llama/fixtures/prepare/` are rewritten to the content form in the same commit (they are the only committed `Message` JSON).
- **P-8 Send-time rejection.** `send(parts)` validates the new message against the **effective** limits (core ∩ adapter `imageInput`); an adapter with `imageInput == null` therefore rejects an image at `send()`. Validation (including reading the bytes) runs **before any store access** — before `loadTracked()`/`loadNormalisedSessionState`, which can create a session, normalise a dangling run or trim history through CAS — so a rejection makes zero store loads that create, zero CAS calls, zero events, zero model calls, even on a session that was never opened. It returns `RunResult.Failed(RunId(<fresh from idGenerator>), RunFailure(code, message), BudgetUsage())`; that run id is never persisted.
- **P-9 Failure codes.** All four are run-level `FailureCodes`. `UNSUPPORTED_INPUT = "unsupported_input"`: no image capability, or a media type outside the effective set. `IMAGE_LIMIT_EXCEEDED = "image_limit_exceeded"`: a declared size or count beyond an effective ceiling (checked before any read), or **observed** bytes beyond the effective per-image ceiling. `IMAGE_DIGEST_MISMATCH = "image_digest_mismatch"`: a length or SHA-256 discrepancy within the ceiling. `IMAGE_UNAVAILABLE = "image_unavailable"`: no source configured, the source reports the image missing, the source fails with I/O (any non-cancellation throwable), or it violates the reader contract. Cancellation is never mapped: it propagates.
- **P-10 Digests and encoding.** SHA-256 is an internal incremental pure-Kotlin implementation in `pizco-core` `commonMain` (no new dependency), tested against the FIPS 180-4 known-answer vectors and across chunk boundaries; base64 is `kotlin.io.encoding.Base64`.
- **P-11 Bounded Kotlin image reading (codex's decision).** Core owns allocation and read sizes. `ImageSource.open(id)` returns an `ImageReader?`; core allocates one buffer of `ref.byteCount + 1` bytes (only after the declared size passed the ceiling check), calls `read(buffer, offset, maxBytes)` with `maxBytes ≤ 65 536` and never more than the remaining buffer, and stops after `ref.byteCount + 1` bytes. `close()` is always called once (in `finally`, under `NonCancellable`). Resolved bytes travel only in the transient `ModelRequest.images: Map<ImageRef, ByteArray>`.
- **P-12 Host request format 2.** The Apple facade's `HostModelRequest` always writes `format: 2` and accepts only an explicit `2`: a missing or any other value is rejected, in Kotlin and Swift. It carries `images: [{"id","mediaType","byteCount","sha256","data"}]` with `data` base64. `LlamaBridge` rejects any request carrying an image.
- **P-13 Bounded Swift image reading (codex's decision).** Swift exposes the same pull shape: `ImageSource.open(id:) async throws -> (any ImageReader)?`, `ImageReader.read(maxBytes:) async throws -> Data?` (nil = end) and `close() async`. The facade requests at most 65 536 bytes per read and never more than the remaining `byteCount + 1`; a `Data` longer than requested is a contract violation (`IMAGE_UNAVAILABLE`), discarded without copying further; Kotlin-side cancellation cancels the Swift task through `HostCancelToken` and still closes the reader.
- **P-14 Performance harness shape.** Android: `benchmark` build type on `:app` plus a `com.android.test` module `examples/android/perf`; each record comes from its own `am instrument` invocation (fresh process, proven by distinct pids). iOS: a `Perf` configuration (Release plus `SWIFT_ACTIVE_COMPILATION_CONDITIONS: PERF`) and scheme `PizcoExamplePerf` on `PizcoExampleDevice`; each record from its own `devicectl … --terminate-existing` launch (distinct pids). Thermal gating per Task 19/20: a fresh probe independent of measured runs, a fixed recorded cooldown, a timeout.
- **P-15 Size measurement.** Paired probes with identical, recorded build settings — Android `examples/android/sizeprobe` flavors `bare`/`pizco`, iOS targets `SizeProbeBare`/`SizeProbePizco` — differing only in the Pizco dependencies and one source file that reaches the runtime. Weights are never bundled. The record names exactly which modules and keep rules contribute to each delta.
- **P-16 Version bumps.** `pizcoVersion` stays `0.1.x` for Phase A and is bumped to `0.2.0` before the image release, with patch retries as necessary.
- **P-17 Live image smoke.** A second test in `LiveSmokeTest`, gated by `PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_MODEL` **and** `PIZCO_HTTP_IMAGE_INPUT=1`; the image is a fixed generated PNG held as a byte constant `FixtureScripts.SMOKE_PNG` (never a photo); transport assertions only; its recording is registered in `FixtureScripts.byName` with terminal expectations and replays deterministically.
- **P-18 History and retention.** Image validation and image failures never discard history and never strip, rewrite or drop image parts. The existing, explicit retention is unchanged: `SessionConfig.maxTranscriptMessages` (default 200) trims oldest unprotected groups on persist and reopen, and `TailContextSelector` (default 40 messages) bounds the selected context. Docs never claim the runtime retains all history forever. Recorded in ADR 0014 and tested (Task 12).
- **P-19 Over-limit context (X1).** Document only; the default selector does not silently skip images. If the selected context exceeds the image limits, every request build with that context fails `IMAGE_LIMIT_EXCEEDED`/`UNSUPPORTED_INPUT`; recovery is host-controlled context selection that keeps message/tool groups intact (for example a smaller tail). With the default finite tail the failure ends once the offending messages leave the window. A regression shows recovery through host context selection.
- **P-20 Benchmark keep rules (X2).** Keep only the cross-APK entry points the `:perf` harness calls; the evidence record lists those exact keep rules, states that the kept classes are neither shrunk nor obfuscated (R8 still optimizes everything else), and never presents the figures as unrestricted R8 output.
- **P-21 Live smoke prerequisite (X3).** If Ollama or `qwen3.8:27b-mlx` is absent, Task 14 stops and reports; nothing is pulled automatically. The live smoke remains an exit requirement: the `v0.2.x` checkpoint cannot be declared complete without its record.
- **P-22 Recording approvals.** See Global Constraints, "Recording approvals": exact reviewed commit SHA and artefact hashes, recorded in the following commit, no amend, no tag rewrite.

## Review Focus

Inputs the spec implies that no task's tests would otherwise exercise, most likely first, each pinned by the named test in its owning task:

1. A legacy v1 session whose user text contains `"\n"`, `"\""`, unicode or is the empty string, which a JSON-level migration could mangle — `SessionStateCodecTest.legacyUserTextMigratesVerbatim` (Task 9).
2. The same `ImageRef` repeated in two selected messages, which a dedupe-before-count would under-count — `ImageRequestBuildTest.aRepeatedImageCountsEveryOccurrence` (Task 12).
3. An `ImageReader` that never reaches its end, or supplies more bytes than the reference declares — `ImageReadTest.anEndlessSourceIsCutJustPastTheDeclaredSize` (Task 11).
4. A `send(parts)` cancelled while its image is being read — `ImageSendTest.cancellingWhileReadingLeavesNoTrace` (Task 11).
5. An image message the `ContextSelector` dropped out of the window, which must be neither read nor required — `ImageRequestBuildTest.anImageOutsideTheSelectedContextIsNeitherReadNorRequired` (Task 12).

## File map

| area | files (created or changed) | responsibility |
|---|---|---|
| version, publication | root `build.gradle.kts`, `pizco-core/build.gradle.kts`, `pizco-core/src/versionTemplate/…/PizcoVersion.kt`, `Pizco.kt`; the four modules' `build.gradle.kts` | generated `Pizco.VERSION`, group, POM, GitHub Packages repository |
| release tooling | new `tools/release/{stage-check.py,manifest.py,verify-registry.sh,verify-provenance.py,tests/release-tools-test.sh}` | staging checks, manifest, registry and consumer provenance |
| CI | `.github/workflows/ci.yml` | permissions, `release` job, new consumer and tool steps |
| JVM consumer | new `examples/jvm/` (standalone build, `build.sh`, `remote.sh`) | dinner feature from published artifacts |
| Android consumer | new `examples/android/remote/`, `examples/android/{settings.gradle.kts,build.sh}`, new `examples/android/remote.sh` | remote Android consumer |
| message model | `pizco-core/…/Messages.kt`, new `…/Images.kt`, `…/session/SessionState.kt`, new `…/session/SessionStateCodec.kt`, `…/session/SessionStore.kt` | parts, refs, format 2, shared codec |
| image runtime | new `…/runtime/ImageResolution.kt`, new `…/internal/Sha256.kt`, `…/runtime/{Session.kt,TurnEngine.kt,RunResult.kt}`, `…/model/ModelAdapter.kt`, `pizco-testing/…/ScriptedModelAdapter.kt` | validation, resolution, capability |
| stores | `examples/android/app/…/store/FileSessionStore.kt`, `examples/browser/…/storage/IndexedDbSessionStore.kt`, `pizco-interop-apple/…/Store.kt` | shared codec |
| HTTP | `pizco-model-http/…/{OpenAiChatConfig.kt,OpenAiChatAdapter.kt,RequestEncoder.kt}`, `…/replay/{Outbound.kt,RequestMatcher.kt}`, `fixtures/` | parts on the wire, masking |
| llama | `pizco-model-llama/…/{Prepare.kt,LlamaCodes.kt}`, `fixtures/prepare/*.json` | refusal, fixture migration |
| Apple, Swift | `pizco-interop-apple/…/{HostModelJson.kt,LlamaBridge.kt,SessionHandle.kt,Adapters.kt,Pizco.kt}`, new `…/Images.kt`, `exported-symbols.txt`; `swift/PizcoSwift/Sources/PizcoSwift/{Protocols.swift,Session.swift,Bridges.swift}` | parts, image source, host format 2 |
| performance | `examples/android/app/build.gradle.kts`, new `examples/android/{perf/,sizeprobe/,perf.sh}`, `examples/ios/PizcoExample/{project.yml,App/Perf/}`, new `examples/ios/perf.sh`, new `examples/size.sh` | benchmark builds, runners, size |
| docs | new `docs/decisions/0014-publication-and-image-input.md`, ADR 0009, ADR 0010, `docs/{getting-started.md,runtime-reference.md,roadmap.md,evidence/README.md}`, `README.md`, `docs/decisions/rulings.md` | records |

Abbreviations: `core/…` = `pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/`; `coreTest/…` = `pizco-core/src/commonTest/kotlin/es/wiyarmir/pizco/`; `http/…` = `pizco-model-http/src/commonMain/kotlin/es/wiyarmir/pizco/model/http/`; `httpJvm/…` = `pizco-model-http/src/jvmMain/kotlin/es/wiyarmir/pizco/model/http/`; `apple/…` = `pizco-interop-apple/src/appleMain/kotlin/es/wiyarmir/pizco/interop/apple/`.

---

### Task 0: Record the plan's rulings

**Files:**
- Modify: `docs/decisions/rulings.md` (append R-448 = CX-0 plan approval, naming the approved plan file's SHA-256 and rounds; then R-449…R-470 for P-1…P-22 in order)
- Add: this plan

- [ ] **Step 1: CX-0.** Round 1 returned CHANGES REQUIRED (`$SCRATCH/docs/cx0-r1.md`); this revision answers it. Re-run with the revised plan, the round-1 review and the spec; iterate until `VERDICT: APPROVED`.
- [ ] **Step 2: Append the rulings** — R-448 the approval (plan SHA-256 as reviewed); one row per P-n, status `active`, `Why` quoting the spec sentence or CX-0 finding it resolves; P-6, P-11, P-13 marked "codex decided otherwise than proposed" with the proposal in one line.
- [ ] **Step 3: Commit** `docs(m5): implementation plan and plan rulings R-448…R-470`.

---

## Phase A — Publication and integration (§1). Text-only API; no image-input commit before Task 7 is complete.

### Task 1: Generated `Pizco.VERSION` and the root group

**Files:**
- Create: `pizco-core/src/versionTemplate/es/wiyarmir/pizco/PizcoVersion.kt` (template, not a source dir)
- Modify: `pizco-core/build.gradle.kts` (generation task, `commonMain` srcDir, jvmTest system property), `core/…/Pizco.kt:4`, root `build.gradle.kts:9-12`
- Test: `coreTest/…/PizcoSmokeTest.kt`, new `pizco-core/src/jvmTest/kotlin/es/wiyarmir/pizco/PizcoVersionGenerationTest.kt`

**Interfaces:**
- Produces: `internal const val PIZCO_VERSION: String` (generated into `build/generated/pizcoVersion/es/wiyarmir/pizco/PizcoVersion.kt`); `public const val VERSION: String = PIZCO_VERSION` in `Pizco`.
- Produces: task `:pizco-core:generatePizcoVersion` (a `Sync` with `expand("version" to pizcoVersion)`, `inputs.property("version", pizcoVersion)`), registered with `kotlin.sourceSets.commonMain { kotlin.srcDir(generatePizcoVersion) }` so `sourcesJar` and every compilation depend on it. No task class in the build script (configuration cache, R-160).

- [ ] **Step 1: Write the failing tests.**
  - `PizcoVersionGenerationTest.versionEqualsTheGradleProperty`: `assertEquals(System.getProperty("pizco.gradlePropertiesVersion"), Pizco.VERSION)`; the `jvmTest` task sets that property by loading `rootProject.file("gradle.properties")` with `java.util.Properties` (independently of the generator).
  - `PizcoSmokeTest.versionIsSet` becomes `versionIsSemantic`: `assertTrue(Regex("""\d+\.\d+\.\d+""").matches(Pizco.VERSION))` (no literal anywhere in tests).
- [ ] **Step 2: Run** `./gradlew :pizco-core:jvmTest --tests '*PizcoVersionGenerationTest*'` → FAIL (property unset).
- [ ] **Step 3: Implement** the template (`internal const val PIZCO_VERSION: String = "${version}"`), the `Sync`, the srcDir, the system property; `Pizco.VERSION = PIZCO_VERSION`; root `allprojects { group = providers.gradleProperty("pizcoGroup").get() … }`.
- [ ] **Step 4: Prove generation.** Temporarily set `pizcoVersion=0.1.99` in `gradle.properties`, run `./gradlew :pizco-core:jvmTest --tests '*PizcoVersion*'` → PASS, then `git checkout gradle.properties`. Record the run in the commit body.
- [ ] **Step 5: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck` → PASS (the facade compiles `Pizco.VERSION`).
- [ ] **Step 6: Update R-127** in `rulings.md` (status `implemented; constant generated since M5`) and ADR 0009's "Generating the constant from the property is a follow-up" sentence to a one-line note that it is generated (M5). **Commit** `build: generate Pizco.VERSION from pizcoVersion and read the root group from pizcoGroup`.

### Task 2: Publication metadata, GitHub Packages repository and the inventory check

**Files:**
- Modify: root `build.gradle.kts` (one `subprojects { plugins.withId("maven-publish") { … } }` block; reproducible archives for every `AbstractArchiveTask`)
- Modify: `pizco-core`, `pizco-model-http`, `pizco-testing`, `examples/shared-domain` `build.gradle.kts` (each sets `extra["pizcoPomDescription"]`; nothing else)
- Create: `tools/release/inventory.json`, `tools/release/stage-check.py`, `tools/release/manifest.py`, `tools/release/tests/release-tools-test.sh`
- Modify: `.github/workflows/ci.yml` (workflow-level `permissions: contents: read`; steps "Release tools self-test" and "Publication check" in `build`)

**Interfaces:**
- Produces: for every publication of a project that applies `maven-publish` **and** sets `pizcoPomDescription`: POM `name` = artifactId, `description`, `url` `https://github.com/wiyarmir/pizco`, licence `Apache-2.0` / `https://www.apache.org/licenses/LICENSE-2.0.txt`, `scm { url; connection = "scm:git:https://github.com/wiyarmir/pizco.git" }`; and a second repository `GitHubPackages` at the registry URL with credentials from `PIZCO_PACKAGES_USER`/`PIZCO_PACKAGES_TOKEN` else `GITHUB_ACTOR`/`GITHUB_TOKEN` (read lazily, so configuring without credentials succeeds). `pizco-model-llama` sets no description and never gets the `GitHubPackages` repository.
- Produces: `shared-domain` description: `"Example only: the dinner-planner reference feature used by Pizco's consumers and evaluation. No independent API stability promise."` (§1.3).
- Produces: `tools/release/inventory.json` — the **expected publication inventory**, per module: the root publication (`<m>-<v>.module`, `<m>-<v>.pom`, `<m>-<v>-sources.jar`, plus every other root file a real staging run shows, e.g. the metadata `<m>-<v>.jar` / `-kotlin-tooling-metadata.json`, listed by name pattern after reading Step 4's first run) and one entry per target with its artifactId suffix and artifact type: `pizco-core`, `pizco-model-http`, `pizco-testing` → `jvm` (`.jar`), `android` (`.aar`), `iosarm64`, `iossimulatorarm64`, `macosarm64` (`.klib`), `js` (`.klib`); `shared-domain` → the same without `macosarm64`. Each target entry requires `.module`, `.pom`, the artifact and `-sources.jar`.
- Produces: `python3 tools/release/stage-check.py <repo> <version> <inventory.json>` exits 0 or prints one line per violation and exits 1. It checks: every inventory file exists; the root `.module` names exactly the inventory's targets (no more, no fewer) and every `available-at.url`/`files[].url` resolves to an existing file; every POM has name, description, url, licence `Apache-2.0`, scm url; every version directory equals `<version>`; no module outside the inventory (in particular `pizco-model-llama`, `pizco-interop-apple`, `evaluation`) is present.
- Produces: `python3 tools/release/manifest.py <repo> <version> <tag> <commit> > release-manifest.json` writing `{"group":"es.wiyarmir.pizco","version":…,"tag":…,"commit":…,"files":[{"path":…,"sha256":…,"size":…}]}`, paths relative to the repo root, sorted; it includes every file except `maven-metadata.xml*` and `*.md5|*.sha1|*.sha256|*.sha512` (P-2).
- Produces: the four explicit publication tasks used everywhere a check publishes: `:pizco-core:publishAllPublicationsToEvidenceRepository :pizco-model-http:publishAllPublicationsToEvidenceRepository :pizco-testing:publishAllPublicationsToEvidenceRepository :examples:shared-domain:publishAllPublicationsToEvidenceRepository` (never the root aggregate, which also publishes `pizco-model-llama`).

- [ ] **Step 1: Write the failing self-test** `tools/release/tests/release-tools-test.sh` (bash, fake repos under `mktemp -d` generated from `inventory.json`), cases:
  - `complete repo passes` → stage-check exit 0.
  - `whole target removed` — delete `pizco-core-iosarm64/` **and** its variants from the root `.module` → exit 1, message `pizco-core: missing target iosarm64`.
  - `target artifact missing`, `target POM missing`, `target sources jar missing`, `root sources jar missing` → exit 1 each, naming the file.
  - `extra target in root metadata` (a `linuxx64` variant) → exit 1.
  - `available-at points nowhere` → exit 1.
  - `POM without licence` → exit 1.
  - `pizco-model-llama present` → exit 1.
  - `manifest lists POMs, modules, artifacts and sources; excludes maven-metadata and sidecars; sorted; sha256 equals shasum -a 256`.
- [ ] **Step 2: Run** `tools/release/tests/release-tools-test.sh` → FAIL (scripts absent).
- [ ] **Step 3: Implement** the inventory, both scripts (stdlib `python3` only) and the Gradle configuration.
- [ ] **Step 4: Run** `repo=$(mktemp -d) && ./gradlew <the four explicit publication tasks> -PpizcoEvidenceRepo="$repo"`, read `find "$repo" -type f | sort`, complete `inventory.json`'s root patterns from what the root publication really contains (no target may be dropped to make the check pass), then `python3 tools/release/stage-check.py "$repo" 0.1.0 tools/release/inventory.json` → exit 0. If a target in the inventory is not produced, or root metadata references an unpublished variant, diagnose (AGENTS.md); never weaken the check. The CI "Publication check" step runs exactly this sequence.
- [ ] **Step 5: Run** `tools/release/tests/release-tools-test.sh` → PASS; `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS; `./gradlew :pizco-model-llama:tasks --all | grep -c ToGitHubPackages` → `0`; `./gradlew :pizco-core:tasks --all | grep -c 'ToGitHubPackagesRepository'` → non-zero.
- [ ] **Step 6: Commit** `build: POM metadata, GitHub Packages repository and the inventory check for the four published modules`.

### Task 3: `examples/jvm` — the JVM consumer

**Files:**
- Create: `examples/jvm/{settings.gradle.kts,build.gradle.kts,gradle.properties,gradlew,gradlew.bat,gradle/wrapper/*}` (wrapper copied from the root build, same distribution)
- Create: `examples/jvm/src/main/kotlin/es/wiyarmir/pizco/example/jvm/DinnerDemo.kt`
- Create: `examples/jvm/src/test/kotlin/es/wiyarmir/pizco/example/jvm/{DinnerScriptedTest.kt,DinnerReplayTest.kt,DinnerFixtureAuthoring.kt,CountingDecorator.kt}`
- Create: `examples/jvm/src/main/resources/fixtures/dinner-save-plan.json` (on the application classpath: `DinnerDemo` and the tests load it with `ClassLoader.getResource`)
- Create: `tools/release/verify-provenance.py`; extend `tools/release/tests/release-tools-test.sh`
- Create: `examples/jvm/build.sh` (local evidence mode), `examples/jvm/remote.sh` (registry mode)
- Modify: `.github/workflows/ci.yml` (step "JVM consumer": `examples/jvm/build.sh`)

**Interfaces:**
- Consumes: `DinnerService`, `DinnerTools.registry(service, clock, decorator)`, `ToolDecorator`, `InMemoryPlanRepository`, `PlanRepository.list()/ledger()`, `DinnerInstructions.SYSTEM`, `ScriptedModelAdapter(steps)` and `.requests`, `FixtureReplayEngine(fixture)` and `.violations`/`.consumed`, `OpenAiChatAdapter`, `OpenAiChatConfig` — all by Maven coordinates.
- Produces: settings modes. `-PpizcoRepo=<path>` → `exclusiveContent { forRepository { maven(file repo) }; filter { includeGroup("es.wiyarmir.pizco") } }`; otherwise the registry URL with `PasswordCredentials` from `PIZCO_PACKAGES_USER`/`PIZCO_PACKAGES_TOKEN` else `GITHUB_ACTOR`/`GITHUB_TOKEN`. `mavenCentral()` for everything else. No `includeBuild`, no `mavenLocal()`. `-PpizcoVersion=<v>` is required (`error("pass -PpizcoVersion=<release version>")`).
- Produces: dependencies `es.wiyarmir.pizco:pizco-core`, `:pizco-model-http`, `:shared-domain`, `:pizco-testing` (main, for the scripted mode) at `pizcoVersion`.
- Produces: `python3 tools/release/verify-provenance.py --manifest <m> --gradle-home <h> --version <v> --require <module>...` (exit 0/1, one line per violation): every file under `<h>/caches/modules-2/files-2.1/es.wiyarmir.pizco/` must have a manifest entry for its file name under its `<module>/<version>/` path with equal SHA-256; every version directory equals `<v>`; every `--require` module has at least one file.
- Produces: `examples/jvm/build.sh` — publishes the four modules to a `mktemp` repo with the four explicit tasks (Task 2), writes a manifest from it with `manifest.py`, runs `./gradlew -p examples/jvm --gradle-user-home "$home" ktfmtCheck test run -PpizcoRepo=… -PpizcoVersion=<pizcoVersion> --rerun-tasks` with a fresh `mktemp` Gradle home, then `verify-provenance.py --require pizco-core pizco-core-jvm pizco-model-http pizco-model-http-jvm pizco-testing pizco-testing-jvm shared-domain shared-domain-jvm`.
- Produces: `examples/jvm/remote.sh <version> <manifest>` — the same Gradle invocation without `-PpizcoRepo`, a fresh Gradle home, then the same provenance check against `<manifest>`. The guide (Task 7) shows this exact command line only after the `guide` job has run it (P-6).

- [ ] **Step 1: Write the failing tests.**
  - `DinnerScriptedTest.savesOnePlanThroughTheScriptedModel`: script `search_recipes` → `save_plan` (operation id `SaveOperation.operationId("plan-1", 1)`) → respond. Assert `RunResult.Completed`; `repository.list().single().planId == "plan-1"`; `repository.ledger().size == 1`; `counts == mapOf("search_recipes" to 1, "save_plan" to 1)` from `CountingDecorator`; `adapter.requests.size == 3`.
  - `DinnerScriptedTest.aReplayedSaveWritesOnce`: the script repeats the identical `save_plan` call in a later turn → `repository.ledger().size == 1`, `counts["save_plan"] == 2`, the second tool result is a success carrying the same `SavedPlan`.
  - `DinnerReplayTest.savesOnePlanFromTheCommittedFixture`: `OpenAiChatAdapter` over `HttpClient(FixtureReplayEngine(fixture))` → `Completed`, `engine.violations.isEmpty()`, `engine.consumed == fixture.interactions.size`, `repository.ledger().size == 1`, `counts["save_plan"] == 1`.
  - `release-tools-test.sh` adds: `provenance passes on matching cache`, `cached file not in manifest → exit 1`, `sha differs → exit 1`, `version directory differs → exit 1`, `required module absent → exit 1`.
- [ ] **Step 2: Author the fixture.** `DinnerFixtureAuthoring.regenerate` (`@Ignore`d, like `FixtureAuthoringTest`) runs the dinner script through `FixtureRecorder(MockEngine(scripted SSE), config)` and writes `src/main/resources/fixtures/dinner-save-plan.json`. Run it once deliberately in local mode, read the diff, re-`@Ignore`. Model name in the fixture: `fixture-model`.
- [ ] **Step 3: Run** `examples/jvm/build.sh` → FAIL until the sources exist; implement `DinnerDemo.main` (runs the replay path and prints the saved plan id and ledger size), the tests, the two scripts and `verify-provenance.py`.
- [ ] **Step 4: Run** `tools/release/tests/release-tools-test.sh` → PASS; `examples/jvm/build.sh` → exit 0, prints `provenance: ok`, the four `*-jvm` module names, and `DinnerDemo`'s output `saved plan-1, ledger 1` (the `run` task loads the fixture from the application classpath).
- [ ] **Step 5: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 6: Commit** `feat(examples): standalone JVM consumer of the published artifacts with provenance check`.

### Task 4: `examples/android/remote` — the Android remote consumer

**Files:**
- Create: `examples/android/remote/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/kotlin/es/wiyarmir/pizco/example/remote/RemoteActivity.kt}`
- Create: `examples/android/remote/src/androidTest/kotlin/es/wiyarmir/pizco/example/remote/RemoteDinnerTest.kt`, `src/test/kotlin/…/RemoteDinnerUnitTest.kt`
- Modify: `examples/android/settings.gradle.kts` (third mode `-PpizcoRemote=true`; `include(":remote")`), `examples/android/build.sh` (also runs `:remote:testDebugUnitTest :remote:api34DebugAndroidTest --rerun` in evidence mode and asserts both executed, like the existing loop)
- Create: `examples/android/remote.sh <version> <manifest>`

**Interfaces:**
- Consumes: Task 3's provenance script; the dinner API as in Task 3.
- Produces: `:remote` application `es.wiyarmir.pizco.example.remote`, `minSdk 26`, `compileSdk 36`, depends on `pizco-core`, `pizco-model-http`, `shared-domain` (implementation) and `pizco-testing` (test and androidTest) at `pizcoVersion`; **no** `pizco-model-llama`, no embedded code. Runs on the existing `api34` managed device.
- Produces: settings modes — evidence (`-PpizcoRepo`), composite (none, as today), remote (`-PpizcoRemote=true`): `exclusiveContent` for `es.wiyarmir.pizco` on the registry with the credentials of Task 3. In remote mode `includeBuild` is never added and `pizcoVersion` comes from `-PpizcoVersion` (required), not `../../gradle.properties`.
- Produces: `remote.sh` — fresh `mktemp` Gradle home, `./gradlew -PpizcoRemote=true -PpizcoVersion=<v> :remote:testDebugUnitTest :remote:api34DebugAndroidTest --rerun`, asserts both tasks executed (same grep as `build.sh`), then `verify-provenance.py --require pizco-core pizco-core-android pizco-model-http pizco-model-http-android shared-domain shared-domain-android pizco-testing`.

- [ ] **Step 1: Write the failing tests.** `RemoteDinnerTest.savesOnePlanThroughTheScriptedModel` and `RemoteDinnerTest.aReplayedSaveWritesOnce` (instrumented, on `api34`) with the assertions of Task 3's two scripted tests; `RemoteDinnerUnitTest` runs the first case on the JVM unit classpath.
- [ ] **Step 2: Run** `examples/android/build.sh` → FAIL (`:remote` absent).
- [ ] **Step 3: Implement** the module, settings mode, `build.sh` additions and `remote.sh`. `:app`'s `verifyPizcoResolution` and its required modules are unchanged.
- [ ] **Step 4: Run** `examples/android/gradlew -p examples/android ktfmtFormat`, then `examples/android/build.sh` → exit 0; the record shows `:remote:api34DebugAndroidTest` executed with 2 tests passed.
- [ ] **Step 5: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 6: Commit** `feat(examples): Android remote-consumer module without the embedded engine`.

### Task 5: The `release` and `guide` jobs

**Files:**
- Create: `tools/release/verify-registry.sh`; extend `tools/release/tests/release-tools-test.sh`
- Modify: `.github/workflows/ci.yml` (`on.workflow_dispatch` with inputs; new jobs `release` and `guide`; `build` gets `if: github.event_name != 'workflow_dispatch'`)

**Interfaces:**
- Consumes: `inventory.json`, `stage-check.py`, `manifest.py`, `verify-provenance.py`, `examples/jvm/remote.sh`, `examples/android/remote.sh`, `PizcoVersionGenerationTest`.
- Produces: `tools/release/verify-registry.sh <manifest> <registry-url>` — for **every** manifest path, `curl -fsS -u "$user:$token"` the file, compare size and SHA-256; one line per mismatch or 404; exit 1 on any. Credentials as in Task 2.
- Produces: job `release`, in this order:

```yaml
release:
  needs: build
  if: startsWith(github.ref, 'refs/tags/v')
  runs-on: self-hosted
  permissions: { contents: read, packages: write }
  steps:
    # checkout, JDK 21, Android SDK (as build), Gradle
    - name: Version assertions        # tag minus v == pizcoVersion; PizcoVersionGenerationTest passes
    - name: Stage                     # the four explicit tasks -> $RUNNER_TEMP/staging; stage-check.py with inventory.json
    - name: Manifest                  # manifest.py -> $RUNNER_TEMP/release-manifest.json
    - name: Publish                   # the four :<m>:publishAllPublicationsToGitHubPackagesRepository
    - name: Verify registry           # verify-registry.sh on every manifest path
    - name: JVM consumer (remote)     # examples/jvm/remote.sh "$VERSION" "$MANIFEST"
    - name: Android consumer (remote) # examples/android/remote.sh "$VERSION" "$MANIFEST"
    - name: Upload manifest           # actions/upload-artifact, name release-manifest-<tag>, if: always()
```

  `env` on the job: `PIZCO_PACKAGES_USER: ${{ github.actor }}`, `PIZCO_PACKAGES_TOKEN: ${{ secrets.GITHUB_TOKEN }}`. The version assertion fails with `tag v<x> != pizcoVersion <y>`. No step deletes or re-publishes anything.
- Produces: job `guide` (P-6), `if: github.event_name == 'workflow_dispatch'`, `permissions: { contents: read, packages: read }`, inputs `version` and `manifest` (a repository path). It checks out the dispatched ref and runs, verbatim and in this order, the commands the guide will show: `export PIZCO_PACKAGES_USER=…`/`PIZCO_PACKAGES_TOKEN=…` (from `github.actor`/`GITHUB_TOKEN`), then `examples/jvm/remote.sh "<version>" "<manifest>"`. It fails if the manifest path does not exist in the checkout. It never has `packages: write`.

- [ ] **Step 1: Write the failing self-test cases** in `release-tools-test.sh`, using a local `python3 -m http.server` over a fake repo as the "registry" (credentials sent only when set): `registry matches manifest → exit 0`; `one file differs → exit 1 naming the path`; `one file missing (404) → exit 1`; `a POM listed in the manifest is checked like any other file`.
- [ ] **Step 2: Run** `tools/release/tests/release-tools-test.sh` → FAIL; implement `verify-registry.sh` → PASS.
- [ ] **Step 3: Implement** both jobs. Validate with `ruby -ryaml -e 'YAML.load_file(".github/workflows/ci.yml")'` → exit 0; `grep -n "packages: write" .github/workflows/ci.yml` prints exactly one line, inside `release`; `grep -n "packages: read" .github/workflows/ci.yml` prints exactly one line, inside `guide`.
- [ ] **Step 4: Commit** `ci: tag-only release job and dispatch-only guide job`. Both are exercised for the first time by Task 7.

### Task 6: ADR 0014 (publication)

**Files:**
- Create: `docs/decisions/0014-publication-and-image-input.md` (Status, Context, Decision §Publication only; Task 17 adds §Image input — no placeholder heading before then)
- Modify: ADR 0009 (§Publications: one-line pointers to ADR 0014 for the JVM consumer and the registry), `docs/decisions/rulings.md` (rulings taken in Tasks 1–6)
- Draft, **not committed:** `$SCRATCH/getting-started-published.md` — the "From published artifacts" section, finalised and committed in Task 7 after its run (P-6)

- [ ] **Step 1: Write ADR 0014 §Publication**: the four modules and their targets (the inventory), version source, POM, registry and immutability policy, release job order, manifest contents and exclusions, P-1…P-6, consumers, deferrals (Maven Central, signing, XCFramework/SwiftPM, browser acceptance, llama). It quotes no command that has not run; commands appear in the release records instead.
- [ ] **Step 2: Draft the guide section** in `$SCRATCH`: registry URL and why it is private (R-447 B1); credentials as environment variables `PIZCO_PACKAGES_USER`/`PIZCO_PACKAGES_TOKEN`, outside CI a classic PAT scoped `read:packages`, stated as configuration with **no PAT-specific command**; how to obtain the manifest (the committed `docs/evidence/<date>-release-v<x>/release-manifest.json`); the `settings.gradle.kts` `exclusiveContent` block and dependency lines copied from `examples/jvm`; the command `examples/jvm/remote.sh <version> docs/evidence/<date>-release-v<x>/release-manifest.json` and what it asserts; `shared-domain` labelled an example; JVM/Android publication is not the brief's whole distribution promise.
- [ ] **Step 3: Commit** `docs(m5): ADR 0014 publication`.

### Task 7: CHECKPOINT — tag `v0.1.0`, release record, executed guide

**Files:**
- Create: `docs/evidence/<date>-release-v0.1.0/release-manifest.json`, `docs/evidence/<date>-release-v0.1.0.md`
- Modify: `docs/getting-started.md` (the drafted section, final command lines), `docs/decisions/rulings.md`

No local commits, pushes or Gradle while a CI job is active. Never move, delete or re-push a tag.

- [ ] **Step 1: Branch green.** `git push origin m5-runtime-beta`; `gh run watch $(gh run list --branch m5-runtime-beta --limit 1 --json databaseId -q '.[0].databaseId') --exit-status` → exit 0 (`build` green on the head commit, including "Release tools self-test", "Publication check", "JVM consumer" and "Android consumer").
- [ ] **Step 2: Preconditions** (all must hold): working tree clean; `git log --oneline main..HEAD` contains no image-input commit; `grep pizcoVersion gradle.properties` → `pizcoVersion=0.1.0`; `git ls-remote --tags origin v0.1.0` prints nothing; `gh api /users/wiyarmir/packages/maven/es.wiyarmir.pizco.pizco-core/versions` → 404 or no `0.1.0` entry.
- [ ] **Step 3: CX-1.** Prompt: the exact head SHA, the Phase A diff (`git diff 5d291c3..<sha>`), §1, R-447 B1/B4, P-1…P-6; ask whether `<sha>` is fit to tag `v0.1.0`. Iterate to `APPROVED` (a fix makes a new SHA; re-run on it).
- [ ] **Step 4: Tag** exactly the approved SHA: `git tag -a v0.1.0 -m "Pizco 0.1.0 (text-only runtime beta checkpoint)" <sha>`; `git push origin v0.1.0`.
- [ ] **Step 5: Watch.** `run=$(gh run list --branch v0.1.0 --workflow ci.yml --limit 1 --json databaseId -q '.[0].databaseId')`; `gh run watch "$run" --exit-status`. Expected: `build` then `release` green; `gh run view "$run" --json jobs -q '.jobs[].conclusion'` → all `success`.
- [ ] **Step 6: On failure:** do not retry the tag. `gh run view "$run" --log-failed`; diagnose; fix on the branch, bump `pizcoVersion` to `0.1.1` in the fix commit (P-3); repeat from Step 1 with `v0.1.1`. The record lists every consumed version and its cause.
- [ ] **Step 7: Release record commit.** `gh run download "$run" -n release-manifest-v0.1.0 -D docs/evidence/<date>-release-v0.1.0/`; write the record: tag, tagged SHA, run URL, job conclusions, inventory, file count and the manifest's SHA-256 (`shasum -a 256`), both consumers' passed test counts from the log, "PAT authentication not executed" (R-447 B1) unless a maintainer PAT was supplied, consumed versions; CX-1 ruling naming the reviewed SHA (P-22). Commit `docs(evidence): v0.1.0 release record and manifest`; push; wait for the branch run to finish.
- [ ] **Step 8: Execute the guide.** `gh workflow run ci.yml --ref m5-runtime-beta -f version=0.1.0 -f manifest=docs/evidence/<date>-release-v0.1.0/release-manifest.json`; watch that run with `gh run watch … --exit-status` → `guide` green; its log shows `provenance: ok` against the committed manifest.
- [ ] **Step 9: Guide commit.** Move the drafted section into `docs/getting-started.md` with exactly the command lines the `guide` run executed; add the guide run URL to the release record. Commit `docs(m5): getting started from the published v0.1.0 artifacts`; push.
- [ ] **Step 10: Checkpoint complete** only when Steps 7–9 are on the branch. Phase B starts after this.

## Phase B — Bounded image input (§2). Starts only after Task 7 is complete (release record and executed guide committed).

### Task 8: Phase B guard

- [ ] **Step 1:** All hold, else stop and report: `git tag --list 'v0.1.*' --merged HEAD` non-empty; that tag's run concluded `success` for `build` and `release`; `docs/evidence/*-release-v0.1.*.md` cites a green `guide` run; `docs/getting-started.md` contains the "From published artifacts" section.

### Task 9: User parts, image references, session format 2 and the shared codec

**Files:**
- Create: `core/…/Images.kt`, `core/…/session/SessionStateCodec.kt`
- Modify: `core/…/Messages.kt:31-35`, `core/…/session/SessionState.kt:16,124-125`, `core/…/session/SessionStore.kt:25-95` (KDoc and `InMemorySessionStore` via codec)
- Modify: `pizco-model-llama/fixtures/prepare/*.json` (seven files, user messages to content form — P-7)
- Test: `coreTest/…/MessagesTest.kt`, new `coreTest/…/session/SessionStateCodecTest.kt`, `coreTest/…/session/InMemorySessionStoreTest.kt`, `coreTest/…/session/SessionStateTest.kt`

**Interfaces:**
- Produces (`es.wiyarmir.pizco`):

```kotlin
@Serializable public sealed interface UserPart {
  @Serializable @SerialName("text") public data class Text(val text: String) : UserPart
  @Serializable @SerialName("image") public data class Image(val ref: ImageRef) : UserPart
}
@Serializable public data class ImageRef(val id: String, val mediaType: String, val byteCount: Long, val sha256: String)
// init: id not blank; byteCount > 0; sha256 matches [0-9a-f]{64}

@Serializable @SerialName("user")
public data class User(val content: List<UserPart>) : Message {
  public constructor(text: String)            // = listOf(UserPart.Text(text))
  public val text: String                     // Text parts joined with "\n"; not serialized
  // init: content not empty
}
```

- Produces (`es.wiyarmir.pizco.session`): `SESSION_FORMAT_VERSION = 2`; `SessionState.formatVersion` annotated `@EncodeDefault(EncodeDefault.Mode.ALWAYS)`;

```kotlin
public object SessionStateCodec {
  public const val LEGACY_FORMAT_VERSION: Int = 1
  public fun encode(state: SessionState): JsonObject
  public fun encodeToString(state: SessionState): String
  context(_: Raise<StoreFailure>) public fun decode(element: JsonObject): SessionState
  context(_: Raise<StoreFailure>) public fun decodeFromString(json: String): SessionState
}
```

  `decode`: `formatVersion` absent or `1` → P-7 migration then decode, result has `formatVersion == 2`; `2` → decode; anything else → `IncompatibleFormat(found, 2)`; any parse/serialization failure → `StoreFailure.Io("corrupt session state", e)`. It never touches revisions. `SessionStore`'s KDoc names the codec as the required decoder.

- [ ] **Step 1: Write the failing tests.**
  - `MessagesTest.textConstructorIsOneTextPart`: `Message.User("hi") == Message.User(listOf(UserPart.Text("hi")))`.
  - `MessagesTest.textJoinsTextPartsWithNewlineAndSkipsImages`: parts `[Text("a"), Image(ref), Text("b")]` → `text == "a\nb"`; image-only → `""`.
  - `MessagesTest.userSerializesAsOrderedContent`: encoding with `PizcoJson` is exactly `{"type":"user","content":[{"type":"text","text":"a"},{"type":"image","ref":{"id":"i1","mediaType":"image/png","byteCount":3,"sha256":"<64 hex>"}},{"type":"text","text":"b"}]}`; decoding it back is equal.
  - `MessagesTest.legacyUserTextKeyIsRejectedByTheMessageSerializer`: `{"type":"user","text":"hi"}` → `SerializationException`.
  - `MessagesTest.emptyContentAndBadRefsAreRejected`: `User(emptyList())`, `ImageRef("", …)`, `byteCount = 0`, uppercase or 63-char `sha256` → `IllegalArgumentException`.
  - `SessionStateCodecTest.v2WriteCarriesFormatVersionExplicitly`: `encodeToString(state)` contains `"formatVersion":2`.
  - `SessionStateCodecTest.missingVersionMeansOneAndMigrates` and `explicitVersionOneMigrates`: a committed v1 JSON literal (an active `GENERATING` run, two completed `ActionRecord`s with their `ActionKey`s, a ledger-bearing `ToolResult`, user messages) decodes to a state whose transcript users are `User(listOf(Text(t)))`, `formatVersion == 2`, and `activeRun`, `completedActions` (keys, statuses), `runHistory` equal field by field to the v1 values.
  - `SessionStateCodecTest.legacyUserTextMigratesVerbatim` (Review Focus 1): texts `"a\nb"`, `"q\"uote"`, `"ñ🍕"`, `""` survive migration byte-exact.
  - `SessionStateCodecTest.unknownVersionIsIncompatible`: `3` and `0` → `IncompatibleFormat(3, 2)`, `IncompatibleFormat(0, 2)`.
  - `SessionStateCodecTest.legacyReaderRejectsAV2Record`: an inline copy of the v1 rule (`(formatVersion ?: 1) != 1 → IncompatibleFormat(found, 1)`) applied to `encode(state)` → `IncompatibleFormat(2, 1)`.
  - `InMemorySessionStoreTest.loadingAV1RecordDoesNotRewriteIt`: seed the internal entry with v1 text via a test-only `InMemorySessionStore.seedRaw(id, revision, json)` (`internal`), `load` → migrated state, revision unchanged; the stored string is byte-identical after load; the next `compareAndSet` writes `"formatVersion":2` at `revision + 1`.
  - Existing `SessionStateTest` JSON literals with `"type":"user","text"` are updated to the content form; a renamed copy keeps the old literal as the legacy fixture.
- [ ] **Step 2: Run** `./gradlew :pizco-core:jvmTest` → FAIL.
- [ ] **Step 3: Implement** the types, codec and `InMemorySessionStore` delegation; rewrite the seven prepare fixtures (mechanical; no other field changes). Every other `Message.User(text)` call site compiles unchanged; fix only call sites that used `copy(text = …)`, if any.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-model-llama:jvmTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck :tools:apple-header-check:test` and `swift/PizcoSwift/build.sh` → PASS (includes `pizco-model-llama`'s fixture suites over the rewritten files).
- [ ] **Step 5: Commit** `feat(core): ordered user parts, image references and session format 2 with a shared codec`.

### Task 10: Every store on the shared codec

**Files:**
- Modify: `examples/android/app/src/main/kotlin/es/wiyarmir/pizco/example/store/FileSessionStore.kt:81-95`, `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbSessionStore.kt:86-99`, `apple/…/Store.kt:196-208`, `apple/…/Mapping.kt` (any `SESSION_FORMAT_VERSION` use)
- Test: `examples/android/app/src/test/…/store/FileSessionStoreTest.kt`, `examples/browser/src/jsTest/…/IndexedDbSessionStoreTest.kt`, `pizco-interop-apple/src/appleTest/…/StoreAdapterTest.kt`

**Interfaces:**
- Consumes: `SessionStateCodec.decode/encode` (Task 9). Each store keeps its own envelope (revision) and replaces only the state decode/encode.

- [ ] **Step 1: Write the failing tests**, the same three per store (`<Store>Test.v1RecordWithoutVersionLoadsMigrated`, `v1RecordWithVersionOneLoadsMigrated`, `v2WriteIsExplicitAndLoadDoesNotRewrite`): user text is migrated, revision unchanged, the stored bytes (file text, IndexedDB value, host JSON) unchanged by load, the next write contains `"formatVersion":2`. Plus `unknownVersionIsIncompatible` (`3` → `IncompatibleFormat(3, 2)`) where the store has none.
- [ ] **Step 2: Run** each store's suite → FAIL.
- [ ] **Step 3: Implement** — delete each private `decode`'s version logic in favour of the codec.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck :tools:apple-header-check:test`, `swift/PizcoSwift/build.sh`, `examples/android/build.sh`, `examples/browser/build.sh`, `examples/ios/build.sh` → PASS.
- [ ] **Step 5: Commit** `refactor(examples,apple): every session store decodes through SessionStateCodec`.

### Task 11: Bounded image reading, limits, digests and validation at `send()`

**Files:**
- Create: `core/…/internal/Sha256.kt`, `core/…/runtime/ImageResolution.kt`
- Modify: `core/…/Images.kt` (add `ImageSource`, `ImageReader`, `ImageLimits`), `core/…/model/ModelAdapter.kt:12` (`ImageInput`, `ModelCapabilities.imageInput`), `core/…/runtime/Session.kt` (`SessionConfig`, `send(parts)`), `core/…/runtime/TurnEngine.kt:152-197` (new pre-load validation), `core/…/runtime/RunResult.kt:14-29`
- Test: new `coreTest/…/internal/Sha256Test.kt`, `coreTest/…/runtime/ImageReadTest.kt`, `coreTest/…/runtime/ImageSendTest.kt`; a counting `SessionStore` wrapper in `coreTest/…/runtime/CountingStore.kt` (counts `load` and `compareAndSet`)

**Interfaces:**
- Produces (`es.wiyarmir.pizco`, P-11):

```kotlin
public fun interface ImageSource {
  /** Opens image [id] for reading, or returns null when the host no longer has it. */
  public suspend fun open(id: String): ImageReader?
}
public interface ImageReader {
  /**
   * Copies at most [maxBytes] (> 0) bytes into [buffer] at [offset], suspending until at least one
   * byte is available; returns the count copied (1..maxBytes), or -1 at the end of the image.
   * Must honour cancellation.
   */
  public suspend fun read(buffer: ByteArray, offset: Int, maxBytes: Int): Int
  /** Releases the reader; core calls it exactly once, also after failure or cancellation. */
  public suspend fun close()
}

public data class ImageLimits(
  val mediaTypes: Set<String> = DEFAULT_MEDIA_TYPES,
  val maxImagesPerMessage: Int = 4,
  val maxBytesPerImage: Long = 5_242_880,
  val maxImagesPerRequest: Int = 8,
  val maxBytesPerRequest: Long = 20_971_520,
) { public companion object { public val DEFAULT_MEDIA_TYPES: Set<String> = setOf("image/jpeg", "image/png", "image/webp") } }
// init: mediaTypes ⊆ DEFAULT_MEDIA_TYPES; 0 ≤ each count ≤ default; 0 ≤ each size ≤ default

// SessionConfig gains: val imageSource: ImageSource? = null, val imageLimits: ImageLimits = ImageLimits()
public suspend fun Session.send(parts: List<UserPart>, events: EventSink? = null): RunResult

// FailureCodes gains (P-9):
public const val UNSUPPORTED_INPUT: String = "unsupported_input"
public const val IMAGE_UNAVAILABLE: String = "image_unavailable"
public const val IMAGE_DIGEST_MISMATCH: String = "image_digest_mismatch"
public const val IMAGE_LIMIT_EXCEEDED: String = "image_limit_exceeded"
```

- Produces (`es.wiyarmir.pizco.model`; send-time validation needs it):

```kotlin
public data class ImageInput(val mediaTypes: Set<String>, val maxImagesPerRequest: Int, val maxBytesPerImage: Long, val maxBytesPerRequest: Long)
public data class ModelCapabilities(val structuredActions: Boolean, val streaming: Boolean, val imageInput: ImageInput? = null)
```

  Effective limits: media types intersected; per-request count and bytes and per-image bytes = the minimum of core and adapter; per-message count from core.
- Produces (internal): `internal class Sha256 { fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size); fun digestHex(): String }`; `internal data class EffectiveImageLimits(mediaTypes, maxImagesPerMessage, maxBytesPerImage, maxImagesPerRequest, maxBytesPerRequest)`; `internal fun ImageLimits.effective(input: ImageInput?): EffectiveImageLimits?` (null when `input == null`); `internal fun validateMessage(parts: List<UserPart>, limits: EffectiveImageLimits?): RunFailure?` (media types, per-message count, declared per-image size; no I/O); `internal suspend fun readImage(source: ImageSource?, ref: ImageRef, limits: EffectiveImageLimits): Either<RunFailure, ByteArray>`:
  1. `ref.byteCount > limits.maxBytesPerImage` → `IMAGE_LIMIT_EXCEEDED` (no open).
  2. `source == null` or `open` returns `null` → `IMAGE_UNAVAILABLE`; `open` throwing a non-cancellation throwable → `IMAGE_UNAVAILABLE`.
  3. Allocate `ByteArray(ref.byteCount + 1)`; loop `read(buffer, total, min(65_536, buffer.size - total))` until `-1` or `total == buffer.size`. A return of `0`, `< -1` or `> maxBytes`, or a throwing `read` → `IMAGE_UNAVAILABLE`.
  4. `total == ref.byteCount + 1`: `IMAGE_LIMIT_EXCEEDED` if `total > limits.maxBytesPerImage`, else `IMAGE_DIGEST_MISMATCH`. `total < ref.byteCount` or digest ≠ `ref.sha256` → `IMAGE_DIGEST_MISMATCH`.
  5. `close()` exactly once in `finally` under `withContext(NonCancellable)`; a `CancellationException` from any step propagates unchanged after `close()`.
- **Insertion point (P-8).** `TurnEngine.send(parts)` runs `validateMessage` and then `readImage` for each image part **first**, before `loadTracked()` and before any store call; a failure returns `RunResult.Failed(RunId(config.idGenerator.next()), failure, BudgetUsage())` with no event and no store access. Only then does today's path (load, paused-run guard, run start) proceed. The bytes read here are discarded; request build reads again (Task 12). `send(text)` delegates to `send(listOf(UserPart.Text(text)))` and, having no image, does no extra work.

- [ ] **Step 1: Write the failing tests.**
  - `Sha256Test.fipsVectors`: `""` → `e3b0c442…b855`; `"abc"` → `ba7816bf…15ad`; the 448-bit vector `"abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"` → `248d6a61…06c1`; the 896-bit vector → `cf5b16a7…d1`; one million `'a'` → `cdc76e5c…c7d0`.
  - `Sha256Test.chunkingDoesNotChangeTheDigest`: the 896-bit message fed in chunks of 1, 55, 56, 63, 64, 65 and 997 bytes → identical digests.
  - `ImageReadTest.anEndlessSourceIsCutJustPastTheDeclaredSize` (Review Focus 3): a reader that always fills `maxBytes`, ref `byteCount = 3_000` (ceiling 5 MiB) → `IMAGE_DIGEST_MISMATCH`; the reader saw total requested bytes `== 3_001`, every `maxBytes ≤ 65_536`, `close` count `1`.
  - `ImageReadTest.observedBytesPastTheCeilingAreLimitExceeded`: ceiling lowered to 1 000 via limits, ref `byteCount = 1_000`, reader supplies 1 001+ → `IMAGE_LIMIT_EXCEEDED`.
  - `ImageReadTest.earlyEndIsDigestMismatch`: reader returns `-1` after 10 of 20 declared bytes → `IMAGE_DIGEST_MISMATCH`, `close` count 1.
  - `ImageReadTest.aReaderReturningMoreThanRequestedIsUnavailable`, `zeroReturnIsUnavailable`, `throwingReadIsUnavailable`, `throwingOpenIsUnavailable`, `nullReaderAndMissingSourceAreUnavailable` — each `close` count 1 where a reader exists.
  - `ImageReadTest.cancellationPropagatesAndCloses`: a reader suspending forever in `read`; cancel the caller → `CancellationException` surfaces, `close` count 1.
  - `ImageReadTest.declaredOversizeNeverOpens`: `byteCount = 5_242_881` → `IMAGE_LIMIT_EXCEEDED`, `open` count 0.
  - `ImageSendTest` (each with `ScriptedModelAdapter` whose `capabilities.imageInput` equals the core defaults, a `CountingStore` over `InMemorySessionStore`, a counting source): for each of — 5 images in one message; one ref of `byteCount = 5_242_881`; media type `image/gif`; media type `image/PNG`; digest mismatch; source returns null; `imageSource = null` — the expected code (`IMAGE_LIMIT_EXCEEDED`, `IMAGE_LIMIT_EXCEEDED`, `UNSUPPORTED_INPUT`, `UNSUPPORTED_INPUT`, `IMAGE_DIGEST_MISMATCH`, `IMAGE_UNAVAILABLE`, `IMAGE_UNAVAILABLE`), `adapter.requests.size == 0`, `store.casCalls == 0`, revision and `SessionState` equal to before, no `RunEvent` delivered.
  - `ImageSendTest.rejectionOnANeverOpenedSessionCreatesNothing`: no `open()`, no stored session; a rejected `send(parts)` → `store.casCalls == 0`, `store.load(id) == null` afterwards.
  - `ImageSendTest.rejectionDoesNotNormaliseADanglingRun`: the store holds a state with an `activeRun` in `GENERATING` (a crashed run) and a transcript longer than `maxTranscriptMessages`; a rejected `send(parts)` → `casCalls == 0`, stored JSON byte-identical (the dangling run and the untrimmed transcript are still there).
  - `ImageSendTest.boundariesAreInclusive`: 4 images of exactly 5 242 880 bytes in one message → accepted (run completes; `requests.size == 1`); the persisted transcript's last user message equals the sent parts in order; `source.reads == 8` (4 at send, 4 at request build).
  - `ImageSendTest.limitsConfigurableDownwardOnly`: `ImageLimits(maxImagesPerMessage = 5)`, `maxBytesPerImage = 5_242_881`, `mediaTypes = setOf("image/gif")` → `IllegalArgumentException`; `ImageLimits(maxImagesPerMessage = 1)` with two images → `IMAGE_LIMIT_EXCEEDED`.
  - `ImageSendTest.anAdapterWithoutImageInputRejectsAtSend` (P-8): `imageInput = null`, one image → `UNSUPPORTED_INPUT`, `requests.size == 0`, `casCalls == 0`, `source.opens == 0`.
  - `ImageSendTest.cancellingWhileReadingLeavesNoTrace` (Review Focus 4): a reader suspending forever after one chunk; cancel the `send` job → `casCalls == 0`, state unchanged, `requests.size == 0`, `close` count 1, a later `send("hi")` completes normally.
  - `ImageSendTest.sendTextIsUnchanged`: a text-only script persists the same transcript as before (`Message.User("hi")`), `source.opens == 0`.
- [ ] **Step 2: Run** `./gradlew :pizco-core:jvmTest` → FAIL.
- [ ] **Step 3: Implement** to the interfaces above.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest` plus the Apple/Swift matrix row (`ModelCapabilities` is reached by the facade) → PASS.
- [ ] **Step 5: Commit** `feat(core): bounded image reading, image limits and validation before any store access at send`.

### Task 12: Resolution before every inference, transient bytes, history

**Files:**
- Modify: `core/…/model/ModelAdapter.kt:20-27`, `core/…/runtime/TurnEngine.kt:683-806` (`runTurn`, `generateWithRepairs`), `core/…/runtime/ImageResolution.kt`, `pizco-testing/src/commonMain/…/ScriptedModelAdapter.kt` (KDoc only: `capabilities` may carry `imageInput`)
- Test: new `coreTest/…/runtime/ImageRequestBuildTest.kt`, `coreTest/…/runtime/ImageHistoryTest.kt`

**Interfaces:**
- Consumes: `ImageInput`, `EffectiveImageLimits`, `ImageLimits.effective`, `validateMessage`, `readImage` (Task 11).

```kotlin
public data class ModelRequest(
  val instructions: String, val messages: List<Message>, val tools: List<ToolSpec>,
  val limits: GenerationLimits, val repairHint: String? = null,
  /** Resolved bytes of every image in [messages]; transient, never persisted or logged. */
  val images: Map<ImageRef, ByteArray> = emptyMap(),
)
```

- Produces (internal): `internal suspend fun resolveContext(context: List<Message>, source: ImageSource?, limits: EffectiveImageLimits?): Either<RunFailure, Map<ImageRef, ByteArray>>`, in this order: no image in `context` → empty map, source untouched; any image with `limits == null` → `UNSUPPORTED_INPUT`; **every selected user message** passes `validateMessage` (media type, per-message count, declared per-image size) under the *current* effective limits, so restored messages are revalidated individually; then every occurrence counts against `maxImagesPerRequest` and every occurrence's declared `byteCount` sums against `maxBytesPerRequest`; then each **distinct** ref is read once with `readImage`.
- **Insertion point.** `generateWithRepairs` calls `resolveContext` **inside its loop, immediately before constructing each `ModelRequest`** — the first attempt and every repair attempt — and a failure ends the run with `finish(RunResult.Failed(runId, failure, tracker.usage))` before that inference. Nothing is cached across iterations or turns.
- History (P-18): an image failure never removes, rewrites or strips any message or part; the run is archived like any other `Failed`; retention stays exactly `maxTranscriptMessages` and the configured selector.

- [ ] **Step 1: Write the failing tests** (`ScriptedModelAdapter`, `CountingStore`, a counting source keyed by id, a selector keeping the whole transcript unless stated):
  - `ImageRequestBuildTest.bytesReachTheRequestInPartOrder`: send `[Text("a"), Image(r1), Text("b"), Image(r2)]` → `requests[0].messages.last()` is that `User`, `requests[0].images` equals `{r1: b1, r2: b2}` by content, the persisted state's JSON contains neither payload's base64; `source.reads[r1] == 2` and `source.reads[r2] == 2` (one at send, one at request build).
  - `ImageRequestBuildTest.aRepeatedImageCountsEveryOccurrence` (Review Focus 2): sends 1–5 each carry the same 4 194 304-byte `r1`; after send k (k ≤ 5) `requests.size == k` and `source.reads[r1] == 2k` (send-time read + one read per build of a distinct ref, however many occurrences). Send 6 passes send-time validation (`reads == 11`), then fails `IMAGE_LIMIT_EXCEEDED` at request build on 25 165 824 declared bytes **before reading** (`reads` stays 11), `requests.size` stays 5.
  - `ImageRequestBuildTest.requestCountBoundaryEightVersusNine`: two messages of 4 one-byte images each → the second request carries 8 images and is built; a third message with 1 image → 9 occurrences → `IMAGE_LIMIT_EXCEEDED`, `requests.size == 2`.
  - `ImageRequestBuildTest.requestByteBoundaryExact`: one message of 4 images of 5 242 880 bytes (20 971 520 total, 4 images) → built; the next message adds one 1-byte image (5 images, 20 971 521 bytes) → `IMAGE_LIMIT_EXCEEDED` on bytes, `requests.size == 1`.
  - `ImageRequestBuildTest.anImageOutsideTheSelectedContextIsNeitherReadNorRequired` (Review Focus 5): `TailContextSelector(maxMessages = 2)`; the image message is older than the window and its source now returns null → the run completes; that id's read count is unchanged by the send.
  - `ImageRequestBuildTest.resolvedAgainBeforeEveryRepair`: the first response is protocol-invalid (`ScriptedStep.Malformed`), triggering a repair; between the two the source starts returning different bytes → `Failed(IMAGE_DIGEST_MISMATCH)`, `requests.size == 1` (no second inference), `completedActions` and `activeRun`/`runHistory` otherwise as for a failed run, transcript intact. Variant with the source returning null → `IMAGE_UNAVAILABLE`.
  - `ImageRequestBuildTest.revalidatedBetweenToolRounds`: a READ `LedgerTool` op then respond; the source drops the image after the first `generate` → `IMAGE_UNAVAILABLE`; the ledger shows the op once, completed; `requests.size == 1`; no `RecoveryRequired`.
  - `ImageRequestBuildTest.aStartedWriteKeepsItsRecoveryObligation`: a WRITE tool with an unknown outcome → `RecoveryRequired` exactly as without images; after `recover(DidNotHappen)` the next build fails `IMAGE_UNAVAILABLE` and the action record keeps its resolution.
  - `ImageRequestBuildTest.unsupportedFromRestoredHistoryMakesZeroInferenceCalls`: persist a session with an image message through an image-capable adapter; a new `Session` on the same store with `imageInput == null`; `send("next")` → `Failed(UNSUPPORTED_INPUT)`, `requests.size == 0`, the restored image message still in the transcript.
  - `ImageRequestBuildTest.digestMismatchAfterRestore`: after reopen the source returns different bytes → `Failed(IMAGE_DIGEST_MISMATCH)`, `requests.size == 0`, transcript intact.
  - `ImageRequestBuildTest.loweredLimitsAfterRestore`: restore a message with 4 png images of 2 MiB; reopen with (a) `ImageLimits(maxImagesPerMessage = 2)` → `IMAGE_LIMIT_EXCEEDED`; (b) `ImageLimits(mediaTypes = setOf("image/jpeg"))` → `UNSUPPORTED_INPUT`; (c) `ImageLimits(maxBytesPerImage = 1_048_576)` → `IMAGE_LIMIT_EXCEEDED`; each with `requests.size == 0` and no read of the image.
  - `ImageRequestBuildTest.adapterLimitsIntersect`: adapter `ImageInput(setOf("image/png"), 2, 1_000, 1_500)` → a jpeg fails `UNSUPPORTED_INPUT` at send; a 1 001-byte png fails `IMAGE_LIMIT_EXCEEDED` at send (adapter per-image limit); three pngs across messages fail `IMAGE_LIMIT_EXCEEDED` at build; two 800-byte pngs fail on 1 500 bytes per request; a restored 1 001-byte png under this adapter fails at build with zero reads.
  - `ImageHistoryTest.anImageFailureKeepsHistoryUnderTheConfiguredRetention` (P-18): `maxTranscriptMessages = 6`; after an image failure the persisted transcript equals what the same sequence produces with the image failure replaced by an equivalent text-only `Failed` run — same trimming, every remaining image part present and unmodified.
  - `ImageHistoryTest.hostContextSelectionRecoversFromAnOverLimitContext` (P-19): reach `IMAGE_LIMIT_EXCEEDED` with a keep-everything selector; reopen with `TailContextSelector(maxMessages = 2)` → `send("next")` completes, `requests.last().images.isEmpty()`, the old image messages still in the stored transcript.
- [ ] **Step 2: Run** `./gradlew :pizco-core:jvmTest --tests '*ImageRequestBuildTest*' --tests '*ImageHistoryTest*'` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest` plus the Apple/Swift matrix row → PASS.
- [ ] **Step 5: Commit** `feat(core): resolve and revalidate images before every inference`.

### Task 13: HTTP parts encoding, host-declared capability, fixture masking

**Files:**
- Modify: `http/…/OpenAiChatConfig.kt:20-42` (`imageInput: ImageInput? = null`), `http/…/OpenAiChatAdapter.kt` (capabilities), `http/…/RequestEncoder.kt:88-94`, `httpJvm/…/replay/Outbound.kt` (`maskedBody`), `httpJvm/…/replay/RequestMatcher.kt:62-80` (normalise array content)
- Modify: `pizco-model-http/src/jvmTest/…/replay/FixtureScripts.kt` (new script `image-parts`), create `pizco-model-http/fixtures/image-parts.json` via `FixtureAuthoringTest`
- Test: `RequestEncoderTest.kt`, `OpenAiChatConfigTest.kt`, `replay/FixtureRecorderTest.kt`, `replay/FixtureReplayTest.kt`

**Interfaces:**
- Consumes: `ModelRequest.images`, `ImageInput`, `UserPart`.
- Produces: a user message with ≥ 1 image → `"content": [ {"type":"text","text":…} | {"type":"image_url","image_url":{"url":"data:<mediaType>;base64,<…>"}} ]` in part order; text-only (any number of text parts) → `"content": message.text` (a string, unchanged). A missing `images[ref]` is an `IllegalStateException` (core guarantees presence).
- Produces: `maskedBody` always replaces each `image_url.url` beginning `data:` with `"data:<mediaType>;sha256=<hex>;bytes=<n>"` (digest of the decoded bytes), in recorder and replayer alike, so committed fixtures hold no image bytes.

- [ ] **Step 1: Write the failing tests.**
  - `RequestEncoderTest.imagePartsEncodeInOrderAsDataUrls`: `[Text("a"), Image(png), Text("b"), Image(jpeg)]` → the four `content` entries in that order with `data:image/png;base64,…` and `data:image/jpeg;base64,…` equal to `Base64.encode(bytes)`.
  - `RequestEncoderTest.textOnlyUserKeepsStringContent`: `User(listOf(Text("a"), Text("b")))` → `"content":"a\nb"`; every existing `RequestEncoderTest` case unchanged.
  - `OpenAiChatConfigTest.imageInputDefaultsToNullAndReachesCapabilities`: default `null`; with a value, `OpenAiChatAdapter(client, config).capabilities.imageInput == value`.
  - `FixtureRecorderTest.imagePayloadsAreMaskedToDigestAndSize`: a recorded body's `image_url.url == "data:image/png;sha256=<hex>;bytes=<n>"`; the fixture file text contains no substring of the base64 payload longer than 16 characters.
  - `FixtureReplayTest.imagePartsFixtureReplays`: replays `fixtures/image-parts.json` → no violations, `consumed == 1`, and every existing fixture still replays unchanged (the existing parametrised test).
- [ ] **Step 2: Run** `./gradlew :pizco-model-http:jvmTest` → FAIL.
- [ ] **Step 3: Implement**; generate `image-parts.json` by running `FixtureAuthoringTest` once deliberately with `@Ignore` lifted (re-`@Ignore` it), and read the diff: only the new file changes.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-model-http:jsBrowserTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck` and `swift/PizcoSwift/build.sh` → PASS (the facade's HTTP adapter builds an `OpenAiChatConfig`).
- [ ] **Step 5: Commit** `feat(http): OpenAI image content parts, host-declared image capability, masked fixtures`.

### Task 14: Live Ollama image smoke and its registered replay

**Files:**
- Modify: `pizco-model-http/src/jvmTest/kotlin/es/wiyarmir/pizco/model/http/LiveSmokeTest.kt` (second test, P-17), `pizco-model-http/src/jvmTest/…/replay/FixtureScripts.kt` (`SMOKE_PNG`, `ollamaImageRoundTrip()` added to `byName` beside `ollamaAddRoundTrip()`)
- Create: `pizco-model-http/fixtures/ollama-image-round-trip.json` (recorded, masked), `docs/evidence/<date>-ollama-image-smoke.md`

**Interfaces:**
- Produces: `internal val FixtureScripts.SMOKE_PNG: ByteArray` — a fixed 64×64 solid-colour PNG, generated once with `javax.imageio` and committed as a byte literal (so its SHA-256, and therefore the masked fixture, is the same on every JDK).
- Produces: `FixtureScripts.ollamaImageRoundTrip(): Script` named `ollama-image-round-trip`: config `OpenAiChatConfig(baseUrl = <recorded>, model = "qwen3.8:27b-mlx", imageInput = ImageInput(setOf("image/png"), 1, 5_242_880, 5_242_880))`; one request `ModelRequest(<instructions>, [User([Text("What colour is this image? Answer in one word."), Image(ref(SMOKE_PNG))])], tools = [], …, images = {ref: SMOKE_PNG})`; `expected = listOf(ExpectedTerminal(finishReason = <the recorded finish reason>))`. Its encoded, masked request equals the recording's, so `FixtureReplayTest`'s parametrised cases (request match, terminal, chunkings) cover it.
- Produces: `LiveSmokeTest.imageRoundTripAgainstALiveServer` — skipped by `assumeTrue` unless `PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_MODEL` and `PIZCO_HTTP_IMAGE_INPUT=1`; sends exactly the script's request through a `Session` with an in-memory `ImageSource` over `SMOKE_PNG`; asserts transport only: the result is `Completed` or `AwaitingInput` (never `Failed`), the recorder captured one interaction with HTTP status 200 and one `image_url` part. Nothing about the answer (R-444).

- [ ] **Step 1: Prerequisite (P-21).** After `waitidle.sh`: `curl -fsS http://localhost:11434/api/tags | python3 -c 'import json,sys; print([m["name"] for m in json.load(sys.stdin)["models"]])'` lists `qwen3.8:27b-mlx`. If Ollama or the model is absent, **stop and report** to the controller; pull nothing. The `v0.2.x` checkpoint (Task 18) cannot complete without this task's record.
- [ ] **Step 2: Write the test and `SMOKE_PNG`**; run `./gradlew :pizco-model-http:jvmTest --tests '*LiveSmokeTest*'` with no env → both tests reported **skipped**.
- [ ] **Step 3: Run live**: `PIZCO_HTTP_BASE_URL=http://localhost:11434/v1 PIZCO_HTTP_MODEL=qwen3.8:27b-mlx PIZCO_HTTP_IMAGE_INPUT=1 PIZCO_HTTP_RECORD_DIR="$SCRATCH/rec" ./gradlew :pizco-model-http:jvmTest --tests '*LiveSmokeTest.imageRoundTripAgainstALiveServer' --rerun` → PASS. Copy the recording to `pizco-model-http/fixtures/ollama-image-round-trip.json`; it contains `"data:image/png;sha256=` and no base64 payload (`grep -c ';base64,' …` → `0`).
- [ ] **Step 4: Register** `ollamaImageRoundTrip()` in `byName` with the recorded finish reason; run `./gradlew :pizco-model-http:jvmTest --tests '*FixtureReplayTest*'` → PASS, with `ollama-image-round-trip` among the executed cases (no "no expectation" or `byName` lookup failure).
- [ ] **Step 5: Record** the evidence page: commit, the exact command of Step 3, Ollama version (`ollama --version`), model digest from `/api/tags`, outcome, "transport compatibility, not model quality".
- [ ] **Step 6: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 7: Commit** `test(http): live Ollama image round trip with a registered masked replay`.

### Task 15: llama refuses image input

**Files:**
- Modify: `pizco-model-llama/src/commonMain/…/LlamaCodes.kt` (`UNSUPPORTED_INPUT = "llama_unsupported_input"`), `…/Prepare.kt:45` (`prepare`), `pizco-model-llama/src/jvmAndAndroidMain/…/LlamaAdapter.kt` (capabilities stay `imageInput = null`, explicit)
- Test: `pizco-model-llama/src/commonTest/…/PrepareImageRefusalTest.kt`, `pizco-model-llama/src/jvmTest/…/LlamaAdapterContractTest.kt`

**Interfaces:**
- Produces: `prepare(request, constrained)` throws `UnsupportedInputException(LlamaCodes.UNSUPPORTED_INPUT)` (internal) when any `Message.User` has an image part or `request.images` is not empty; `LlamaAdapter.generate` maps it to `ModelEvent.Failed(ModelFailure(LlamaCodes.UNSUPPORTED_INPUT, …))` before any native call.

- [ ] **Step 1: Write the failing tests.** `PrepareImageRefusalTest.anImagePartIsRefused`; `LlamaAdapterContractTest.imageInputIsNeverDeclared` (`capabilities.imageInput == null`); `LlamaAdapterContractTest.aSessionOnLlamaRejectsImagesWithZeroEngineCalls`: a core `Session` over `LlamaAdapter` with the fake engine used by the contract suite, `send([Text, Image])` → `Failed(UNSUPPORTED_INPUT)`, engine `prepare`/`generate` count 0; and restored-history variant as in Task 12 → same, count 0.
- [ ] **Step 2: Run** `./gradlew :pizco-model-llama:jvmTest` → FAIL; implement; → PASS.
- [ ] **Step 3: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-model-llama:jvmTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck` and `swift/PizcoSwift/build.sh` → PASS.
- [ ] **Step 4: Commit** `feat(llama): declare no image input and refuse image parts before the engine`.

### Task 16: Apple facade and Swift package

**Files:**
- Create: `apple/…/Images.kt`
- Modify: `apple/…/HostModelJson.kt:20-56` (format 2, `images`), `apple/…/LlamaBridge.kt:119-150`, `apple/…/SessionHandle.kt:487-488`, `apple/…/Adapters.kt:79-135`, `apple/…/Pizco.kt:48-75`, `pizco-interop-apple/exported-symbols.txt`
- Modify: `swift/PizcoSwift/Sources/PizcoSwift/{Protocols.swift:172-200,Session.swift:200-210,Bridges.swift}`
- Test: `pizco-interop-apple/src/appleTest/…/{HostModelJsonTest.kt,ImageBridgeTest.kt,LlamaBridgeTest.kt}`, `swift/PizcoSwift/Tests/PizcoSwiftTests/{ImageInputTests.swift,BridgeParityTests.swift}`

**Interfaces:**
- Produces (facade, Kotlin, export-safe; P-13 pull shape, the store's start/completion/cancel-token pattern):

```kotlin
public class HostUserPart private constructor(…) {
  public companion object {
    public fun text(text: String): HostUserPart
    public fun image(id: String, mediaType: String, byteCount: Long, sha256: String): HostUserPart
  }
}
public class HostImageInput(mediaTypes: List<String>, maxImagesPerRequest: Int, maxBytesPerImage: Long, maxBytesPerRequest: Long)

public interface ImageSourceHandler { public fun startOpen(id: String, completion: ImageOpenCompletion): HostCancelToken? }
public interface ImageOpenCompletion {
  public fun opened(reader: ImageReaderHandler); public fun missing(); public fun io(message: String); public fun cancelled()
}
public interface ImageReaderHandler {
  public fun startRead(maxBytes: Long, completion: ImageChunkCompletion): HostCancelToken?
  public fun close()
}
public interface ImageChunkCompletion {
  public fun chunk(data: NSData); public fun end(); public fun io(message: String); public fun cancelled()
}
// SessionHandle: public fun startRun(parts: List<HostUserPart>, sink: EventSink?): RunHandle   (startRun(text, sink) stays)
// Adapters.http(...) and Adapters.host(...) gain a trailing imageInput: HostImageInput?
// Pizco.createSession(...) gains a trailing imageSource: ImageSourceHandler?
// HostModelRequest: format = 2 (required on decode), images: List<HostImage>; HostImage(id, mediaType, byteCount, sha256, data /* base64 */)
```

  The facade adapts these to core's `ImageReader`: each core `read(buffer, offset, maxBytes)` becomes one `startRead(maxBytes)`; a `chunk` longer than `maxBytes` → contract violation, `IMAGE_UNAVAILABLE`, nothing copied; a `chunk` copies into core's buffer; `end` → `-1`; `missing` → `null` reader; `io` → `IMAGE_UNAVAILABLE`; Kotlin cancellation calls the outstanding `HostCancelToken.cancel()` and then `close()`; `close()` is called exactly once per opened reader. Late completions count on `LateCompletionCounter` as for the store.
- Produces: `HostModelRequest` decoding requires an explicit `format` key equal to `2`: missing → rejected, `1` → rejected (P-12); `LlamaBridge.requestOf` rejects any `images`.
- Produces (Swift): `public enum UserPart { case text(String); case image(ImageRef) }`; `public struct ImageRef { id, mediaType, byteCount: Int64, sha256 }`; `public protocol ImageSource: Sendable { func open(id: String) async throws -> (any ImageReader)? }`; `public protocol ImageReader: Sendable { func read(maxBytes: Int) async throws -> Data?; func close() async }` (nil = end; at most `maxBytes`); `Session.run(parts: [UserPart]) -> RunStream` and `run(parts:sink:)`; `HostModelRequest` gains `images: [HostImage]` (`data: Data`) and `init(json:)` throws on a missing or non-2 `format`. The text `run(_:)` entry points stay. Each Swift `read`/`open` runs in a `Task` whose cancellation the bridge's `HostCancelToken` triggers.

- [ ] **Step 1: Write the failing tests.**
  - `HostModelJsonTest.formatTwoIsAlwaysWrittenWithImages`: `"format":2` and one `images` entry whose `data` decodes to the bytes; `missingFormatIsRejected`; `formatOneIsRejected`.
  - `LlamaBridgeTest.aRequestCarryingImagesIsRefused`: error text names image input; zero engine calls.
  - `ImageBridgeTest.runWithPartsPersistsOrderedContent`: a host adapter double declaring `HostImageInput(["image/png"], 8, 5_242_880, 20_971_520)` and a handler reader serving 100 000 bytes → the host adapter receives one request whose last user message has content `[text, image]` and `images[0].data` equals the bytes; the reader saw only `maxBytes ≤ 65_536` requests; the stored state JSON has `"formatVersion":2` and no base64; `close` called once per open (send and build).
  - `ImageBridgeTest.anOversizedChunkIsUnavailableAndClosed`: the handler answers `startRead(maxBytes)` with `maxBytes + 1` bytes → `Failed(image_unavailable)`, `close` once, zero adapter calls.
  - `ImageBridgeTest.earlyEndIsDigestMismatch`: `end()` after half the declared bytes → `Failed(image_digest_mismatch)`, `close` once.
  - `ImageBridgeTest.missingIsUnavailable`, `ioIsUnavailable`.
  - `ImageBridgeTest.cancellationReachesTheHostAndCloses`: the handler never completes a read; cancel the run handle → the read's `HostCancelToken.cancel()` invoked once, `close` once, store state unchanged, zero adapter calls.
  - `ImageBridgeTest.noImageInputRejectsAtSend`: adapter without `imageInput` → `Failed(unsupported_input)`, zero adapter calls, `startOpen` never called.
  - Swift `ImageInputTests.testRunPartsReachesHostAdapter` (the first Kotlin case through the Swift API), `testReadsAreBounded` (a Swift reader records every `maxBytes`; all ≤ 65 536), `testOversizedDataIsRejected`, `testCancellationCancelsTheSwiftReadAndCloses` (the reader's `read` awaits `Task.sleep` forever; cancelling the run makes `Task.isCancelled` observed inside `read` and `close()` called once), `testHostRequestRejectsMissingAndOldFormat`.
- [ ] **Step 2: Run** `./gradlew :pizco-interop-apple:macosArm64Test` → FAIL.
- [ ] **Step 3: Implement**; update `exported-symbols.txt` with exactly the new symbols (run `:pizco-interop-apple:headerCheck` and read its diff).
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck :tools:apple-header-check:test`, `swift/PizcoSwift/build.sh`, `examples/ios/build.sh` → PASS.
- [ ] **Step 5: Commit** `feat(apple): user parts, bounded Swift image reader and host request format 2`.

### Task 17: Image-input documentation and ADR 0014 (image input)

**Files:**
- Modify: `docs/decisions/0014-publication-and-image-input.md` (§Image input, §History and retention), `docs/superpowers/specs/2026-12-03-m5-runtime-beta-design.md` (one clarifying sentence in §2.4 pointing to P-18: "never discarded *by image handling*; configured retention unchanged"), `docs/runtime-reference.md` (four new `FailureCodes` rows; new section "Images": bounded reader contract, retention and deletion by the host, restoring a transcript does not restore its images, the over-limit-context behaviour and host-selection recovery of P-19, session format 2 and the permanent meaning of a missing version), `docs/getting-started.md` (short "Sending an image" snippet copied from `ImageSendTest.boundariesAreInclusive`'s setup), `README.md` (feature list line), `docs/decisions/rulings.md`

- [ ] **Step 1: Write** the ADR sections: parts model, refs and the bounded reader, limits (images only, not text or process memory), capability intersection, P-7…P-13, resolution before every inference including repairs, wire encoding and masking, format 2, bridges, P-18 (`maxTranscriptMessages` default 200 and `TailContextSelector` default 40 unchanged; nothing claims history is kept forever), P-19, deferrals (URLs, output, audio/video, embedded vision).
- [ ] **Step 2: Check** every Kotlin snippet added appears in a compiled test (`grep -F` of its distinctive lines); no command is added that has not already run.
- [ ] **Step 3: Commit** `docs(m5): image input and history in ADR 0014, runtime reference and getting started`.

### Task 18: CHECKPOINT — tag `v0.2.0`

**Files:** `gradle.properties` (`pizcoVersion=0.2.0`, P-16), `docs/evidence/<date>-release-v0.2.0/release-manifest.json`, `docs/evidence/<date>-release-v0.2.0.md`, `docs/getting-started.md` (version and manifest path), `docs/decisions/rulings.md`

No local commits, pushes or Gradle while a CI job is active. Never move, delete or re-push a tag.

- [ ] **Step 1: Bump** `pizcoVersion=0.2.0`; `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS; commit `chore(release): 0.2.0`; push; watch the branch run to green as in Task 7 Step 1.
- [ ] **Step 2: Preconditions** (all must hold, else stop): working tree clean; Tasks 9–17 committed; `docs/evidence/*-ollama-image-smoke.md` exists and the `ollama-image-round-trip` replay passes in the head commit's CI run (P-21); the `v0.1.x` record and executed-guide commit are ancestors of `HEAD`; `grep pizcoVersion gradle.properties` → `pizcoVersion=0.2.0`; `git ls-remote --tags origin v0.2.0` prints nothing; the `es.wiyarmir.pizco.pizco-core` package has no `0.2.0` version; the branch CI run on `HEAD` is green.
- [ ] **Step 3: CX-2.** Prompt: the exact head SHA, the Phase B diff since the `v0.1.x` tag, §2 in full, P-7…P-13 and P-18…P-21, the core, Apple and Swift test lists, Task 14's record. Iterate to `APPROVED` on a fixed SHA.
- [ ] **Step 4–7:** as Task 7 Steps 4–7 with `v0.2.0` (tag message `Pizco 0.2.0 (image-capable runtime beta checkpoint)`); on failure bump to `0.2.1` (P-3). The record commit carries the CX-2 ruling naming the reviewed SHA.
- [ ] **Step 8: Guide for 0.2.0.** Dispatch the `guide` job with `version=0.2.0` and the new manifest path; on green, update `docs/getting-started.md`'s version and manifest path to exactly what ran and cite the run in the record. Commit `docs(m5): getting started on v0.2.0`; push.

---

## Phase C — Release-configuration runtime performance (§3, R-238)

### Task 19: Android `benchmark` build, instrumentation module, thermal gate

**Files:**
- Modify: `examples/android/app/build.gradle.kts:84-96` (build type `benchmark`), create `examples/android/app/src/benchmark/AndroidManifest.xml` (`<profileable android:shell="true"/>`), `examples/android/app/proguard-benchmark.pro`
- Create: `examples/android/perf/{build.gradle.kts,src/main/AndroidManifest.xml}`, `examples/android/perf/src/main/kotlin/es/wiyarmir/pizco/example/perf/{PerfRecord.kt,RuntimeOverheadPerf.kt,EmbeddedPerf.kt}`
- Create: `examples/perf/perf_gate.sh` (shared cooldown and thermal gate, sourced by both platforms' `perf.sh`), `examples/perf/perf_summary.py`, `examples/perf/tests/{perf-gate-test.sh,perf-summary-test.sh}`
- Create: `examples/android/perf.sh`, `examples/android/tests/perf-ordering-test.sh`
- Modify: `examples/android/settings.gradle.kts` (`include(":perf")`), `examples/android/build.sh` (assembles `:app:assembleBenchmark :perf:assembleBenchmark`, runs the three self-tests), `docs/evidence/README.md` ("Runtime overhead" and "Cooldown and thermal gate" terms)

**Interfaces:**
- Produces: `benchmark` = `initWith(release)`, `isMinifyEnabled = true`, `isDebuggable = false`, `isProfileable = true`, `signingConfig = signingConfigs.getByName("debug")`, `matchingFallbacks += "release"`, release `BuildConfig` constants (empty endpoint). `proguard-benchmark.pro` (P-20) keeps **only** the classes and members `:perf` calls across the APK boundary, each rule listed by name (no package-wide `-keep es.wiyarmir.pizco.**`); `-printseeds` and `-printconfiguration` outputs are written under `build/outputs/` and copied into the device record by `perf.sh`.
- Produces: `:perf` (`com.android.test`, `targetProjectPath = ":app"`, only the `benchmark` variant enabled; depends on `pizco-testing` for `ScriptedModelAdapter`; Pizco classes resolve from the app under test). `@Serializable data class PerfRecord(val case: String, val platform: String = "android", val device: String, val os: String, val build: String = "benchmark", val repeat: Int, val warmUp: Boolean, val pid: Int, val thermalAtStart: String, val thermalAtEnd: String, val metrics: Map<String, Double>, val labels: Map<String, String>)`, one JSON file per invocation under the instrumentation context's `externalMediaDirs[0]/perf/`.
- Cases (each record from one `am instrument -w -e class … -e pizcoPerfRepeat <n> -e pizcoPerfWarmUp <0|1>` invocation — a fresh process):
  - `RuntimeOverheadPerf.turn` — `ScriptedModelAdapter` (respond only) over the app's `FileSessionStore`; `harnessOverheadPerTurnMicros` = (`send` wall time − adapter time) / turns, over 50 sends.
  - `RuntimeOverheadPerf.toolCall` — scripted `k = 10` READ no-op calls then respond; `harnessOverheadPerToolCallMicros` = (t(k) − t(0)) / k.
  - `RuntimeOverheadPerf.checkpoint` — `FileSessionStore` in a timing decorator; `persistenceCheckpointMicros` = mean `compareAndSet` duration, plus `checkpointCount`.
  - `EmbeddedPerf.subset` — the pinned GGUF on the device (SHA-256 verified as in `device.sh`), one generation of the first `evaluation/device-scenarios` case; metrics under exactly the evidence README names: `freshProcessModelLoadMs`, `nativeFirstTokenMs`, `firstVisibleOutputMs`, `endToEndMs`, `decodeTokensPerSecond`, `rssPreloadKb`, `vmHwmKb`, `pssSampledMaxKb`, `rssAfterCloseKb`, `pssAfterCloseKb`; `labels["cancelled"] == "true"` excludes the record from decode aggregates.
- Produces (shared, P-14): `perf_gate.sh` defines `perf_gate <probe-command> <ok-regex>`: sleeps a fixed cooldown `PIZCO_PERF_COOLDOWN_SECONDS` (default 60) after the previous run, then runs the **fresh probe** every `PIZCO_PERF_POLL_SECONDS` (default 30) until its output matches `<ok-regex>` or `PIZCO_PERF_TIMEOUT_SECONDS` (default 1200) elapses; prints one JSON line `{"cooldownSeconds":…,"gateWaitSeconds":…,"probes":[…],"thermalAtGate":…}` and returns 0, or prints `thermal gate timeout` and returns 1. The caller stops the whole run on 1 (records so far kept; the case is incomplete and the script exits 1).
- Produces: `examples/android/perf.sh <serial> <label>` — physical authorised device check (as `device.sh`); refuses a non-empty `docs/evidence/<date>-pixel-11-pro-perf-<label>/`; installs both benchmark APKs; verifies the GGUF on device; per case, one warm-up then ten measured invocations, each preceded by `perf_gate "adb -s <serial> shell dumpsys thermalservice" 'Thermal Status: [01]$'` (status ≤ LIGHT), the gate line saved as `gate-<case>-<n>.json`; an invocation that leaves no record fails the script (never a silent nine); pulls records, R8 seeds/configuration, then `perf_summary.py`.
- Produces: `python3 examples/perf/perf_summary.py <dir>` → `summary.json` per case: warm-up apart, n, median, p90, min, max per metric, cancelled excluded from decode aggregates; exits 1 unless every case has exactly one warm-up and exactly ten measured records with 11 distinct `pid`s. Never combines platforms.
- Evidence README: "Runtime overhead" (the three harness metrics as defined above, and the iOS bridged terms of Task 20 as distinct terms) and "Cooldown and thermal gate" (fixed cooldown, fresh probe, thresholds per platform, timeout, recorded fields).

- [ ] **Step 1: Write the failing self-tests.**
  - `perf-gate-test.sh` (fake probe scripts, `PIZCO_PERF_COOLDOWN_SECONDS=0`, `PIZCO_PERF_POLL_SECONDS=0`, small timeout): `hot → hot → cool` → returns 0 after three probes, `gateWaitSeconds` and `probes` record all three; `always hot` → returns 1 with `thermal gate timeout`; `cool at once` → one probe; the probe is invoked fresh each poll (a counter file increments).
  - `perf-summary-test.sh`: one warm-up + ten measured + distinct pids → ok, warm-up reported apart; nine measured → exit 1; ten measured with a repeated pid → exit 1; a `cancelled` record → decode aggregate over the non-cancelled only.
  - `perf-ordering-test.sh` (fake `adb` recording argv): install precedes the first `am instrument`; GGUF checksum precedes `EmbeddedPerf`; a thermal probe precedes **every** `am instrument`; each case has exactly one warm-up and ten measured invocations; no `run-as` (not debuggable); a fake instrument that writes no record makes `perf.sh` exit 1.
- [ ] **Step 2: Run** the three → FAIL; implement `perf_gate.sh`, `perf_summary.py`, `perf.sh` → PASS.
- [ ] **Step 3: Implement** the build type and `:perf`.
- [ ] **Step 4: Run** `examples/android/gradlew -p examples/android ktfmtFormat`, then `examples/android/build.sh` → exit 0, including `:app:assembleBenchmark :perf:assembleBenchmark` and the three self-tests; `aapt2 dump badging examples/android/app/build/outputs/apk/benchmark/app-benchmark.apk | grep -c "application-debuggable"` → `0`; `grep -c 'es.wiyarmir.pizco.\*\*' examples/android/app/proguard-benchmark.pro` → `0`.
- [ ] **Step 5: Commit** `feat(examples): Android benchmark build, perf module, shared thermal gate and perf.sh`.

### Task 20: iOS `Perf` configuration, scheme and `perf.sh`

**Files:**
- Modify: `examples/ios/PizcoExample/project.yml` (configs `Perf: release`; `Perf` settings `SWIFT_ACTIVE_COMPILATION_CONDITIONS: PERF` plus the device target's existing conditions; scheme `PizcoExamplePerf` with run/profile on `Perf`), regenerate `PizcoExample.xcodeproj`
- Create: `examples/ios/PizcoExample/App/Perf/{PerfRunner.swift,PerfRecord.swift,ScriptedHostAdapter.swift,ThermalProbe.swift}` (every file wrapped in `#if PERF`)
- Create: `examples/ios/perf.sh`, `examples/ios/tests/perf-ordering-test.sh`
- Modify: `examples/ios/build.sh` (builds `PizcoExamplePerf` for `generic/platform=iOS` with `CODE_SIGNING_ALLOWED=NO`, runs the ordering test), `docs/evidence/README.md` (bridged terms)

**Interfaces:**
- **Measured boundary (finding 9).** The iOS runtime-only cases measure **core + Apple facade + Swift bridge**, driven by a Swift `ScriptedHostAdapter` through `Adapters.host`, because Swift hosts reach core only through the facade. They are reported under distinct names — `bridgedHarnessOverheadPerTurnMicros`, `bridgedHarnessOverheadPerToolCallMicros`, `bridgedPersistenceCheckpointMicros` — defined in the evidence README as including the bridge, and are never placed beside or compared with Android's core-only figures. No test harness is added to the shipped facade.
- Produces: launch arguments `-pizco.perf <case> -pizco.perfRepeat <n> -pizco.perfWarmUp <0|1>` → `PerfRunner` runs the case, writes `Documents/perf/<case>-<n>.json` with `PerfRecord`'s field names (`platform: "ios"`, `build: "Perf (Release)"`, `pid` = `ProcessInfo.processInfo.processIdentifier`), exits. `-pizco.thermalProbe` → `ThermalProbe` writes `Documents/thermal.json` `{"state":"nominal|fair|serious|critical","at":…}` from `ProcessInfo.thermalState` at that moment and exits; it never runs a measured case. Cases `bridgedTurn`, `bridgedToolCall`, `bridgedCheckpoint` (app's `FileSessionStore`) and `embedded` (`freshProcessModelLoadMs`, `nativeFirstTokenMs`, `firstVisibleOutputMs`, `endToEndMs`, `decodeTokensPerSecond`, `physFootprintPreloadKb`, `physFootprintSampledMaxKb`, `physFootprintAfterCloseKb`).
- Produces: `DEVELOPMENT_TEAM=… examples/ios/perf.sh <udid> <label>` — device checks and refuse-non-empty `docs/evidence/<date>-iphone-13-mini-perf-<label>/` as `device.sh`; build and install `PizcoExamplePerf`; verify the GGUF in the container; per case one warm-up then ten measured `xcrun devicectl device process launch --terminate-existing` invocations, each preceded by `perf_gate "<launch -pizco.thermalProbe, then copy Documents/thermal.json out and print it>" '"state":"(nominal|fair)"'` (a fresh probe launch every poll, independent of measured launches); records copied out per launch; a launch that leaves no record fails the script; then `perf_summary.py`.
- `grep -n "PERF" examples/ios/PizcoExample/project.yml` shows the condition only under the `Perf` config.

- [ ] **Step 1: Write the failing** `tests/perf-ordering-test.sh` (fake `xcrun` whose thermal probe answers `serious`, `serious`, `nominal` for the first gate, then `nominal`): build/install precede the first launch; a `-pizco.thermalProbe` launch precedes every measured launch and the first measured launch happens only after the third probe; the GGUF checksum precedes `embedded`; one warm-up and ten measured launches per case, each with `--terminate-existing`; a probe that stays `serious` past the timeout makes `perf.sh` exit 1 with no further measured launch.
- [ ] **Step 2: Run** → FAIL; implement → PASS.
- [ ] **Step 3: Run** `examples/ios/build.sh` → exit 0; it builds `PizcoExamplePerf`; `examples/ios/tests/xcodeproj-determinism-test.sh` → PASS; the simulator Debug app binary has no `PerfRunner` symbol (`nm … | grep -c PerfRunner` → `0`).
- [ ] **Step 4: Commit** `feat(examples): iOS Perf configuration, fresh thermal probe and perf.sh`.

### Task 21: Added artifact size

**Files:**
- Create: `examples/android/sizeprobe/{build.gradle.kts,src/main/AndroidManifest.xml,src/main/kotlin/…/Probe.kt,src/pizco/kotlin/…/Reach.kt,proguard-sizeprobe.pro}`; modify `examples/android/settings.gradle.kts`, `examples/android/build.sh` (assembles `:sizeprobe:assembleBareBenchmark :sizeprobe:assemblePizcoBenchmark`)
- Modify: `examples/ios/PizcoExample/project.yml` (targets `SizeProbeBare`, `SizeProbePizco` on the `Perf` configuration), regenerate the project; create `examples/ios/SizeProbe/{Bare,Pizco}/…swift`; modify `examples/ios/build.sh` (builds both targets for `generic/platform=iOS`, `CODE_SIGNING_ALLOWED=NO`)
- Create: `examples/size.sh`, `docs/evidence/<date>-runtime-size.md` (+ `…/size.json`, `…/settings-*.txt`)

**Interfaces:**
- Produces: Android `:sizeprobe` flavors `bare` and `pizco` (dimension `runtime`), build type equal to `:app`'s `benchmark` except signing; one shared `proguard-sizeprobe.pro` with no Pizco keep rule; `pizco` adds `pizco-core`, `pizco-model-http`, `pizco-model-llama` and `Reach.kt`, which builds a `Session` with an `OpenAiChatAdapter` and a `LlamaAdapter` from `Probe`'s entry point, so R8 keeps what a host reaches. iOS: two app targets with identical settings; the Pizco one links `PizcoSwift` and `PizcoLlama` and has an equivalent `Reach.swift`.
- Produces: `examples/size.sh <label>` (local, no device): builds the four probes; writes per platform `apkBytes`, `apkDownloadBytes` (`apkanalyzer apk download-size`), `dexBytes`, `nativeLibBytes` per ABI, `appBundleBytes` (`du -sk`), `executableTextBytes` (`size -m`) for bare and pizco and the delta; writes the **paired settings** — Android: each flavor's R8 `-printconfiguration` and the merged minify/shrink flags; iOS: `xcodebuild -showBuildSettings` for both targets filtered to `SWIFT_OPTIMIZATION_LEVEL GCC_OPTIMIZATION_LEVEL DEAD_CODE_STRIPPING STRIP_INSTALLED_PRODUCT STRIP_STYLE DEPLOYMENT_POSTPROCESSING LLVM_LTO` — and exits 1 if the pair differs in anything but product name and identifiers; lists exactly which modules and keep rules contribute to each delta; states that weights are never bundled. Refuses a non-empty output directory.

- [ ] **Step 1: Run** `examples/android/build.sh` and `examples/ios/build.sh` → exit 0, both now building the probes.
- [ ] **Step 2: Run** `examples/size.sh m5` (local, after `waitidle.sh`) → exit 0; `size.json` has both platforms, no combined figure, each delta = pizco − bare; the settings comparison passed.
- [ ] **Step 3: Write** the record: commit, toolchains (`xcodebuild -version`, AGP version), paired settings files, contributing modules and keep rules, figures per platform.
- [ ] **Step 4: Commit** `feat(examples): size probes in CI and the added-artifact-size record`.

### Task 22: DEVICE SESSION — R-238 records and acceptance

**Maintainer prerequisite.** The maintainer attaches and unlocks the Pixel 11 Pro and the iPhone 13 mini (and supplies `DEVELOPMENT_TEAM`). This is the only request made of the maintainer in M5. If the devices are not available when every other task is done, the PR waits; ask the maintainer for a device session in one message naming exactly this prerequisite, and do nothing else meanwhile (R-447 B3).

**Files:**
- Create: `docs/evidence/<date>-pixel-11-pro-perf-m5/`, `docs/evidence/<date>-pixel-11-pro-perf-m5.md`, `docs/evidence/<date>-iphone-13-mini-perf-m5/`, `docs/evidence/<date>-iphone-13-mini-perf-m5.md`
- Modify: `docs/decisions/0010-embedded-inference.md` (§Measurements and labels: release-configuration evidence), `docs/evidence/README.md` (the "none is claimed in M3.3, R-238" sentence becomes a pointer to the M5 records), `docs/decisions/rulings.md` (R-238 status `closed by R-…`; new acceptance ruling)

- [ ] **Step 1: Local, after `waitidle.sh`:** `adb devices -l` lists the Pixel's serial as `device`; `xcrun devicectl list devices` lists the iPhone as `connected`.
- [ ] **Step 2: Run** `examples/android/perf.sh <serial> m5` → exit 0; then `DEVELOPMENT_TEAM=… examples/ios/perf.sh <udid> m5` → exit 0. One device at a time; neither while a CI job is active. A gate timeout is a failed run: wait, then rerun into a new label.
- [ ] **Step 3: Write each record**: device, OS, build configuration, tested commit SHA, case list, warm-up records apart, ten repeats per case with distinct pids, the cooldown and gate line of every run, cancelled generations excluded from decode aggregates, figures under the README's names, per platform only; Android: the exact keep rules and R8 seeds with the statement that kept classes are neither shrunk nor obfuscated while the rest is optimised (P-20); iOS: the bridged boundary of the runtime-only figures; provenance "agent-run; accepted by codex in the maintainer's stead" (R-447 B3, R-213).
- [ ] **Step 4: Commit the records alone** `docs(evidence): Pixel 11 Pro and iPhone 13 mini release-configuration performance records`; note its SHA and `shasum -a 256` of every file in both directories.
- [ ] **Step 5: CX-3.** Prompt: that SHA, the file hashes, both record directories and pages, §3, R-238, R-447 B3, the evidence README terms; ask codex to review the **actual records** and accept or reject each device's evidence for R-238. Iterate (a rejected record is re-run into a new label, never edited) to `APPROVED`.
- [ ] **Step 6: Commit** `docs(m5): codex accepts the R-238 device records in the maintainer's stead and closes R-238` — the acceptance ruling names the reviewed SHA and hashes (P-22), with ADR 0010, the evidence README and rulings.

### Task 23: Whole-branch review, docs, merge

**Files:** `README.md`, `docs/roadmap.md` (row 5 → done with PR number, merge commit, tags, records), `docs/runtime-reference.md` (verify the four new failure codes), `docs/decisions/rulings.md`

- [ ] **Step 1: Whole-branch review** by a fresh reviewer subagent against the spec's Exit evidence list (§Exit evidence 1–5): each item mapped to a commit and a record. Fix findings.
- [ ] **Step 2: Docs.** README status and installation pointer to "From published artifacts"; roadmap row 5 with the final tags, records, R-238 closure; `grep -n "unsupported_input\|image_unavailable\|image_digest_mismatch\|image_limit_exceeded" docs/runtime-reference.md` → four rows. Every command in M5's docs is cited by a record or run that executed it before the doc's commit.
- [ ] **Step 3: Verify** (local, after `waitidle.sh`) the **full** matrix: `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-model-llama:jvmTest :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck :tools:apple-header-check:test`, `swift/PizcoSwift/build.sh`, `tools/release/tests/release-tools-test.sh`, `examples/jvm/build.sh`, `examples/android/build.sh`, `examples/browser/build.sh`, `examples/ios/build.sh` → PASS. Commit `docs(m5): README and roadmap row 5 after the runtime beta`.
- [ ] **Step 4: PR.** Push; `gh pr create --base main --head m5-runtime-beta --title "Milestone 5: runtime beta"`, body listing exit evidence and records (no AI attribution). Watch CI green. Immediately before declaring any review response complete, re-fetch **all three**: `gh api repos/wiyarmir/pizco/pulls/<n>/reviews` (review states), `gh api repos/wiyarmir/pizco/pulls/<n>/comments` (inline comments), `gh pr view <n> --comments` (conversation); fix, push, never reply.
- [ ] **Step 5: CX-4 merge approval.** Prompt: PR number, the exact head SHA, exit evidence mapping, CI conclusion. On `APPROVED`: commit the ruling naming that SHA (a commit touching only `rulings.md`), push, wait for green, re-fetch reviews and comments once more, then `gh pr merge <n> --merge` (**merge commit; never `--squash` or `--rebase`**, R-447 B2). Verify: `git fetch origin && git merge-base --is-ancestor <final v0.1.x tag> origin/main && git merge-base --is-ancestor <final v0.2.x tag> origin/main` → exit 0.

---

## Self-review

- **Spec coverage.** §1.1 → T1; §1.2 → T2, T5, T7; §1.3 → T2; §1.4 → T3, T4; §1.5 → T6, T7 (P-6); Process/checkpoints → T7, T8, T18; §2.1 → T9, T11; §2.2 → T11, T12, T16; §2.3 → T11, T12; §2.4 → T11, T12, T13, T15; §2.5 → T13, T14; §2.6 → T9, T10; §2.7 → T16 (browser and Android examples compile through T10); §2.8 → T11–T16; §3.1 → T19, T20; §3.2 → T19–T21; §3.3 → T19, T20, T22; Exit evidence → T7, T18, T14, T22, T23; Merge → T23.
- **CX-0 round 1.** F1 → P-11, P-13, T11, T16; F2 → P-8, T11; F3 → T12; F4 → T3, T12, T14; F5 → T2; F6 → P-6, T5, T6, T7; F7 → Global Constraints, T7, T18, T23; F8 → T19, T20; F9 → T20, T21; F10 → P-18, T12, T17.
- **Types.** `UserPart`, `ImageRef`, `SessionStateCodec` (T9); `ImageSource`, `ImageReader`, `ImageLimits`, `ImageInput`, `ModelCapabilities.imageInput`, `FailureCodes.*`, `Session.send(parts)` (T11); `ModelRequest.images` (T12) — defined once and used under the same names in T10, T13–T16.
- **Proportion.** Signatures, tests and commands; no bodies except the release job's step order, the read algorithm's steps and the type declarations the spec fixes.

## Findings log

(Append observations that contradict this plan or the spec, with date and task.)

- **2026-12-04, Task 9.** P-7 calls the seven llama prepare fixtures "the only committed `Message` JSON"; preflight F-8 had already named two Swift readers of the legacy user `text` key, which moved to the content form in this task: `swift/PizcoSwift/Tests/PizcoLlamaTests/EngineContractTests.swift` and `examples/ios/PizcoExample/Tests/PizcoExampleTests/DeviceSubsetDiagnosticTests.swift`; `pizco-testing`'s `RecoveryTest` incompatible value is now `99` per preflight F-7. New in this task: `swift/PizcoSwift/Tests/PizcoSwiftTests/ConsumerSubsetTests.swift` read stored user texts from the `text` key and expected a stored state without `formatVersion`, and `pizco-interop-apple`'s `StoreAdapterTest` had a host report `expected = 1` where it asserted `SESSION_FORMAT_VERSION`.
- **2026-12-04, Task 11.** `ImageSendTest.rejectionDoesNotNormaliseADanglingRun` asks for the stored JSON to be byte-identical, but the suite lives in `pizco-testing` (preflight F-2), which cannot reach `InMemorySessionStore.rawEntry` (internal to `pizco-core`). The test asserts the equivalent effects instead: zero loads and zero compare-and-set calls on `CountingStore`, an unchanged revision, an identical `SessionStateCodec` encoding of the durable state, and the dangling run and untrimmed transcript still present. The brief's separate `coreTest/…/runtime/CountingStore.kt` was not created; `pizco-testing`'s `CountingStore` gained `loadCount` and `casCalls` (F-3).
- **2026-12-04, Task 12.** `ModelRequest` is a data class, so with `images: Map<ImageRef, ByteArray>` its `equals`/`hashCode` compare the byte arrays by identity: two requests with identical image bytes in separate arrays are not `==`. Task 14's check that the Session-built request equals the script's request needs content equality for `images` (for example comparing keys and `contentEquals` per value).
- **2026-12-04, Task 13.** Step 3 expects running `FixtureAuthoringTest` to change only `image-parts.json`. It also rewrote the five older synthetic fixtures (`ask-user`, `http-429`, `length-truncation`, `text-only`, `tool-call-and-followup`): each response gained `"complete": true, "truncatedCapture": false`. Those `RecordedResponse` fields and their defaults date from M2.1 (`decdd6f`), after the fixtures were authored, and `FixtureJson` writes defaults. The request bodies are unchanged (text-only content stays a string). The rewrites were reverted so the commit adds only `image-parts.json`; the older files still decode to the same values and replay unchanged.
