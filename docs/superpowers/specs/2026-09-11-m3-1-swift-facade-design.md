# Milestone 3.1 — Swift facade and Apple packaging

Status: draft for design review · 2026-09-11 · branch `m3-1-swift-facade` · PR #8

## Goal

Let a Swift application use Pizco through a packaged artifact: create a session, supply a
Swift-authored tool and a Swift-authored store, receive streamed events, cancel a run, control
approvals, recreate the session and continue. Prove it with a Swift test suite that consumes the
built release XCFramework through Swift Package Manager on macOS and on an iOS Simulator, with the
scripted adapter in CI and the HTTP adapter over Ktor Darwin when a local server is configured.

Milestone 3 is split (decision 2026-09-11): 3.1 is this spec; 3.2 is the Android consumer; 3.3 is
embedded inference on named devices, which is also where process-death recovery evidence lives.

## Exit evidence (roadmap)

Packaged-artifact Swift consumer passes the consumer subset on macOS and iOS Simulator; the
facade's export boundary is checked by a generated-header test; the live subset ran against a
local server on at least one Apple target and is labelled as simulator or macOS evidence, never
device evidence.

## Decisions taken with the maintainer (2026-09-11)

- Facade approach: a Kotlin interop module presenting export-safe shapes over the classic
  Objective-C export, plus a thin Swift package on top. Not SKIE, not Swift Export, and no change to
  `pizco-core` for export reasons. The Kotlin shapes are chosen so that Swift Export would export
  them cleanly, making a later switch a packaging change rather than an API change.
- Consumer subset runs against the scripted adapter in CI and against the HTTP adapter when
  `PIZCO_HTTP_*` is set; skipped otherwise, never passed.
- Consumer form: a SwiftPM package with a test target, no UI.
- Restart in 3.1 means **session recreation** over a Swift-implemented store; process-death recovery
  is 3.3.
- Targets `iosArm64`, `iosSimulatorArm64`, `macosArm64`; deployment targets iOS 17 and macOS 14; no
  x86_64.
- Maintainer review adjustments (applied throughout): core types never enter facade signatures,
  enforced by private delegates, `implementation` dependencies and a generated-header check;
  `@HiddenFromObjC` is for deliberate Kotlin-only entry points only; scripted inference lives in a
  test-support artifact, not the production API; every core semantic the facade exposes has an
  explicit equivalent (business validation, operation keys, idempotency key, schema subset, store
  failure taxonomy with create-if-absent and returned revision, policy configuration, per-operation
  outcome types, recovery identifiers); `startRun → handle → await/cancel` is the single
  cancellation primitive; the facade owns its scope and the Swift caller owns the facade;
  cancellation is tested in both directions; event ordering, buffering, termination and
  subscription ownership are specified; consumer evidence adds business validation and
  operation-key deduplication, CAS conflict and store-failure propagation, confirmation rejection
  and uncertain-write recovery, and cancellation reaching a suspended Swift handler; findings are
  recorded as observations and only the facade constraints are binding.

## Research record (observations, not binding)

Toolchain on record: Kotlin 2.4.10, kotlinx-coroutines 1.11.0, Arrow 2.2.3, Ktor 3.5.2, Swift 6.3,
Xcode 26.4, Gradle 9.7.1. The full brief with sources goes into ADR 0008; the parts that shaped the
design:

- A throwaway Swift Export trial on the 2.1 spike module (Kotlin 2.4.10, `swiftExport { }`,
  reverted) generated a Swift surface for core. Observed: value classes export as final classes;
  default arguments are still all-required; the sealed `RunResult` is a protocol plus seven final
  classes with no enum on 2.4.10; `StateFlow<SessionSnapshot?>` is a typed
  `KotlinTypedStateFlow`; `Either` is erased; `Tool.validate` erases to `KotlinBridgeable?`;
  `Tool.execute` (a context parameter) is absent; the compile step failed on opt-in requirements
  inside the generated coroutines and stdlib bridges. Swift Export is Alpha in 2.4.x.
- SKIE 0.10.14 supports Kotlin 2.0–2.4.10 (Apache-2) and generates enums and `AsyncSequence`, but
  is a compiler plugin tied to Kotlin releases, has no `Sendable` story, and does not address
  generic interface members or context parameters — the two constructs that actually block a
  Swift-authored tool.
- JetBrains interop guidance: generics only on classes, prefer final classes, `@ObjCName` and
  `@HiddenFromObjC` for surface control; Swift-implementable extension points converge on
  non-generic protocols with boxed or string payloads.
- Distribution: release-only static XCFramework through a SwiftPM `binaryTarget`; debug
  Kotlin/Native binaries can fail to load on newer SDKs (seen in the 2.1 spike); CocoaPods trunk
  goes read-only on 2026-12-02; Kotlin 2.4.20 generates `Package.swift` from
  `assembleSharedXCFramework` (not used here; we stay on 2.4.10).
- Swift 6 strict concurrency: exported Kotlin classes are not `Sendable`; the recommended consumer
  shape is one actor owning SDK access with continuations and `AsyncStream` at the boundary.

## 1. Modules and boundary

```
pizco-interop-apple/            Kotlin, explicitApi, targets iosArm64 iosSimulatorArm64 macosArm64
  src/appleMain/kotlin/es/wiyarmir/pizco/interop/apple/   the exported facade (package flattened to `Pizco` prefix)
  src/appleTest/kotlin/...                                 Kotlin-side tests of the adapters (run as macosArm64Test / iosSimulatorArm64Test)
pizco-interop-apple-testing/    Kotlin, same targets; scripted adapter factory for consumers' tests
swift/PizcoSwift/               SwiftPM package
  Package.swift                 binaryTarget "Pizco" (local path to the built XCFramework), library "PizcoSwift", test target "PizcoSwiftTests"
  Sources/PizcoSwift/           idiomatic Swift API over the Pizco module
  Tests/PizcoSwiftTests/        the consumer subset
  build.sh                      assembles the XCFramework(s) and runs xcodebuild test on both destinations
  release.sh                    zips the release XCFramework and prints its checksum (maintainer publishes)
```

Binding boundary rules (checked, not aspirational):

- `pizco-interop-apple` depends on `pizco-core` and `pizco-model-http` with `implementation`, never
  `api`, and the framework exports **only** `pizco-interop-apple`. `pizco-interop-apple-testing`
  depends on `pizco-testing` with `implementation` and is exported only into the test XCFramework
  (`PizcoTesting`), never into `Pizco`.
- No public declaration in either module mentions a `pizco-core`, `pizco-testing`,
  `pizco-model-http`, Arrow, kotlinx-coroutines or kotlinx-serialization type in its signature.
  Wrapping is by private delegates. This is what keeps core out of the header; `@HiddenFromObjC` is
  used only where a Kotlin-only convenience is deliberately offered (documented per use).
- **Generated-header check.** A JVM test task `:pizco-interop-apple:headerCheck` (Gradle task that
  depends on the macOS framework link) parses `Pizco.framework/Headers/Pizco.h` and fails if any
  declaration references an identifier matching `Pizco(Es_wiyarmir_pizco_)?(Session|RunResult|
  Tool|ModelAdapter|EventSink|SessionStore|Either|StateFlow|Flow|Json|KSerializer)` other than the
  facade's own `Pizco`-prefixed classes, and if the header declares more than the allow-listed
  facade symbols. The allow-list is a committed file, `pizco-interop-apple/exported-symbols.txt`,
  reviewed like an API dump.
- The framework is **static**, **release**, with `binaryOption("bundleId")` set and
  `baseName = "Pizco"`; deployment targets iOS 17.0 and macOS 14.0.

## 2. Interop contracts (Kotlin side, exported)

Naming: Kotlin classes are unprefixed inside `es.wiyarmir.pizco.interop.apple` (`SessionHandle`,
`RunHandle`, …); the framework's Objective-C prefix is the framework name, so Swift sees
`PizcoSessionHandle`, and the Swift package re-exports them under short names. Shapes:

- Final classes only, no generics, no value classes or default arguments in exported signatures,
  no context parameters, no `Flow` in signatures, no Kotlin `Either`. Enums are Kotlin `enum class`
  (they export as ObjC enums usable in a Swift `switch` via the generated wrapper). Optional fields
  are nullable properties. Ids are `String`.

### 2.1 Session

```kotlin
public class SessionConfig(
  public val instructions: String,
  public val budgets: Budgets,              // final class mirroring core Budgets (maxTurns, maxToolCalls, maxRepairs, wallDeadlineMillis, maxArgumentBytes, maxToolResultBytes)
  public val deduplicateWrites: Boolean,
  public val maxTranscriptMessages: Int,
)

public class SessionHandle internal constructor(...) {
  public val id: String
  public suspend fun open(): OpenOutcome                               // kind: OPENED | STORE_CONFLICT | STORE_INCOMPATIBLE_FORMAT | STORE_IO; snapshot? ; error?
  public fun startRun(text: String, sink: EventSink?): RunHandle      // the single run primitive
  public fun startResume(decision: ConfirmationDecision, sink: EventSink?): RunHandle
  public fun startRecover(actionKey: String, resolution: RecoveryResolution, sink: EventSink?): RunHandle
  public suspend fun reconcile(actionKey: String, resolution: RecoveryResolution): ReconcileOutcome  // kind: RECONCILED | NOT_FOUND | NOT_UNRESOLVED | BUSY | STORE_CONFLICT | STORE_INCOMPATIBLE_FORMAT | STORE_IO
  public fun observeSnapshots(observer: SnapshotObserver): Subscription
  public fun currentSnapshot(): SessionSnapshot?
  public suspend fun close()                                           // cancels and joins every run, ends every subscription, then rejects new operations
}

public class RunHandle internal constructor(...) {
  public val runId: String?            // null until the core assigned it (available after the first event)
  public suspend fun await(): RunOutcome
  public fun cancel()                   // idempotent; before start → outcome CANCELLED; after completion → no effect
}
```

`SessionHandle` is created by `Pizco.createSession(id: String?, config: SessionConfig, adapter: ModelAdapterHandle, tools: ToolRegistryHandle, policy: PolicyHandle?, store: SessionStoreHandle?)`. A null store uses the in-memory store; a null policy allows everything.

Ownership: the facade owns a `SupervisorJob` + `Dispatchers.Default` scope per `SessionHandle`;
every run is a child job. The Swift caller owns the `SessionHandle` and must call `close()`.
`close()` runs under `NonCancellable`: it cancels children, joins them, completes every
subscription's `onCompleted`, closes nothing the caller owns (adapters and stores are the caller's,
see below), and afterwards `startRun`/`open`/`reconcile` return `CLOSED` outcomes without touching
the core session. Concurrency rule (AGENTS.md): state guarded by a coroutine `Mutex` around the
whole transaction where it has no natural owner; no JVM locks; no stacked mechanisms.

### 2.2 Outcomes (one final class per core return type)

- `OpenOutcome(kind, snapshot: SessionSnapshot?, error: StoreError?)`.
- `RunOutcome(kind: RunOutcomeKind, runId: String, text: String?, question: String?, pendingConfirmation: PendingConfirmation?, exhaustedLimit: String?, failure: RunFailure?, recovery: RecoveryRequest?, usage: BudgetUsage?)` with `RunOutcomeKind { COMPLETED, AWAITING_INPUT, AWAITING_CONFIRMATION, EXHAUSTED, FAILED, RECOVERY_REQUIRED, BUSY, CANCELLED, CLOSED }`. Exactly the field(s) for the kind are non-null; the mapping table is in ADR 0008 and asserted by a Kotlin test over every `RunResult` subclass.
- `PendingConfirmation(actionId, actionKey, toolName, toolVersion, argumentsJson, prompt, expiresAtEpochMillis?)`; `RecoveryRequest(actionId, actionKey, toolName, toolVersion, argumentsJson, idempotencyKey, startedAtEpochMillis)` — every identifier `recover`/`reconcile` need, so a host can resolve after recreation.
- `ConfirmationDecision(kind: APPROVE | REJECT, actionKey: String, reason: String?)`; `RecoveryResolution(kind: SUCCEEDED | DID_NOT_HAPPEN | ABORT, outputJson: String?, message: String?)`; `reconcile` rejects `ABORT` with a `ReconcileOutcome` of kind `INVALID_ARGUMENT` (the facade validates before calling core, whose `require` would otherwise surface as an exception).
- `RunFailure(code: String, message: String)` carrying the core `FailureCodes` strings unchanged; `BudgetUsage` and `SessionSnapshot` are final classes with the core fields (revision, transcript size, pending confirmation, unresolved actions, last run summary) and the raw `stateJson` for hosts that want everything.
- `StoreError(kind: CONFLICT | INCOMPATIBLE_FORMAT | IO, message, currentRevision: Long?)`.

`CANCELLED` is a facade outcome: when `cancel()` wins, `await()` returns `RunOutcome(CANCELLED)`
and never throws. Swift callers receive an outcome, not `CancellationError`, because cancellation
crossing the bridge as an exception is exactly the case Kotlin/Native interop documents as
error-prone. Cancel-before-start yields `CANCELLED` without invoking core. A completion that races
`cancel()` keeps the completed outcome (the core run finished; the facade reports what happened).

### 2.3 Events, ordering and subscriptions

```kotlin
public interface EventSink { public fun onEvent(event: Event) }   // non-suspending; called on the facade's dispatcher, never on the caller's thread
public class Event(kind: EventKind, runId: String, text: String?, toolName: String?, actionId: String?, actionKey: String?, argumentsJson: String?, reason: String?, resultJson: String?, outcome: RunOutcome?)
public enum class EventKind { RUN_STARTED, TURN_STARTED, TEXT_DELTA, ASSISTANT_MESSAGE, REPAIR_REQUESTED, ACTION_REJECTED, ACTION_VALIDATED, CONFIRMATION_REQUIRED, ACTION_STARTED, ACTION_DEDUPLICATED, ACTION_COMPLETED, RUN_FINISHED }
public interface SnapshotObserver { public fun onSnapshot(snapshot: SessionSnapshot?); public fun onCompleted() }
public class Subscription { public fun cancel() }
```

- Events are delivered **in core order**, one at a time, from a per-run `Channel(UNLIMITED)` drained by
  a single consumer coroutine; the sink is never invoked concurrently for one run. `UNLIMITED` is
  bounded in practice by the run's budget (`maxTurns`, `maxToolCalls`, `maxToolResultBytes`): the
  facade documents that bound and a test asserts the queue size never exceeds
  `2 × maxTurns + 4 × maxToolCalls + 2` events for a scripted run. Nothing is dropped.
- `RUN_FINISHED` is always the last event, carries the `RunOutcome`, and is delivered **before**
  `await()` returns. After `cancel()`, the sink receives whatever core emitted up to the
  cancellation point, then `RUN_FINISHED(CANCELLED)`, then nothing; "no further events" is
  asserted after `await()` returned, not after `cancel()` was requested.
- Snapshot subscriptions are owned by the caller (`Subscription.cancel()`) and are also ended by
  `close()` with `onCompleted()`. Observers receive the current value on subscribe (conflated, like
  `StateFlow`), then every change, on the facade dispatcher.
- An exception thrown by a sink or observer is caught with Arrow `catch`; the callback is detached
  after its first throw, the run continues, and the `RunOutcome` carries
  `hostCallbackFailure: String?` naming the exception. A host callback never fails a run. (Ruling
  to record.)

### 2.4 Tools authored in Swift

```kotlin
public class ToolDefinition(name: String, version: Int, description: String, kind: ToolKind, inputSchemaJson: String)
public interface ToolHandler {
  public fun validate(inputJson: String): ValidationOutcome           // business validation; VALID or INVALID(message)
  public fun operationKey(inputJson: String): String?                 // null → canonical arguments JSON, as in core
  public suspend fun execute(inputJson: String, context: ToolContext): ToolResult
}
public class ToolContext(sessionId, runId, actionId, idempotencyKey, remainingTurns, remainingToolCalls, remainingWallMillis)
public class ToolResult(kind: SUCCESS | FAILURE | UNCERTAIN, outputJson: String?, code: String?, message: String?, retry: RetryHint?)
public class ToolRegistryHandle { companion fun build(definitions: List<Pair<ToolDefinition, ToolHandler>>): RegistrationOutcome }  // RegistrationOutcome: registry or a list of RegistrationError(name, message)
```

- The adapter implements core `Tool<JsonElement, JsonElement>`: `validate` runs schema validation
  (core) then `ToolHandler.validate` (business), `operationKey` delegates, and `execute` decodes the
  input to canonical JSON text, calls the handler, and maps the result to the core return or
  `raise(ToolFailure.Failure/Uncertain)`. The `idempotencyKey` in `ToolContext` is core's
  (`"$name@$version:$key"`), unchanged.
- **Schema subset.** `inputSchemaJson` is JSON Schema draft-2020-12 restricted to what core's
  `Schema` models: `type` in `object|string|number|integer|boolean|array`, `properties`,
  `required`, `additionalProperties: false` (implied), `description`, `enum` (strings),
  `minimum`/`maximum` (inclusive), `minLength`/`maxLength`, `items`, `minItems`/`maxItems`,
  nullability via `type: [T, "null"]`. Anything else (`$ref`, `oneOf`, `anyOf`, `allOf`,
  `pattern`, `format`, `const`, nested `additionalProperties` schemas) is rejected at registration
  with `RegistrationError` naming the path. A reserved tool name (`ask_user`) is rejected at
  registration too.
- Cancellation in both directions: if the core run is cancelled while a Swift `execute` is
  suspended, the Kotlin `suspend execute` is cancelled, which the Swift bridge turns into
  cancellation of the Swift `Task` running the handler (the Swift package wraps the handler in a
  `Task` and cancels it from the Kotlin `invokeOnCancellation`, since imported async functions do
  not provide that bridge on their own). A handler that ignores cancellation is abandoned by the
  facade after `wallDeadline` and the run ends `CANCELLED`; the abandonment is recorded in the
  outcome (`abandonedHandlers: Int`).

### 2.5 Store authored in Swift

```kotlin
public interface SessionStoreHandler {
  public suspend fun load(sessionId: String): LoadOutcome          // kind: FOUND(revision, stateJson) | MISSING | INCOMPATIBLE_FORMAT(found, expected) | IO(message)
  public suspend fun compareAndSet(sessionId: String, expectedRevision: Long?, stateJson: String): CasOutcome   // kind: STORED(newRevision) | CONFLICT(currentRevision?, currentStateJson?) | INCOMPATIBLE_FORMAT | IO
}
```

- `expectedRevision == null` means create-if-absent (core semantics). The handler returns the
  **new** revision; the facade checks it equals `expected + 1` (or `1` for create) and maps any
  other value to `STORE_ERROR` with a message, so a store cannot silently reorder revisions.
- Atomicity is the handler's obligation and is stated in its KDoc and the Swift protocol doc: the
  compare and the write must be one atomic step against the storage medium (file rename, SQLite
  transaction). The Swift test store implements it with a temp file + atomic rename and a
  per-session lock held across the compare and write; an actor alone is not enough because the
  method suspends between them, and the test asserts a conflict under two concurrent CAS calls.
- `stateJson` is the same serialised `SessionState` the in-memory store produces (`PizcoJson`), with
  the format version inside it; the facade owns encode/decode and the handler stores bytes.

### 2.6 Policy authored in Swift

```kotlin
public interface PolicyHandler {
  public fun allowedTools(sessionId: String, runId: String, turn: Int, registered: List<String>): List<String>
  public suspend fun decide(action: ActionToDecide, sessionId: String, runId: String, turn: Int): PolicyOutcome   // ALLOW | DENY(reason) | REQUIRE_CONFIRMATION(prompt, ttlMillis?)
}
public class ActionToDecide(toolName, toolVersion, kind: ToolKind, argumentsJson, operationKey: String?)
```

A null policy is `AllowAllPolicy`. With this and `ConfirmationDecision`, hosts control approvals end
to end: require, receive `AWAITING_CONFIRMATION` with the `actionKey`, resume with approve/reject.

### 2.7 Adapters

- `ModelAdapterHandle` is an opaque final class with `close()`. Production factory:
  `Pizco.httpAdapter(baseUrl, model, apiKey?, temperature?, seed?)` builds the HTTP adapter on the
  Ktor Darwin engine; the caller owns and closes it (separately from sessions; a session must be
  closed before its adapter). The key only ever goes into the request header, per R-59.
- `pizco-interop-apple-testing` exposes `ScriptedAdapters.fromJson(stepsJson)` — the scripted step
  script as JSON (`respond` with text and/or tool calls, `fail` with code, `malformed`) — so
  consumer tests are deterministic without importing `pizco-testing` types. It ships in a second,
  test-only XCFramework `PizcoTesting`.

## 3. Swift package

- `PizcoSwift` re-exports the facade under short names and adds: `enum RunOutcome` with associated
  values built by exhaustive mapping over `RunOutcomeKind` (a `switch` with no `default`, so a new
  kind breaks the package build, which is intended); `enum Event`; `enum ToolResult`; `enum
  StoreError`; `struct SessionSnapshot`.
- Streams: `Session.run(_ text:) -> RunStream` where `RunStream: AsyncSequence` of `Event`,
  produced from `AsyncThrowingStream(bufferingPolicy: .unbounded)` fed by the Kotlin sink on the
  facade dispatcher, terminated by `RUN_FINISHED`; the `RunOutcome` is available as
  `try await stream.outcome`. Cancelling the consuming `Task` calls `RunHandle.cancel()` via
  `onTermination`. `Session.snapshots: AsyncStream<SessionSnapshot?>`, same pattern, with
  `Subscription.cancel()` on termination. Unbounded is justified by the bound in §2.3, and stated.
- Concurrency: `Session` is an `actor`. Kotlin callbacks arrive on the facade dispatcher and hop
  onto the actor through the stream continuations (continuations are `Sendable`); no facade class
  is marked `@unchecked Sendable`. The Kotlin handle is held by the actor and never escapes.
  Reentrancy: the actor issues no awaits while holding stream state; every `await` happens outside
  `actor`-isolated mutation (the mutations are enqueues into continuations). The package builds
  with `-strict-concurrency=complete` and `SWIFT_STRICT_CONCURRENCY = complete` in the test
  scheme; warnings are errors in CI.
- Protocols: `PizcoTool { func validate(_ input: JSONValue) -> ValidationResult; func operationKey(_ input: JSONValue) -> String?; func execute(_ input: JSONValue, context: ToolContext) async throws -> JSONValue }` with `Sendable` requirements; `PizcoSessionStore { func load(_ id:) async throws -> LoadResult; func compareAndSet(...) async throws -> CasResult }`; `PizcoPolicy`. Adapters to the Kotlin interfaces are `final class` conformers held privately by the actor. A Swift handler that throws `CancellationError` maps to `UNCERTAIN` for writes and `FAILURE(host_error)` for reads, per the core rule that a write with unknown outcome is uncertain.

## 4. Consumer subset (Swift tests)

Deterministic, scripted adapter, run on macOS and iOS Simulator. Each test asserts domain effects
through the store (state JSON) and tool invocation records, not only outcome text:

1. Swift tool round trip: a scripted `call` to `swift_echo`, the handler records its input and the
   `idempotencyKey`, the outcome is `COMPLETED`, the store state holds one completed action.
2. Business validation: handler returns `INVALID`, core emits `ACTION_REJECTED`, the scripted
   repair turn succeeds, exactly one execution.
3. Operation-key deduplication: two calls with different argument order but equal `operationKey`
   execute once; the second emits `ACTION_DEDUPLICATED`.
4. Streamed deltas in order; `RUN_FINISHED` last; the outcome equals the stream's outcome.
5. Cancellation from Swift: a handler that suspends on a continuation; `Task.cancel()` on the
   consumer; the handler observes `Task.isCancelled`; `await()` gives `CANCELLED`; no event after.
6. Cancellation from Kotlin: `RunHandle.cancel()` called from a second task while a Swift handler
   is suspended; same assertions.
7. Cancel-before-start returns `CANCELLED` without adapter calls (scripted adapter records none).
8. Confirmation: policy requires confirmation; `AWAITING_CONFIRMATION` carries the `actionKey`;
   reject → the run ends with no execution and the transcript records the rejection; approve → executes.
9. Uncertain write and recovery: handler returns `UNCERTAIN`; outcome `RECOVERY_REQUIRED` with
   identifiers; `recover(SUCCEEDED, output)` completes; `reconcile(DID_NOT_HAPPEN)` after
   recreation clears the barrier; `ABORT` via `reconcile` is `INVALID_ARGUMENT`.
10. Store failures: a store returning `CONFLICT` on the second CAS makes `open`/run report
    `STORE_CONFLICT`; `IO` propagates as `STORE_IO`; `INCOMPATIBLE_FORMAT` as such; a CAS returning
    a wrong revision is reported as `STORE_ERROR`.
11. Session recreation: run, drop the `Session`, create a new `Session` with the same id and the
    same file store, `open()` returns the persisted revision, the next run continues the
    transcript and the revision chain is contiguous. Labelled "session recreation".
12. Reserved name `ask_user` and an unsupported schema construct are rejected at registration.
13. `close()` during a run: the run ends `CANCELLED`, snapshots complete, a later `startRun` is
    `CLOSED`.
14. Header check (Gradle, not Swift): no leaked core/Arrow/coroutines symbols.

Live subset (env-gated, macOS and iOS Simulator, reported skipped without `PIZCO_HTTP_*`): the Swift
tool round trip with a prompt that asks the model to call `swift_echo`, streamed deltas observed,
cancellation of a real run, and session recreation. Assertions are compatibility assertions
(a tool call happened; deltas arrived; cancellation ended the run; the store revision advanced),
never a reproduction of a scripted sequence. Evidence is labelled "iOS Simulator" or "macOS";
never "device".

## 5. Build, CI and distribution

- `./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple-testing:assemblePizcoTestingReleaseXCFramework` then `swift/PizcoSwift/build.sh`, which runs
  `xcodebuild test -scheme PizcoSwift -destination 'platform=macOS'` and
  `-destination 'platform=iOS Simulator,name=<first available iPhone>'`. `Package.swift` points at
  `../../pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework` by path; the script
  verifies the package resolved that artifact (checks the linked framework's path in the build log)
  so a stale or system copy cannot masquerade as the built one.
- CI: after the existing native steps, run the two Gradle tasks, `headerCheck`, and `build.sh`.
  The self-hosted runner has Xcode 26.4; the recorded toolchain (Xcode, Swift, simulator runtime)
  is printed by `build.sh` and committed in ADR 0008 from the maintainer's run.
- `release.sh` zips `Pizco.xcframework`, prints `swift package compute-checksum`, and writes a
  `Package.swift` template with `url` + `checksum` for a GitHub release. Publishing is a maintainer
  action; nothing in this milestone uploads.
- The 2.1 spike stays as it is (observation record); its CI step remains.

## 6. Documentation and rulings

- ADR 0008 "Swift facade and Apple packaging": the research table (observations), the binding
  export rules (§1), the contract equivalence table (core construct → facade construct →
  consumer test number), the cancellation and ownership model, the event delivery guarantees, the
  schema subset, the store atomicity obligation, the "session recreation, not process death" label,
  the toolchain and deployment targets actually tested, and the Swift Export migration note.
- Rulings: the next free number after checking `docs/decisions/rulings.md` at implementation time
  (R-79 is the last at spec time), one row per decision above that is not derivable from code.
- README: Swift consumption section with the exact commands run. Roadmap: 3.1 row, 3.2 and 3.3
  rows split out. ADR 0006's per-target evidence table gains the Apple rows this milestone earns.

## 7. Tests (Kotlin side, `pizco-interop-apple` appleTest)

- `RunOutcomeMappingTest`: every `RunResult` subclass maps to exactly one kind with the right
  non-null fields (exhaustive `when`).
- `ToolAdapterTest`: schema then business validation order; `operationKey` delegation; result
  mapping incl. `UNCERTAIN → ToolFailure.Uncertain`; cancellation of a suspended handler cancels the
  handler's continuation; abandonment after the deadline.
- `StoreAdapterTest`: create-if-absent, returned revision check, each failure kind, concurrent CAS
  conflict against a test handler.
- `EventDeliveryTest`: order, single consumer, `RUN_FINISHED` last and before `await`, detach of a
  throwing sink, queue bound.
- `SessionHandleLifecycleTest`: `close()` cancels/joins, subscriptions complete, operations after
  close are `CLOSED`, cancel-before-start, completion race keeps the completed outcome.
- `SchemaSubsetTest`: accepted subset round-trips to core `Schema`; each rejected construct names
  its path.
- `HeaderCheckTest` (JVM task): parses the header; fails on leaked symbols and on unlisted exports.

## Acceptance criteria

- Framework header contains only allow-listed facade symbols; no core, Arrow, coroutines or
  serialization types.
- Every core semantic in §2 has a facade equivalent covered by a Kotlin test and a Swift consumer
  test; the consumer subset (14 items) passes on macOS and on an iOS Simulator from the built
  release XCFramework through SwiftPM, under strict concurrency.
- Cancellation is proven in both directions with a suspended Swift handler; `CANCELLED` is an
  outcome; no event after `await()` returned.
- The live subset ran on at least one Apple target against a local server (maintainer), labelled by
  target; skipped is reported as skipped.
- `pizco-core`, `pizco-testing`, `pizco-model-http` unchanged except where a defect is found (then a
  ruling); scripted inference is not part of the `Pizco` framework.

## Out of scope

SwiftUI example app; Android (3.2); embedded inference and physical devices (3.3); process-death
recovery; x86_64; SKIE; Swift Export (migration path recorded); CocoaPods; publishing a release;
Combine.
