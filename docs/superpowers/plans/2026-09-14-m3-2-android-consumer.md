# M3.2 — Android Consumer and Maven Packaging Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Publish `pizco-core` and `pizco-model-http` as Maven artifacts, and ship `examples/android` — a standalone Gradle build with a minimal Compose app that consumes `pizco-core` directly through a ViewModel-owned `Session`, plus instrumented tests (the consumer subset) that run on an API 34 AOSP arm64-v8a managed device against artifacts resolved from a fresh, build-local Maven repository — with ADR 0009 and rulings.

**Architecture:** The root build gains `maven-publish` on two modules and an `evidence` repository declared from a property. The consumer build includes the root build for iteration and, when `-PpizcoRepo` is set, resolves published coordinates instead; a `verifyPizcoResolution` task proves no project substitution on every classpath the evidence run executes against. The app owns everything in a `SessionOwner` ViewModel with one admission slot for operations, an app-owned shopping-list domain whose `add_item` key is a model-minted `request_id`, a single-owner file store with one coroutine `Mutex` around the whole transaction, and a Compose screen. Tests gate handlers instead of sleeping and assert in core's vocabulary.

**Tech Stack:** Kotlin 2.4.10, AGP 9.4.0 (`com.android.application`), Compose (compiler plugin from Kotlin, BOM), androidx lifecycle/activity, Ktor 3.5.2 OkHttp engine, Gradle Managed Devices, AndroidX test + Compose UI test, kotlinx-coroutines-test.

**Spec:** `docs/superpowers/specs/2026-09-14-m3-2-android-consumer-design.md` (binding, with the 2026-09-14 review corrections). Working agreements: `AGENTS.md`.

## Global Constraints

- `pizco-core`, `pizco-model-http`, `pizco-testing`, `examples/shared-domain` unchanged except the two `maven-publish` blocks (and any defect found, then a ruling). The root target matrix is unchanged.
- Coordinates `es.wiyarmir.pizco:pizco-core` / `pizco-model-http`, version `pizcoVersion` from the root `gradle.properties`. Claimed publications: root metadata and `android`; `jvm`, Apple and JS produced, not evidenced.
- Evidence resolves from a **fresh build-local repository** (`-PpizcoRepo`), never `mavenLocal()`; `verifyPizcoResolution` covers `debugCompileClasspath`, `debugRuntimeClasspath`, `debugUnitTestRuntimeClasspath`, `debugAndroidTestCompileClasspath`, `debugAndroidTestRuntimeClasspath` and fails on any `ProjectComponentIdentifier` or non-evidence repository for `es.wiyarmir.pizco:*`.
- The app uses `pizco-core` directly; no helper library. Friction goes to the findings log.
- Ownership: `SessionOwner` owns repository, store, HTTP client, adapter, session; one `Mutex`-guarded `activeOperation` slot shared by `send`/`resume`/`recover`/`reconcile`; `cancel()` cancels the slot's job only; `recreateSession()` replaces only the `Session` after the slot is empty, keeps the repository; `onCleared()` cancels the active job and closes the client.
- Store: one instance per ViewModel, one coroutine `Mutex` around load/compare/write, I/O on `Dispatchers.IO`, temp file + atomic rename; no OS locks, no registry.
- Concurrency (AGENTS.md): no JVM locks, no `runBlocking` on app paths; Arrow `catch` at boundaries; `CancellationException` never swallowed.
- Tests gate handlers with `CompletableDeferred`, never sleep; assertions on repository, ledger, store file, `SessionSnapshot`/`RunResult`/`ActionStatus`, event records — never text.
- Emulator: Gradle Managed Device `api34` = Pixel 6, API 34, `systemImageSource = "aosp"`, arm64-v8a, headless. Labels: emulator evidence, never device; session recreation, not process death.
- Live: instrumentation arguments forwarded from `-PpizcoLiveBaseUrl`/`-PpizcoLiveModel`/`-PpizcoLiveApiKey`; cleartext only in the debug manifest's network security config for `10.0.2.2`; a requested live run fails if any live test was skipped; implementers never set live properties and never contact a server.
- Every documented command was run; ktfmt on Kotlin under `examples/android` too (apply the ktfmt plugin there); conventional commits; no AI attribution trailers.
- Verification per task: root `./gradlew ktfmtCheck`; consumer `cd examples/android && ./gradlew ktfmtCheck :app:testDebugUnitTest` (composite mode); from Task 5 onward `examples/android/build.sh` (evidence mode, managed device).

---

## File structure

```
gradle.properties                              + pizcoGroup=es.wiyarmir.pizco, pizcoVersion=0.1.0
gradle/libs.versions.toml                      + compose-bom, activity-compose, lifecycle-viewmodel-compose, ktor-client-okhttp, androidx-test-*, compose-ui-test, plugins android-application, kotlin-android, kotlin-compose
pizco-core/build.gradle.kts, pizco-model-http/build.gradle.kts   maven-publish; group/version; repositories { maven("evidence") from -PpizcoEvidenceRepo }
examples/android/settings.gradle.kts           catalog from ../../gradle/libs.versions.toml; includeBuild("../..") unless -PpizcoRepo; else maven(pizcoRepo) { content { includeGroup("es.wiyarmir.pizco") } }
examples/android/build.gradle.kts, gradle.properties, gradlew (copy of root wrapper)
examples/android/app/build.gradle.kts          application, compose, managed device api34, testInstrumentationRunnerArguments from -PpizcoLive*, BuildConfig from -PpizcoHttp*, verifyPizcoResolution task, ktfmt
examples/android/app/src/main/kotlin/es/wiyarmir/pizco/example/
  domain/ShoppingList.kt        Item, LedgerEntry, ShoppingList (StateFlow items, ledger, commit(item, key))
  domain/Tools.kt               AddItemInput(name, quantity, requestId) @Serializable, AddItemTool (WRITE, operationKey = "add_item:<requestId>", validate), ListItemsTool (READ)
  domain/ShoppingPolicy.kt      confirmation when quantity > 10
  store/FileSessionStore.kt     SessionStore over dir/sessions/<id>.json
  session/SessionOwner.kt       ViewModel: owners, admission slot, send/resume/recover/reconcile/cancel/recreateSession, UI state
  session/SessionUiState.kt     Phase sealed; state data class
  session/EventCollector.kt     EventSink → UI state
  config/HttpConfig.kt          BuildConfig + SharedPreferences; AdapterFactory (OpenAiChatAdapter over OkHttp, or NoModelAdapter)
  ui/SessionScreen.kt, ui/MainActivity.kt
examples/android/app/src/debug/AndroidManifest.xml + res/xml/network_security_config.xml (cleartext for 10.0.2.2 only)
examples/android/app/src/test/kotlin/...      FileSessionStoreTest, ShoppingListTest, OperationKeyTest, HttpConfigTest, SessionOwnerAdmissionTest (with a fake Session boundary? no — real Session + scripted adapter, test dispatcher)
examples/android/app/src/androidTest/kotlin/... ScriptedModelAdapter.kt (test copy), Gates.kt, FailingStore.kt, ConsumerSubsetTest.kt (items 1–13 incl. 5b, 8a–c), LiveSubsetTest.kt, Fixtures.kt
examples/android/build.sh                      evidence run + record
.github/workflows/ci.yml                       + Android consumer step
docs/decisions/0009-android-consumer-and-maven-packaging.md, rulings.md (next free), roadmap.md, README.md, ADR 0006 evidence row, plan findings log
```

---

### Task 1: Publications and the evidence repository

**Files:** root `gradle.properties` (+ `pizcoGroup`, `pizcoVersion`), `pizco-core/build.gradle.kts` and `pizco-model-http/build.gradle.kts` (`id("maven-publish")`; `group = providers.gradleProperty("pizcoGroup")`, `version = providers.gradleProperty("pizcoVersion")`; `publishing.repositories.maven { name = "evidence"; url = uri(providers.gradleProperty("pizcoEvidenceRepo").orElse(layout.buildDirectory.dir("evidence-repo").map { it.asFile.path })) }`; verify the AGP KMP library plugin's android variant is included in the KMP publication — if it needs `androidLibrary { … }` publishing configuration, add the minimal setting and record it), `gradle/libs.versions.toml` (catalog additions listed in the file structure; versions pinned to current stable at implementation time and recorded in the report).
**Tests:** `./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo=$(mktemp -d)` succeeds; the repository contains for each module the root `.module`/`.pom`, and `-jvm`, `-android` (aar + module), `-iosarm64`, `-iossimulatorarm64`, `-macosarm64`, `-js` artifacts; a JVM smoke *of the publication mechanics only* (not evidence): a throwaway Gradle init script or `--include-build`-free `gradle` invocation is NOT required — instead assert the file list with a shell check in the report. `./gradlew ktfmtCheck jvmTest -q` unchanged.
- [ ] Commit: `build: maven publications for pizco-core and pizco-model-http with an evidence repository`

### Task 2: Consumer build skeleton and resolution check

**Files:** `examples/android/{settings.gradle.kts,build.gradle.kts,gradle.properties,gradlew,gradlew.bat,gradle/wrapper/*}`, `examples/android/app/build.gradle.kts` (application id `es.wiyarmir.pizco.example`, minSdk 26, compileSdk 36, Compose enabled, `dependencies { implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion"); implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion"); … }` — coordinates always; the included build substitutes them in composite mode), `verifyPizcoResolution` task (walks the five classpaths; `ResolvedComponentResult` → `ModuleComponentIdentifier` with `repositoryName == "evidence"`… note: repository name is on `ResolvedArtifactResult`/`ResolvedVariantResult` via `ComponentSelectionCause`? Implementer verifies the API that exposes the repository; acceptable alternative: assert the artifact file path is under `pizcoRepo` — record which), `app/src/main/kotlin/.../ui/MainActivity.kt` placeholder screen, minimal manifest, ktfmt applied.
**Tests:** composite mode: `cd examples/android && ./gradlew :app:assembleDebug` builds against the included build; evidence mode: after Task 1's publish, `./gradlew -PpizcoRepo=<dir> :app:verifyPizcoResolution :app:assembleDebug` passes and `build/pizco-resolution.txt` lists both coordinates from the evidence repo; negative: with `-PpizcoRepo` set to an empty dir the build fails to resolve (proves no fallback); with composite mode `verifyPizcoResolution` fails (proves it detects substitution).
- [ ] Commit: `feat(android): standalone consumer build with isolated Maven resolution check`

### Task 3: Domain, store, policy (JVM-tested)

**Files:** `domain/ShoppingList.kt`, `domain/Tools.kt`, `domain/ShoppingPolicy.kt`, `store/FileSessionStore.kt`, `app/src/test/kotlin/...`.
**Interfaces produced:** `ShoppingList.commit(item: Item, operationKey: String): LedgerEntry`, `items: StateFlow<List<Item>>`, `ledger: List<LedgerEntry>`; `AddItemTool(list: ShoppingList, gate: suspend (AddItemInput) -> Unit = {})` — the gate hook lets tests suspend *after* commit (item 5) or *before* (item 5b) via two hooks: `beforeCommit`, `afterCommit`; `ListItemsTool(list)`; `ShoppingPolicy(confirmAbove = 10)`; `FileSessionStore(dir: File, io: CoroutineDispatcher = Dispatchers.IO)`.
**Tests (JVM, `testDebugUnitTest`):** `FileSessionStoreTest` (create-if-absent → 1; CAS → +1; stale revision → `Conflict(current)`; format mismatch → `IncompatibleFormat`; corrupt file → `Io`; two concurrent CAS under `runTest` with the real `Mutex` → one success one conflict; atomic rename leaves no partial file on a simulated failure); `ShoppingListTest` (ledger append, items order); `OperationKeyTest` (same `requestId` different argument order → same key; different `requestId` same name/quantity → different keys; blank name / quantity 0 or 100 → `Invalid`); `ShoppingPolicyTest`.
- [ ] Commit: `feat(android): shopping-list domain, confirmation policy and single-owner file session store`

### Task 4: SessionOwner, UI state, Compose screen, HTTP config

**Files:** `session/SessionOwner.kt`, `session/SessionUiState.kt`, `session/EventCollector.kt`, `config/HttpConfig.kt` (+ `AdapterFactory`, `NoModelAdapter`), `ui/SessionScreen.kt`, `ui/MainActivity.kt`, debug manifest + network security config, `app/build.gradle.kts` (`buildConfigField`s from `-PpizcoHttpBaseUrl`/`-PpizcoHttpModel`, debug only).
**Interfaces produced:** `SessionOwner(app: Application, adapterFactory: AdapterFactory, storeDir: File, clock…)` with `state: StateFlow<SessionUiState>`, `send(text)`, `cancel()`, `resume(decision)`, `recover(actionKey, resolution)`, `reconcile(actionKey, resolution)` (guards `Abort`), `recreateSession()`, `sessionForTests: Session` (internal, `@VisibleForTesting`), `activeOperation` slot semantics per spec §3.
**Tests (JVM):** `SessionOwnerAdmissionTest` with a real `Session`, a test `ScriptedModelAdapter` (put the test copy in `src/test` and share it with `androidTest` via a `testFixtures`-like shared source dir or duplication — record which) and `StandardTestDispatcher`: second `send` while one is active → `Busy` state, core untouched; `cancel()` cancels only the slot job (scope still active); `recreateSession()` refused while active, allowed after; `onCleared()` cancels and closes; `HttpConfigTest` precedence.
- [ ] Commit: `feat(android): ViewModel-owned session with one admission slot, Compose screen and HTTP configuration`

### Task 5: Managed device, instrumented consumer subset items 1–7

**Files:** `app/build.gradle.kts` (managed device `api34`; `testInstrumentationRunner` AndroidJUnitRunner; Compose UI test deps), `src/androidTest/kotlin/...` (`ScriptedModelAdapter`, `Gates`, `Fixtures`, `ConsumerSubsetTest` items 1, 2, 3a, 3b, 4, 5, 5b, 6, 7), `examples/android/build.sh` (first version: publish → verify → unit tests → `api34DebugAndroidTest` → record).
**Tests:** items per spec §4 with gated handlers; each asserts repository/ledger/store/`RunResult`/`ActionStatus`; run through `build.sh` in evidence mode on the managed device; record counts.
- [ ] Commit: `test(android): managed-device consumer subset, items 1–7`

### Task 6: Consumer subset items 8–13 and the live subset

**Files:** `ConsumerSubsetTest` items 8a/8b/8c, 9 (with `FailingStore`), 10, 11, 12 (`ActivityScenario.recreate()`), 13 (Compose interaction); `LiveSubsetTest` (Assume on instrumentation args; live cancellation waits for the first `TextDelta`; target label "emulator API 34 arm64-v8a"); `build.sh` gains `PIZCO_LIVE=1` handling and the skipped-check; `app/build.gradle.kts` forwards `-PpizcoLive*` into `testInstrumentationRunnerArguments`.
**Tests:** all items green on the managed device; live suite skipped with a printed reason (implementers never set the properties); `build.sh` fails when `PIZCO_LIVE=1` and a live test is skipped (simulate by pointing at an unreachable base URL? no — that would *fail*, not skip; simulate the skip path by running with `PIZCO_LIVE=1` and no properties and asserting the script's exit code is non-zero).
- [ ] Commit: `test(android): consumer subset items 8–13 and the env-gated live subset`

### Task 7: CI, ADR 0009, rulings, docs

**Files:** `.github/workflows/ci.yml` (+ `Android consumer` step running `examples/android/build.sh`), `docs/decisions/0009-android-consumer-and-maven-packaging.md`, `docs/decisions/rulings.md` (next free number: publications claimed vs produced; isolation assertion; `request_id` operation key; admission slot; recreation rules; store contract; emulator pin; commit-before-gate recovery lesson; active recovery vs historical reconciliation; live verifiability), `docs/roadmap.md` (3.2 row; follow-ups incl. a JVM artifact consumer and any core friction), `README.md` (Android section, only commands run; live marked not run in this PR), ADR 0006 evidence table (Android emulator row), findings log below.
**Tests:** full root chain `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test`, `examples/android/build.sh`, `swift/PizcoSwift/build.sh` (unchanged, must still pass), `spikes/swift-probe/run.sh` + log diff.
- [ ] Commit: `docs: ADR 0009, rulings and CI for the Android consumer`
- [ ] Final: whole-branch review; PR #9 body refreshed; `gh pr ready 9`. The maintainer runs the live subset (`PIZCO_LIVE=1 … build.sh`) and commits the record; 3.2 is done only then.

## Findings log (fill during execution)

| Task | Observation | Decision |
|---|---|---|
| 2 | No public Gradle 9.7 API names the repository a component was served from; resolved artifacts sit in `~/.gradle/caches/modules-2` under the Gradle-metadata artifact name (`pizco-core.aar`), not the repository file name, so neither a path nor a name check proves provenance; `incoming.artifacts` with no `artifactType` fails on `:app:debugCompileClasspath` with a variant ambiguity | Provenance is SHA-256 equality against the evidence repository's coordinate directory, off an `artifactView` filtered to Pizco module components with `artifactType = "aar"`, with the matched repository file named in the report (R-115). A second view for `artifactType = "jar"` was tried and reverted: on an Android classpath it returns AGP's `aar -> classes.jar` transform output, which no published file can match |
| 2 | `debugAndroidTestRuntimeClasspath` carries no Pizco artifact at all: AGP resolves it to the instrumentation APK's own dependencies, the application under test supplying the rest | It is walked for substitution, version and provenance but exempt from the presence requirement, as an explicit `presenceRequiredClasspaths` input; spec §2 amended (R-116) |
| 2 | Compose 1.12.x (`compose-bom` 2026.08.00+) and `androidx-lifecycle` 2.11.0 declare `minCompileSdk=37`, so `checkDebugAarMetadata` fails against the spec's `compileSdk = 36` | `compose-bom` pinned to 2026.06.01 and `androidx-lifecycle` to 2.10.0, with the reason inline in the catalog; raising `compileSdk` is a deliberate spec amendment (R-117) |
| 2 | AGP 9.4's built-in Kotlin rejects `org.jetbrains.kotlin.android` outright, and without the Kotlin Gradle plugin the `kotlin-test` framework actuals are never selected (`kotlin.test.Test` unresolved) | The catalog entry is removed, the consumer applies AGP + compose + serialization + ktfmt, and the test framework comes from `kotlin("test-junit")` (R-118) |
| 2 | `content { includeGroup(...) }` only permits a repository to serve a group; it does not stop google/mavenCentral being asked for it | The evidence repository is declared with `exclusiveContent { forRepository { … }; filter { includeGroup("es.wiyarmir.pizco") } }`; the partial-repo negative's "Searched in the following locations" now lists the evidence repository alone |
| 2 | No JDK 17 on the maintainer's machine (four 21.x, one 18.0.2.1), so `jvmToolchain(17)` fails to configure | `jvmTarget`/`compileOptions` at 17 without a toolchain, as the library build already does |
| 3 | `ToolHooks` carries only the decoded `AddItemInput`, so an `afterCommit` hook cannot observe core's `ToolContext.idempotencyKey` (the brief expected the key to be recorded through that hook) | The hook signatures stay as prescribed — they exist so the gated tests can suspend around the commit — and `ToolsThroughCoreTest` records the key with a small decorating `Tool` (`Tool<AddItemInput, AddItemOutput> by delegate`) that overrides `execute`. Kotlin interface delegation works across the `context(_: Raise<ToolFailure>)` member |
| 3 | `ShoppingList` exposing `items: StateFlow<List<Item>>` and `ledger` as two independently published values would let a reader see the item without its ledger entry | All state is one immutable `Snapshot` in a `MutableStateFlow`, read by `snapshot()` and `ledger`; `items` is a second flow projecting the same value for the UI. One coroutine `Mutex` remains the single mechanism guarding the commit transaction |
| 3 | `PizcoJson` has `encodeDefaults = false`, so `SessionState.formatVersion` is absent from a normally written file and the reader must fall back to `SESSION_FORMAT_VERSION`, exactly as `InMemorySessionStore.decode` does | `FileSessionStore.decode` mirrors that fallback; the `IncompatibleFormat` test writes an explicit `"formatVersion": 99` into the state object rather than relying on a round trip |
| 3 | A `Schema.Int(maximum = 99)` on `quantity` made the business ceiling unreachable: core rejects the call as `SCHEMA_INVALID` before `Tool.validate` runs, so the rule's own message never reaches the model | The schema states `minimum = 1` only, per spec §3; the ceiling stays in `validate` and `ToolsThroughCoreTest` asserts `ErrorCodes.INVALID_ARGUMENTS` (not `SCHEMA_INVALID`) plus a successful scripted repair |
| 3 | `File.renameTo` reports failure by returning `false`, so the store's failure branch needed a portable way to make a rename impossible | The test pre-creates the target path as a *non-empty directory*: `read` skips it (not a regular file) and the rename cannot replace it. The write and the rename now share one `try/catch` that deletes the temp file on any failure |

