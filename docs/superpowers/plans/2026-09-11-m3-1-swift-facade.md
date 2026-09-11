# M3.1 — Swift Facade and Apple Packaging Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship `pizco-interop-apple` (an export-safe Kotlin facade built as a release static `Pizco.xcframework`), the `swift/PizcoSwift` package (idiomatic Swift API, pure-Swift scripted adapter, 19-item consumer test suite on macOS and iOS Simulator), the generated-header boundary check, and ADR 0008 with rulings — without touching `pizco-core`.

**Architecture:** Every core type stays behind private delegates in `pizco-interop-apple`; the framework exports only that module. Host extension points (tool, store, policy, model adapter) are non-generic Kotlin interfaces using a start/completion/cancel-token handshake; runs, opens and reconciles are handles whose own coroutine performs admission under one `Mutex`; the terminal outcome lives in a deferred apart from a bounded event channel; a host model adapter emits through an acknowledged, lossless single-sender protocol. The Swift package converts Kotlin enums with an explicit unknown path, pulls events through a custom `AsyncSequence`, and isolates SDK access in one actor under strict concurrency.

**Tech Stack:** Kotlin 2.4.10 / coroutines 1.11.0 / Arrow 2.2.3 / Ktor 3.5.2 (+ `ktor-client-darwin`), Kotlin/Native classic Objective-C export, `XCFramework()` Gradle DSL, SwiftPM with a local `binaryTarget`, Swift 6.3 / Xcode 26.4, `xcodebuild test`.

**Spec:** `docs/superpowers/specs/2026-09-11-m3-1-swift-facade-design.md` (binding, revision 4). Working agreements: `AGENTS.md`.

## Global Constraints

- `pizco-core`, `pizco-testing`, `pizco-model-http` unchanged unless a defect is found (then a ruling row). New modules: `pizco-interop-apple`, `tools/apple-header-check`; new Swift package `swift/PizcoSwift`.
- Targets `iosArm64`, `iosSimulatorArm64`, `macosArm64`; deployment targets iOS 17.0 / macOS 14.0; release static framework `Pizco`; no x86_64.
- No public declaration in `pizco-interop-apple` mentions a core, model-http, Arrow, coroutines or serialization type, a generic type, a value class, a default argument, a context parameter, `Flow` or `Either`. Dependencies on those modules are `implementation`. `@HiddenFromObjC` only for documented Kotlin-only conveniences.
- Concurrency (AGENTS.md): one coroutine `Mutex` for admission state, held only around the state transaction, never while joining or during host calls; `CompletableDeferred`/`Channel`/atomics elsewhere; no JVM locks; no `runBlocking` on the facade path; `close()` under `NonCancellable`.
- Typed errors: Arrow `catch` at every host-callback boundary; `CancellationException` is never swallowed and never mapped to `host_error`.
- `CANCELLED`/`CLOSED` are outcomes, never exceptions across the bridge; a run that never reached core has `runId == null`.
- Swift package builds with `-strict-concurrency=complete`, warnings as errors; no `@unchecked Sendable` in `PizcoSwift`.
- No unbounded queue: event channel capacity 64, emitter buffer 16 with one in-flight sender; stalled consumers are detached, never buffered.
- Live tests skip (reported as skipped) without `PIZCO_HTTP_BASE_URL` and `PIZCO_HTTP_MODEL`; nothing in CI contacts a server; implementers never set those variables.
- Every documented command was run; ktfmt; conventional commits; no AI attribution trailers.
- Verification per Kotlin task: `./gradlew ktfmtCheck :pizco-interop-apple:macosArm64Test :pizco-interop-apple:iosSimulatorArm64Test`; per Swift task: `swift/PizcoSwift/build.sh` (both destinations); Task 1 onward also `:pizco-interop-apple:headerCheck`.

---

## File structure

```
gradle/libs.versions.toml                          + ktor-client-darwin
settings.gradle.kts                                + :pizco-interop-apple, :tools:apple-header-check
pizco-interop-apple/build.gradle.kts               apple targets, XCFramework("Pizco"), headerCheck (JavaExec), exported-symbols input
pizco-interop-apple/exported-symbols.txt           allow-list (one ObjC class/protocol name per line)
pizco-interop-apple/src/appleMain/kotlin/es/wiyarmir/pizco/interop/apple/
  Outcomes.kt        RunOutcome, RunOutcomeKind, OpenOutcome, ReconcileOutcome, CreateOutcome, StoreError, RunFailure, BudgetUsage, SessionSnapshot, PendingConfirmation, RecoveryRequest, ConfirmationDecision, RecoveryResolution, Budgets, SessionConfig
  Events.kt          Event, EventKind, EventSink, SnapshotObserver, Subscription
  HostCall.kt        HostCancelToken, internal hostCall{} bridge, LateCompletionCounter
  Tools.kt           ToolKind, ToolDefinition, ToolBinding, ToolHandler, ToolCompletion, ToolContext, ValidationOutcome, RegistrationOutcome, RegistrationError, ToolRegistryHandle (+ private HostTool : Tool<JsonElement, JsonElement>)
  SchemaSubset.kt    internal parse(inputSchemaJson): Either<SchemaError, Schema.Obj> and render(Schema): JsonObject
  Store.kt           SessionStoreHandler, LoadCompletion, CasCompletion (+ private HostStore : SessionStore)
  Policy.kt          PolicyHandler, DecisionCompletion, ActionToDecide (+ private HostPolicy : ExecutionPolicy)
  Adapters.kt        ModelAdapterHandle, Adapters.http/host, ModelAdapterHandler, ModelEmitter, EmitAck (+ private HostModelAdapter, AckedEmitter)
  HostModelJson.kt   @Serializable HostModelRequest/HostModelResponse (format 1) and converters
  SessionHandle.kt   SessionHandle, admission (OPEN/CLOSING/CLOSED), OpenHandle, RunHandle, ReconcileHandle, event channel + terminal deferred, subscriptions, close()
  Pizco.kt           object Pizco { createSession(...) ; version }
pizco-interop-apple/src/appleTest/kotlin/.../  RunOutcomeMappingTest, HostCallTest, ToolAdapterTest, SchemaSubsetTest, StoreAdapterTest, PolicyAdapterTest, AdapterHandleTest, EmitterTest, EventDeliveryTest, SessionHandleLifecycleTest
tools/apple-header-check/                          JVM module: main(headerPath, allowListPath) exit 0/1; HeaderCheckTest with fixtures (clean, leaked core symbol, unlisted export, generic)
swift/PizcoSwift/Package.swift                     binaryTarget Pizco (path), targets PizcoSwift, PizcoScripted, PizcoSwiftTests
swift/PizcoSwift/Sources/PizcoSwift/               Session.swift (actor), Outcomes.swift (enums + fromKotlin + parity helpers), RunStream.swift, Protocols.swift (PizcoTool/Store/Policy/ModelAdapter + Kotlin adapters), JSONValue.swift
swift/PizcoSwift/Sources/PizcoScripted/            ScriptedAdapter.swift (steps, ack-awaiting emitter use, request/emission records)
swift/PizcoSwift/Tests/PizcoSwiftTests/            ConsumerSubsetTests.swift (items 1–19), LiveSubsetTests.swift (env-gated), FileStore.swift (atomic CAS test store)
swift/PizcoSwift/build.sh, release.sh
.github/workflows/ci.yml                           + assemble XCFramework, headerCheck, build.sh
docs/decisions/0008-swift-facade-and-apple-packaging.md, docs/decisions/rulings.md (R-80…), README.md, docs/roadmap.md, ADR 0006 evidence table
```

---

### Task 1: Module skeleton, XCFramework, header check

**Files:** `settings.gradle.kts`, `gradle/libs.versions.toml` (`ktor-client-darwin`), `pizco-interop-apple/build.gradle.kts` (targets; `implementation(project(":pizco-core"))`, `implementation(project(":pizco-model-http"))`, `implementation(libs.ktor.client.darwin)`; `val xcf = XCFramework("Pizco")`; each target `binaries.framework("Pizco") { isStatic = true; xcf.add(this); binaryOption("bundleId", "es.wiyarmir.pizco"); freeCompilerArgs += "-Xbinary=bundleShortVersionString=0.1.0" }`; deployment targets via `-Xoverride-konan-properties=osVersionMin.ios_arm64=17.0;osVersionMin.ios_simulator_arm64=17.0;osVersionMin.macos_arm64=14.0`), `pizco-interop-apple/src/appleMain/.../Pizco.kt` (`public object Pizco { public val version: String }` only), `pizco-interop-apple/exported-symbols.txt`, `tools/apple-header-check` (JVM: `HeaderCheck.run(header: String, allowList: Set<String>): List<Violation>`; rules: every `@interface`/`@protocol` name must be in the allow-list; every identifier matching `^Pizco[A-Z]\w*` inside signatures must be in the allow-list; a signature containing `<` other than `NSArray<Pizco…>`/`id<Pizco…>` is a generic leak; forbidden substrings `Kotlinx_`, `Arrow_`, `Kotlin(Base|Unit|Throwable)` except `PizcoBase` — the header's own root class name is allow-listed), `headerCheck` = `JavaExec` depending on `linkReleaseFrameworkMacosArm64`, inputs the header and the allow-list.
**Tests:** `HeaderCheckTest` with four fixture headers (clean; leaked `PizcoKotlinx_serialization_jsonJsonElement`; unlisted `@interface`; generic `NSDictionary<NSString *, PizcoFoo *>`); `./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework` produces `build/XCFrameworks/release/Pizco.xcframework` with three slices; `headerCheck` passes on the skeleton.
- [ ] Commit: `feat(interop-apple): module skeleton, release XCFramework and generated-header check`

### Task 2: Outcome models and mapping

**Files:** `Outcomes.kt` (all final classes from spec §2.2 with nullable fields; `Budgets(maxTurns: Int, maxToolCalls: Int, maxRepairs: Int, wallDeadlineMillis: Long, maxArgumentBytes: Int, maxToolResultBytes: Int)`; `SessionConfig`), `internal fun RunResult.toOutcome(): RunOutcome`, `internal fun StoreFailure.toStoreError()`, `internal fun SessionSnapshot(core).toFacade()`, `internal fun Budgets.toCore()`.
**Interfaces produced:** `RunOutcomeKind`, `RunOutcome(kind, runId: String?, text, question, pendingConfirmation, exhaustedLimit, failure, recovery, usage, hostCallbackFailure, sinkDetached, lateCompletions: Int)`, `OpenOutcome`, `ReconcileOutcome`, `CreateOutcome(handle: SessionHandle?, error: CreateError?)` (handle wired in Task 6).
**Tests:** `RunOutcomeMappingTest`: exhaustive `when` over every `RunResult` subclass asserts kind and exactly the non-null fields; `RECOVERY_REQUIRED` carries actionId/actionKey/toolName/toolVersion/argumentsJson/idempotencyKey/startedAt; `StoreFailure` → three kinds; snapshot mapping keeps revision and unresolved actions and the raw `stateJson`.
- [ ] Commit: `feat(interop-apple): export-safe outcome models mapped from core results`

### Task 3: Host-call handshake and Swift-authored tools

**Files:** `HostCall.kt` (`public interface HostCancelToken { fun cancel() }`; `internal suspend fun <T> hostCall(counter: LateCompletionCounter, start: (resume: (T) -> Unit) -> HostCancelToken?): T` = `suspendCancellableCoroutine` + `invokeOnCancellation { token?.cancel() }` + atomic `resumed` flag: first resume wins, later ones `counter.increment()`; token arriving after cancellation is cancelled immediately), `Tools.kt` (spec §2.4 types; `private class HostTool(def, handler, schema) : Tool<JsonElement, JsonElement>` with `validate` = core `SchemaValidator` then `handler.validate(canonicalJson)`, `operationKey` delegation, `execute` = `hostCall` mapping `ToolCompletion` to output or `raise(ToolFailure.Failure/Uncertain)`; `cancelled()` resumes with a `CancellationException`), `SchemaSubset.kt` (parse the exact `toJsonSchema` output back to `Schema`, reject everything else with a path; nullable only as `{"anyOf":[inner,{"type":"null"}]}`), `ToolRegistryHandle.build(bindings): RegistrationOutcome` (duplicate/empty names, schema errors; no reserved-name check here).
**Tests:** `HostCallTest` (completion wins; cancel wins and token invoked; cancel before token → token cancelled on arrival; late completion counted once and ignored; `cancelled()` → `CancellationException` propagates); `ToolAdapterTest` (validation order; business `INVALID` → `ValidationResult.Invalid`; `operationKey` passthrough; `uncertain` → `ToolFailure.Uncertain`; a write cancelled mid-flight through a real `Session` leaves `ActionStatus.Uncertain("cancelled during execution")` in state and a later run reports `RECOVERY_REQUIRED`); `SchemaSubsetTest` (`parse(render(s)) == s` for every core shape incl. nested and nullable; each rejected construct names its path).
- [ ] Commit: `feat(interop-apple): host-call handshake, Swift-authored tools and the schema subset`

### Task 4: Store and policy handlers

**Files:** `Store.kt` (spec §2.5; `private class HostStore(handler) : SessionStore` — `load` via `hostCall` mapping the four completions; `compareAndSet` checks `newRevision == (expected ?: 0) + 1` else `StoreFailure.Io("revision mismatch …")` surfaced as `StoreError(REVISION_MISMATCH)` by the outcome mapper; encode/decode with `PizcoJson`), `Policy.kt` (spec §2.6; `private class HostPolicy(handler) : ExecutionPolicy`).
**Tests:** `StoreAdapterTest` (create-if-absent with `expectedRevision == null` → stored 1; wrong returned revision → `REVISION_MISMATCH`; `missing`/`conflict`/`incompatibleFormat`/`io` map to distinct kinds; two concurrent CAS against a test handler that serialises correctly yield one stored one conflict; a handler that suspends between compare and write without a lock is shown to double-store — documenting the obligation — and the facade still reports it as `REVISION_MISMATCH` on the second); `PolicyAdapterTest` (allow/deny/requireConfirmation round trip; `allowedTools` filtering reaches `TurnEngine`; cancellation of a suspended `decide` cancels the token).
- [ ] Commit: `feat(interop-apple): Swift-authored session store and policy`

### Task 5: Model adapters and the acknowledged emitter

**Files:** `HostModelJson.kt` (`@Serializable HostModelRequest(format = 1, instructions, messages, tools: List<HostToolSpec>, limits: HostLimits, repairHint)`, `HostModelResponse` wraps core `ModelResponse` serializer; converters both ways), `Adapters.kt` (`ModelAdapterHandle(identity, reservedToolNames, close)`; `Adapters.http(...)` = `OpenAiChatAdapter(HttpClient(Darwin), OpenAiChatConfig(...))`, reserved `["ask_user"]`; `Adapters.host(handler, identity, structuredActions, streaming, reserved)` = `private class HostModelAdapter : ModelAdapter` whose `generate` is `channelFlow { }` with `buffer(16)` and the single-sender pending-pair algorithm of spec §2.7: `AckedEmitter` holds `pending: (event, ack)?` behind an atomic reference; a call when `pending != null` → `ack.rejected("overrun")`; otherwise set pending and signal the sender coroutine (a `Channel<Unit>(CONFLATED)` wake-up), which does `send(event)` then `ack.accepted()` then clears pending; terminal ordering through the same slot; after a terminal → `rejected("after_terminal")` + counter; on cancellation → pending ack `rejected("cancelled")`, token cancelled).
**Tests:** `AdapterHandleTest` (request DTO round trip incl. tool schemas and limits; `HostModelResponse` → core `ModelResponse`; reserved names surface on the handle; `http` builds without contacting anything and `close()` closes the client); `EmitterTest` (losslessness: fill 16, park one uniquely identified delta, resume collection, every acked event exactly once in order; same with a terminal in the pending slot; overrun rejected without allocation; after-terminal rejected and counted; cancellation resumes the parked ack `rejected("cancelled")` and cancels the token; a producer awaiting acks is bounded by the collector — measured max in-flight is 17).
- [ ] Commit: `feat(interop-apple): HTTP and host model adapters with a lossless acknowledged emitter`

### Task 6: SessionHandle, admission, events, close

**Files:** `Events.kt`, `SessionHandle.kt` (spec §2.1 and §2.3: `state` behind `Mutex`; `start*`/`open` create the handle, `launch` the handle coroutine in the session scope (`SupervisorJob() + Dispatchers.Default`), register `job.invokeOnCompletion` **outside** the body to complete the deferred `CANCELLED`/`CLOSED` when the body never ran; body: `mutex.withLock { if (state != OPEN) return CLOSED }` then the core call outside the lock; per-run `Channel<Event>(64)`; facade `EventSink` = `send` under `withTimeoutOrNull(remainingWall)` → detach on timeout; terminal `CompletableDeferred<RunOutcome>` completed in a `NonCancellable` completion handler; `nextEvent()` synthesises `RUN_FINISHED`; `releaseEvents()`; push-form sink drain; conflated snapshot subscriptions; `close()` three-step), `Pizco.kt` (`createSession` validates tool names against `adapter.reservedToolNames`, builds core `Session` with `HostStore`/`HostPolicy`/registry, returns `CreateOutcome`).
**Tests:** `EventDeliveryTest` (order; `RUN_FINISHED` synthesised after drain; full buffer + nobody reading → `await()` returns for normal completion and for cancellation; buffered events readable after `await()`; stalled consumer detached with `sinkDetached`; released stream drops buffer and still yields `RUN_FINISHED`; throwing push sink detached, `hostCallbackFailure` set; conflated snapshots); `SessionHandleLifecycleTest` (`OPEN→CLOSING→CLOSED`; contended-guard race in both orders via an internal test hook that holds the mutex; 100 uncontended races leave no live child; `open`/`reconcile` in flight → `CANCELLED`; cancel-before-start → `CANCELLED`, `runId == null`, adapter saw nothing, completion via the outside handler; completion racing cancel keeps `COMPLETED`; operations after close → `CLOSED`; a sink calling `currentSnapshot()` during close does not deadlock; reserved name refused by `createSession` with the HTTP adapter and accepted with a host adapter reserving nothing).
- [ ] Commit: `feat(interop-apple): session handle with admission states, bounded events and independent terminal outcomes`

### Task 7: Swift package, streams, tools, first consumer tests

**Files:** `swift/PizcoSwift/Package.swift` (tools-version 6.0; `binaryTarget(name: "Pizco", path: "../../pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework")`; `PizcoSwift` depends on `Pizco`; `PizcoScripted` depends on `PizcoSwift`; test target depends on both; `swiftSettings: [.enableExperimentalFeature("StrictConcurrency=complete")]` or `-strict-concurrency=complete` via `unsafeFlags` for tests only; `platforms: [.iOS(.v17), .macOS(.v14)]`), `Outcomes.swift` (`enum RunOutcome` etc.; `static func from(_ k: PizcoRunOutcomeKind) -> Kind` with `.unknown(String)`; `allKotlinValues()` helpers for parity), `RunStream.swift` (custom `AsyncSequence`; `next()` checks `Task.isCancelled`, `withTaskCancellationHandler { try await handle.nextEvent() } onCancel: { handle.releaseEvents() }`; `release()`; iterator `deinit` best-effort release), `Session.swift` (`actor Session`: `init(config:adapter:tools:policy:store:)` via `Pizco.createSession`; `open()`, `run(_:)`, `resume`, `recover`, `reconcile`, `cancel(_:)`, `snapshots`, `close()`), `Protocols.swift` (`PizcoTool`, `PizcoSessionStore`, `PizcoPolicy`, `PizcoModelAdapter`, all `Sendable`; adapters to the Kotlin handshake interfaces: run the Swift method in a `Task`, complete once, return a token cancelling the `Task`; `CancellationError` → `cancelled()`), `JSONValue.swift`, `PizcoScripted/ScriptedAdapter.swift` (steps `respond(text:calls:)`, `fail`, `malformed`, `hang`; awaits every ack; records requests and ack/reject counts), `build.sh` (assemble via Gradle, `xcodebuild test` on macOS and first available iPhone simulator, grep the linked framework path, print Xcode/Swift/runtime versions), `ConsumerSubsetTests.swift` items 1–7 and 19 (enum parity).
**Tests:** consumer items 1 (round trip), 2 (business validation), 3 (operation-key dedupe), 4 (deltas in order), 5 (cancel from Swift), 6 (cancel from Kotlin), 7 (cancel-before-start, `runId == nil`), 19 (parity: every Kotlin enum value maps to a non-unknown case); `build.sh` green on both destinations under strict concurrency with warnings as errors.
- [ ] Commit: `feat(swift): PizcoSwift package with actor session, pull event stream, Swift tools and scripted adapter`

### Task 8: Remaining consumer tests and the live subset

**Files:** `Tests/PizcoSwiftTests/FileStore.swift` (per-session lock across compare and write, temp file + atomic rename), `ConsumerSubsetTests.swift` items 8–18, `LiveSubsetTests.swift` (skips with a printed reason unless `PIZCO_HTTP_BASE_URL` and `PIZCO_HTTP_MODEL` are set; compatibility assertions only; labels the target from `#if os(iOS)`/simulator checks), `release.sh`.
**Tests:** 8 (late commit after cancellation: `open` → `OPENED` with unresolved action, next run `RECOVERY_REQUIRED`, `lateCompletions == 1`), 9 (confirmation reject/approve), 10 (uncertain write, recover, reconcile after recreation, `ABORT` → `INVALID_ARGUMENT`), 11 (store failures incl. concurrent CAS and `REVISION_MISMATCH`), 12 (session recreation, contiguous revisions), 13 (registration: reserved name per adapter; unsupported schema construct with path), 14 (close races), 15 (stalled consumer through the scripted emitter, ack/reject counts), 16 (abandoning consumer), 17 (full buffer, nobody reading, completion and cancellation), 18 (emitter contract and losslessness); live subset skips locally (implementer never sets the variables).
- [ ] Commit: `test(swift): complete the consumer subset and the env-gated live subset`

### Task 9: CI, docs, rulings

**Files:** `.github/workflows/ci.yml` (+ `./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck`, `swift/PizcoSwift/build.sh`), `docs/decisions/0008-swift-facade-and-apple-packaging.md` (spec §6 contents; research table as observations; contract equivalence table core → facade → consumer test number; toolchain and deployment targets as printed by `build.sh` on the implementer's machine, with the maintainer's CI run to be recorded), `docs/decisions/rulings.md` (R-80… after checking the ledger: single artifact with a Swift scripted adapter; handshake and late-completion rule; `CANCELLED`/`CLOSED` outcomes and null run id; admission through handle-owned coroutines; terminal outcome apart from the buffer and synthesised `RUN_FINISHED`; detach-on-stall and detach-on-throw; acknowledged single-sender emitter; schema subset = exact `toJsonSchema` output; revision check; enum conversion with parity; session recreation label), `README.md` (Swift consumption section with the exact commands run), `docs/roadmap.md` (3.1 row with evidence; 3.2 and 3.3 rows), ADR 0006 evidence table (+ macOS and iOS Simulator rows for what actually ran), findings log below.
**Tests:** `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck` and `swift/PizcoSwift/build.sh`; every README command re-run.
- [ ] Commit: `docs: ADR 0008, rulings and CI for the Swift facade`
- [ ] Final: whole-branch review; PR #8 body refreshed; `gh pr ready 8`. The maintainer runs the live subset against local Ollama on macOS and iOS Simulator and records the labels in ADR 0008; 3.1 is done only then.

## Findings log (fill during execution)

| Task | Observation | Decision |
|---|---|---|
