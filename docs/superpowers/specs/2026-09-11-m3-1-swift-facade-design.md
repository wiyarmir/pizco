# Milestone 3.1 — Swift facade and Apple packaging

Status: draft for design review (revision 4, after the third PR #8 review) · 2026-09-11 · branch
`m3-1-swift-facade` · PR #8

## Goal

Let a Swift application use Pizco through a packaged artifact: create a session, supply a
Swift-authored tool, store, policy and, when it wants, model adapter; receive streamed events;
cancel a run; control approvals; recreate the session and continue. Prove it with a Swift test
suite that consumes the built release XCFramework through Swift Package Manager on macOS and on an
iOS Simulator, with a scripted adapter in CI and the HTTP adapter over Ktor Darwin when a local
server is configured.

Milestone 3 is split (decision 2026-09-11): 3.1 is this spec; 3.2 is the Android consumer; 3.3 is
embedded inference on named devices, which is also where process-death recovery evidence lives.

## Exit evidence (roadmap)

Packaged-artifact Swift consumer passes the consumer subset on macOS and iOS Simulator; the
facade's export boundary is checked by a generated-header test; the live subset ran against a
local server on at least one Apple target and is labelled as simulator or macOS evidence, never
device evidence.

## Decisions taken with the maintainer (2026-09-11)

- Facade approach: a Kotlin interop module presenting export-safe shapes over the classic
  Objective-C export, plus a thin Swift package on top. Not SKIE, not Swift Export, no change to
  `pizco-core` for export reasons. Shapes are chosen so that Swift Export would export them
  cleanly, making a later switch a packaging change rather than an API change.
- Consumer subset runs against a scripted adapter in CI and against the HTTP adapter when
  `PIZCO_HTTP_*` is set; skipped otherwise, never passed.
- Consumer form: a SwiftPM package with a test target, no UI.
- Restart in 3.1 means **session recreation** over a Swift-implemented store; process death is 3.3.
- Targets `iosArm64`, `iosSimulatorArm64`, `macosArm64`; deployment targets iOS 17 and macOS 14; no
  x86_64.
- First review adjustments: core types never enter facade signatures (private delegates,
  `implementation` dependencies, generated-header check); `@HiddenFromObjC` only for deliberate
  Kotlin-only entry points; scripted inference outside the production API; explicit equivalents for
  business validation, operation keys, the idempotency key, a declared schema subset, the store
  failure taxonomy with create-if-absent and returned revision, policy configuration, per-operation
  outcomes with recovery identifiers; `startRun → handle → await/cancel` as the single primitive;
  facade-owned scope, caller-owned facade; cancellation tested in both directions; event ordering,
  buffering, termination and subscription ownership specified; consumer evidence extended;
  findings recorded as observations, only facade constraints binding.
- Second review adjustments: end-to-end backpressure instead of a formula bound
  (§2.3); classic export imports Kotlin enums as classes, so Swift conversion has an explicit
  unknown path plus a parity test (§3); the scripted adapter for consumer tests is pure Swift over
  an exported host-adapter interface, so there is one production artifact and no second framework
  (§1, §2.7); an explicit start/completion/cancel-token handshake for every host call, applied to
  tools, store and policy, with cancellation preserved through the bridge and late completions
  tested (§2.4–2.6); `OPEN → CLOSING → CLOSED` admission with `open` and `reconcile` owned by the
  session scope (§2.1); `ToolBinding` instead of a generic `Pair` (§2.4); adapter-owned reserved
  names separated from registry validation (§2.4, §2.7); the schema subset uses core's exact
  nullable form (§2.4); outcomes for runs that never reached core carry no run id (§2.2).
- Third review adjustments: non-suspending `start*`/`open` launch a handle-owned coroutine that
  performs admission under the mutex, so no blocking bridge exists and handles waiting for
  admission are cancellable (§2.1); the terminal outcome lives in a deferred apart from the event
  buffer and `RUN_FINISHED` is synthesised on drain, so a full buffer never blocks completion or
  cancellation (§2.3); the host model emitter is an acknowledged protocol so a Swift producer is
  slowed by the run's demand (§2.7); facade-owned `@Serializable` request/response DTOs because
  core's `ModelRequest`/`GenerationLimits` are not serializable (§2.7); the custom pull
  `AsyncSequence` handles cancellation in `next()` and exposes explicit release (§3); recovery
  after recreation is `open() → OPENED` with an unresolved-action snapshot, then a refused
  `FAILED(invalid_resume)` on the next run until `reconcile` (§4 item 8, R-87).
- Fourth review adjustments: the emitter keeps the pending *(event, ack)* pair and acknowledges
  only after a suspending `send` returned, with one in-flight sender per generation (§2.7);
  handles cancelled before their body ran complete through a job completion handler registered
  outside the body (§2.1); `ModelResponse` is serializable, only the request side needs facade
  DTOs (§2.7).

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
- Classic export type-check on the 2.1 spike framework (`swiftc -typecheck`, macOS 14 target,
  `-strict-concurrency=complete`, zero diagnostics): a Swift `final class … : NSObject, EventSink`
  implementing `func emit(event:) async throws` and a class implementing `IdGenerator` both
  conform and can be passed where Kotlin expects the interface. Swift can implement exported
  Kotlin interfaces whose methods are non-generic; the 2.1 `Tool` failure was generics and the
  context parameter, not conformance.
- Classic export imports a Kotlin `enum class` as an Objective-C class with static instances; a
  Swift `switch` over it needs a `default`
  (kotlinlang.org/docs/native-objc-interop.html#enums). The 2.1 header confirms it
  (`PizcoProbeToolKind *kind`).
- SKIE 0.10.14 supports Kotlin 2.0–2.4.10 (Apache-2) and generates enums and `AsyncSequence`, but
  is a compiler plugin tied to Kotlin releases, has no `Sendable` story, and does not address
  generic interface members or context parameters — the two constructs that block a
  Swift-authored tool.
- JetBrains interop guidance: generics only on classes, prefer final classes, `@ObjCName` and
  `@HiddenFromObjC` for surface control; Swift-implementable extension points converge on
  non-generic protocols with boxed or string payloads.
- Distribution: release-only static XCFramework through a SwiftPM `binaryTarget`; debug
  Kotlin/Native binaries can fail to load on newer SDKs (seen in the 2.1 spike); CocoaPods trunk
  goes read-only on 2026-12-02; Kotlin 2.4.20 generates `Package.swift` from
  `assembleSharedXCFramework` (not used; we stay on 2.4.10).
- Swift 6 strict concurrency: exported Kotlin classes are not `Sendable`; the recommended consumer
  shape is one actor owning SDK access with continuations and streams at the boundary.
- Core facts the contracts mirror: `Schema.Nullable` renders as `{"anyOf":[inner,{"type":"null"}]}`;
  a `CancellationException` inside a write tool's `execute` leaves the action
  `Uncertain("cancelled during execution")` (TurnEngine), which is the unresolved-write barrier;
  `EventSink.emit` is `suspend`, so a slow sink already applies backpressure to the run; the
  `ask_user` reservation is owned by the HTTP adapter (`OpenAiChatConfig`), not by core.

## 1. Modules and boundary

```
pizco-interop-apple/            Kotlin, explicitApi, targets iosArm64 iosSimulatorArm64 macosArm64
  src/appleMain/kotlin/es/wiyarmir/pizco/interop/apple/   the exported facade
  src/appleTest/kotlin/...                                 Kotlin-side tests (macosArm64Test, iosSimulatorArm64Test)
  exported-symbols.txt                                     allow-list for the generated-header check
swift/PizcoSwift/               SwiftPM package
  Package.swift                 binaryTarget "Pizco" (local path to the built XCFramework); library "PizcoSwift"; library "PizcoScripted" (test support, pure Swift); test target "PizcoSwiftTests"
  Sources/PizcoSwift/           idiomatic Swift API over the Pizco module
  Sources/PizcoScripted/        a scripted ModelAdapterHandler in Swift for deterministic consumer tests
  Tests/PizcoSwiftTests/        the consumer subset
  build.sh                      assembles the XCFramework and runs xcodebuild test on both destinations
  release.sh                    zips the release XCFramework and prints its checksum (maintainer publishes)
```

One Kotlin artifact. There is no test framework: consumer tests get determinism from
`PizcoScripted`, Swift code implementing the exported host-adapter interface (§2.7). `pizco-testing`
is not linked into anything Apple.

Binding boundary rules (checked, not aspirational):

- `pizco-interop-apple` depends on `pizco-core` and `pizco-model-http` with `implementation`, never
  `api`; the framework exports only `pizco-interop-apple`.
- No public declaration mentions a `pizco-core`, `pizco-model-http`, Arrow, kotlinx-coroutines or
  kotlinx-serialization type in its signature, and no exported signature uses a generic type
  (`Pair`, `List<T>` of non-facade `T`, `Map`). Wrapping is by private delegates.
  `@HiddenFromObjC` marks only deliberate Kotlin-only conveniences, each documented.
- **Generated-header check.** Gradle task `:pizco-interop-apple:headerCheck` (depends on the macOS
  framework link) parses `Pizco.framework/Headers/Pizco.h` and fails if the set of declared
  classes and protocols differs from `exported-symbols.txt`, or if any signature references an
  identifier outside that list plus Foundation/ObjC primitives (`NSString`, `NSArray<Pizco…>`,
  `BOOL`, `int32_t`, `int64_t`, `double`, `id<Pizco…>`). The allow-list is reviewed like an API
  dump.
- Static release framework, `baseName = "Pizco"`, `binaryOption("bundleId")`, deployment targets
  iOS 17.0 and macOS 14.0.

## 2. Interop contracts (Kotlin side, exported)

Naming: Kotlin classes are unprefixed inside `es.wiyarmir.pizco.interop.apple` (`SessionHandle`,
`RunHandle`, …); the framework prefix makes them `PizcoSessionHandle` in Swift; the Swift package
re-exports them under short names. Shapes: final classes; no generics, value classes, default
arguments, context parameters, `Flow` or `Either` in signatures; enums are Kotlin `enum class`
(imported as classes, see §3); ids are `String`; optionals are nullable properties; every host
interface method that may suspend uses the host-call handshake (§2.4).

### 2.1 Session lifecycle and admission

```kotlin
public class SessionConfig(instructions: String, budgets: Budgets, deduplicateWrites: Boolean, maxTranscriptMessages: Int)

public class SessionHandle internal constructor(...) {
  public val id: String
  public fun open(): OperationHandle<OpenOutcome>             // see below: not generic in the export; concretely `OpenHandle`
  public fun startRun(text: String, sink: EventSink?): RunHandle
  public fun startResume(decision: ConfirmationDecision, sink: EventSink?): RunHandle
  public fun startRecover(actionKey: String, resolution: RecoveryResolution, sink: EventSink?): RunHandle
  public fun startReconcile(actionKey: String, resolution: RecoveryResolution): ReconcileHandle
  public fun observeSnapshots(observer: SnapshotObserver): Subscription
  public fun currentSnapshot(): SessionSnapshot?
  public suspend fun close()
}
```

Every operation returns a handle (`OpenHandle`, `RunHandle`, `ReconcileHandle`: three final
classes, each with `suspend fun await(): <Outcome>` and `fun cancel()`), so every potentially long
call, including `open` and `reconcile` (they call the store, which may be Swift), is cancellable
and owned by the session scope. `Pizco.createSession(id: String?, config: SessionConfig, adapter:
ModelAdapterHandle, tools: ToolRegistryHandle, policy: PolicyHandler?, store: SessionStoreHandler?):
CreateOutcome` validates reserved names (§2.7) and returns the handle or a `CreateError`.

Admission: the handle has a state `OPEN → CLOSING → CLOSED`, guarded by one coroutine `Mutex`
(AGENTS.md: one mechanism per protected state; no JVM locks, no `runBlocking`). `start*` and `open`
are non-suspending, so they never acquire the mutex themselves: each creates its handle and
`launch`es the handle's own coroutine into the session scope, and **that coroutine** performs
admission — `mutex.withLock { if (state != OPEN) CLOSED else admitted }` — then, admitted, does the
work outside the lock. The handle's outcome is a `CompletableDeferred`:

- admission observed `CLOSING`/`CLOSED` → the deferred completes `CLOSED`, nothing touches core or
  the store;
- the coroutine was cancelled while still waiting for the mutex (by `close()` or by the handle's
  own `cancel()`) → `CLOSED` when `close()` cancelled it, `CANCELLED` with `runId == null` when the
  caller did; the two are distinguished by the cancellation cause the facade attaches;
- cancelling the session job's children does not cancel the scope or future launches: a launch
  after step 1 of `close()` runs, reads `CLOSING` under the mutex, and reports `CLOSED`; that is
  the admission check doing its job, not the scope;
- a handle cancelled before its coroutine body ever ran (`cancel()` right after `startRun`) is
  completed `CANCELLED` by a completion handler registered on the job **outside** the body
  (`job.invokeOnCompletion`), so the outcome is published even though no body code executed;
  the cancel-before-start test (§4 item 7) asserts this path;
- `observeSnapshots` is admitted the same way (R-112): the subscription's coroutine takes the
  mutex, a subscription that finds the session past `OPEN` collects nothing, and
  `SnapshotObserver.onCompleted()` comes from a completion handler registered outside the body, so
  it fires exactly once whether the body ran or not.

`close()`:

1. under the mutex, switch to `CLOSING`;
2. outside the mutex, under `NonCancellable`: cancel every child of the session job (runs, opens,
   reconciles, including ones still waiting for admission) and join them; end every subscription
   with `onCompleted()`;
3. under the mutex, switch to `CLOSED`.

A `startRun` racing `close()` therefore either wins admission before step 1 and is cancelled and
joined in step 2, or loses and reports `CLOSED`; no child can be admitted after step 1 because
admission needs the mutex and reads `CLOSING`. The guard is never held while joining or while
running any host call. Test: the admission/close race with a deliberately contended guard (a test
hook holds the mutex while `startRun` and `close()` are issued, then releases it, for both
orders) plus 100 uncontended iterations. Adapters and stores are caller-owned and closed by the
caller after `close()` returns; a session never closes them.

Ownership: the facade owns a `SupervisorJob` + `Dispatchers.Default` scope per `SessionHandle`;
runs, opens and reconciles are child jobs; the Swift caller owns the `SessionHandle`.

### 2.2 Outcomes (one final class per core return type)

- `OpenOutcome(kind: OPENED | STORE_CONFLICT | STORE_INCOMPATIBLE_FORMAT | STORE_IO | STORE_ERROR | CANCELLED | CLOSED, snapshot?, error: StoreError?, lateCompletions: Int)`.
- `RunOutcome(kind: RunOutcomeKind, runId: String?, text?, question?, pendingConfirmation: PendingConfirmation?, exhaustedLimit: String?, failure: RunFailure?, recovery: RecoveryRequest?, usage: BudgetUsage?, hostCallbackFailure: String?, sinkDetached: String?, lateCompletions: Int)` with
  `RunOutcomeKind { COMPLETED, AWAITING_INPUT, AWAITING_CONFIRMATION, EXHAUSTED, FAILED, RECOVERY_REQUIRED, BUSY, CANCELLED, CLOSED }`. `runId` is null exactly when core never assigned one — `CANCELLED` or `CLOSED` **before start**; a run cancelled or closed mid-flight carries the id core assigned it, which the facade learned from the run's first event (R-95). No id is fabricated. Exactly the fields for the kind are non-null; the mapping table is in ADR 0008 and asserted by a Kotlin test over every `RunResult` subclass.
- `ReconcileOutcome(kind: RECONCILED | NOT_FOUND | NOT_UNRESOLVED | BUSY | STORE_CONFLICT | STORE_INCOMPATIBLE_FORMAT | STORE_IO | STORE_ERROR | INVALID_ARGUMENT | CANCELLED | CLOSED, snapshot?, error?, message?, lateCompletions: Int)`; `ABORT` is `INVALID_ARGUMENT` (validated before core's `require`).
- `lateCompletions` is **per operation**, on all three outcomes: one `LateCompletionCounter` is installed for the operation that is running and every bridge (tools, store, policy, host adapter) increments through it (R-86, R-91).
- `CreateOutcome(handle: SessionHandle?, error: CreateError?)` with `CreateError(kind: RESERVED_TOOL_NAME | INVALID_CONFIG, message, toolName: String?)`: everything core would `require` — the reserved-name collision and every invalid `SessionConfig` value — is checked in `createSession` before core is built, so no Kotlin exception can cross into Swift.
- `PendingConfirmation(actionId, actionKey, toolName, toolVersion, argumentsJson, prompt, createdAtEpochMillis, expiresAtEpochMillis?)`; `RecoveryRequest(actionId, actionKey, toolName, toolVersion, argumentsJson, idempotencyKey)` — everything `recover`/`reconcile` need after recreation. No start time: core records none for an action (R-83).
- `ConfirmationDecision(kind: APPROVE | REJECT, actionKey, reason?)`; `RecoveryResolution(kind: SUCCEEDED | DID_NOT_HAPPEN | ABORT, outputJson?, message?)`.
- `RunFailure(code, message)` with core `FailureCodes` unchanged; `BudgetUsage`; `SessionSnapshot` (revision, transcript size, pending confirmation, unresolved actions — the active run's barriers as well as the historical ones, each flagged `reconcileAddressable` — last run summary, raw `stateJson`); `StoreError(kind: CONFLICT | INCOMPATIBLE_FORMAT | IO | REVISION_MISMATCH, message, currentRevision: Long?)`.

`CANCELLED` is an outcome, never an exception across the bridge. Cancel-before-start yields
`CANCELLED` with `runId == null` and no core call. A completion racing `cancel()` keeps the
completed outcome.

### 2.3 Events: ordering, backpressure, termination, ownership

```kotlin
public interface EventSink { public fun onEvent(event: Event) }       // push form, see below
public class RunHandle { public val runId: String?; public suspend fun await(): RunOutcome; public fun cancel(); public suspend fun nextEvent(): Event?; public fun releaseEvents() }  // pull form
public class Event(kind: EventKind, runId: String?, text?, toolName?, actionId?, actionKey?, argumentsJson?, reason?, resultJson?, outcome: RunOutcome?)   // runId null only on a synthesised RUN_FINISHED whose outcome carries none
public enum class EventKind { RUN_STARTED, TURN_STARTED, TEXT_DELTA, ASSISTANT_MESSAGE, REPAIR_REQUESTED, ACTION_REJECTED, ACTION_VALIDATED, CONFIRMATION_REQUIRED, ACTION_STARTED, ACTION_DEDUPLICATED, ACTION_COMPLETED, RUN_FINISHED }
public interface SnapshotObserver { public fun onSnapshot(snapshot: SessionSnapshot?); public fun onCompleted() }
public class Subscription { public fun cancel() }
```

End-to-end contract, one mechanism, no unbounded queue anywhere:

- Core emits through a `suspend` `EventSink.emit`; the facade's sink sends into a **bounded**
  `Channel(capacity = 64)` per run. When the channel is full the core producer suspends, so
  backpressure reaches the model turn itself (a fast delta producer slows down; nothing is
  buffered beyond 64 events).
- Delivery is **pull**: the Swift consumer's `AsyncSequence` iterator calls `nextEvent()`, which
  receives from the channel. There is no push queue on the Swift side and no `AsyncStream` buffer:
  demand comes from the consumer. The exported push form `EventSink.onEvent` exists only for
  hosts that want callbacks; it is fed by the same drain coroutine, one event at a time, awaiting
  the callback's return, so a slow callback also applies backpressure. After the run ends, a push
  sink is given a fixed drain budget of 2 s for the events still buffered — fixed, not a slice of
  the wall deadline, because a run that ended *at* its deadline has none of it left and a healthy
  sink would be cut off and blamed for a stall of zero milliseconds; on expiry the outcome carries
  `sinkDetached = "consumer stalled during drain for <ms> ms"` with the real elapsed time, and a
  sink already detached by a mid-run stall is not drained at all. A run is **either** pull
  (no sink) **or** push (a sink): on a push run the events go to the sink and `nextEvent()` returns
  only the synthesised `RUN_FINISHED`, then null (R-93).
- **Stalled consumer.** A producer blocked on `send` is bounded by the run's remaining wall
  deadline: `send` runs under `withTimeoutOrNull(remainingWall / 2)` — half, because core wraps the
  very same `emit` in `withTimeoutOrNull(remainingWall)` and turns *its* timeout into
  `Exhausted(WALL_DEADLINE)`; the facade has to win that race for the run to continue at all
  (R-92). On timeout the facade **detaches**
  the sink: the channel is closed with a `sinkDetached = "consumer stalled for <ms>"` note, later
  events are dropped, and the run continues to its natural end. The terminal outcome is never
  lost: `await()` returns it regardless of event consumption, and `RunOutcome.sinkDetached` says
  what happened. A high-delta producer (10,000 deltas) with a stalled consumer is a test.
- **Abandoning consumer.** If the Swift task consuming the stream is cancelled, its cancellation
  handler calls `RunHandle.releaseEvents()`; the channel is cancelled, events are dropped, a read
  parked in `nextEvent()` ends at once, the run itself is **not** cancelled (leaving the stream is
  not cancelling the run; `cancel()` is), and the outcome remains available from `await()`. A
  consumer that wants both leaves the stream after `cancel()`.
- **Terminal outcome is independent of the buffer.** The outcome lives in a
  `CompletableDeferred<RunOutcome>` owned by the handle, never in the channel. `await()` awaits the
  deferred. The run coroutine completes it in a completion handler that runs under
  `NonCancellable`, so cancellation publishes the terminal outcome from the handle's context, not
  from the cancelled producer. The channel is then closed. `RUN_FINISHED` is **synthesised** by
  `nextEvent()`: once the channel reports closed and the deferred is complete, `nextEvent()`
  returns one `RUN_FINISHED(outcome)` and thereafter null. A full 64-slot buffer with nobody
  calling `nextEvent()` therefore never blocks completion or cancellation (tested for both).
- **Ordering and termination.** Events are delivered in core order by a single drain per run;
  buffered events remain readable after `await()` returned, followed by the synthesised
  `RUN_FINISHED`, then null. What "no further events" means: after `await()` returns, no new core
  event is enqueued; the consumer sees at most what was already buffered plus `RUN_FINISHED`.
  After `cancel()`, the consumer sees what core emitted up to the cancellation point, then
  `RUN_FINISHED(CANCELLED)`, then null. A **detached** stream keeps what it already buffered — the
  consumer that never came back may still read it after `await()` — and only later events are
  dropped; a **released** stream drops its buffer, because releasing is the consumer saying it does
  not want them. A detached stream still yields `RUN_FINISHED` once the outcome is known, then
  null. A **released** stream ends the read that is parked in `nextEvent()` when the release lands:
  that read yields `RUN_FINISHED` only if the outcome was already known at release, and otherwise
  returns null immediately rather than waiting for a run the consumer has walked away from. A later
  call, once the outcome is known, still yields the terminal event once. `await()` remains the way
  to obtain the outcome (R-111).
- **Throwing callbacks.** A push `EventSink.onEvent` or `SnapshotObserver` that throws is caught
  with Arrow `catch` and detached after the first throw; the run continues and
  `RunOutcome.hostCallbackFailure` names the exception. A host callback never fails a run.
- **Subscriptions.** Snapshot observers receive the current value on subscribe, then every change,
  one at a time: each subscription collects core's `StateFlow` directly (conflated by nature, so a
  slow observer sees the latest state and never a backlog) rather than through a `Channel.CONFLATED`
  of its own, which would be a second conflation over the first. Owned by the caller
  (`Subscription.cancel()`) and ended by `close()` with `onCompleted()`. A subscription is
  **admitted exactly as an operation is**: its coroutine takes the admission mutex, and one issued
  when the session is no longer `OPEN` collects nothing and is completed at once, so no collector
  outlives `close()`. `onCompleted()` is called from a completion handler registered on the job
  outside the body, so it runs exactly once whether the body ran or not (R-112).
  On the Swift side the `AsyncStream` carrying them buffers the **newest value only**
  (`.bufferingNewest(1)`): the Kotlin observer yields as soon as core's `StateFlow` emits, so
  upstream conflation says nothing about what a paused Swift consumer finds queued (R-113).

### 2.4 Host-call handshake, and tools authored in Swift

Every host interface method that may take time is expressed as **start / completion / cancel
token**, never as a bare `suspend` method the Swift side cannot cancel:

```kotlin
public interface HostCancelToken { public fun cancel() }
public interface ToolCompletion { public fun succeed(outputJson: String); public fun fail(code: String, message: String, retry: RetryHint); public fun uncertain(message: String); public fun cancelled() }
public interface ToolHandler {
  public fun validate(inputJson: String): ValidationOutcome                 // synchronous business validation
  public fun operationKey(inputJson: String): String?                       // null → canonical arguments JSON, as in core
  public fun start(inputJson: String, context: ToolContext, completion: ToolCompletion): HostCancelToken?
}
```

Kotlin side: `execute` = `suspendCancellableCoroutine { cont -> val token = handler.start(...);
cont.invokeOnCancellation { token?.cancel() } }` with a completion that resumes exactly once
(later calls are ignored and counted). Races, all tested:

- Cancellation before `start` returned a token: the token is checked against a cancellation flag
  when it arrives and cancelled immediately.
- Completion racing cancellation: the first of the two wins; a completion after cancellation is
  recorded as `lateCompletions += 1` on the run and otherwise ignored, so a Swift write that
  commits after cancellation does **not** change what core recorded.
- Genuine run cancellation is **preserved** through the bridge: the coroutine is cancelled with
  `CancellationException`, core records the action `Uncertain("cancelled during execution")` for a
  write, the unresolved-write barrier stands, and the next `open` reports
  `RECOVERY_REQUIRED` with the identifiers through the snapshot's `unresolvedActions` — a second
  `send` is failed closed by core with `invalid_resume` rather than repeating the barrier as a run
  outcome (R-87). It is never mapped to `host_error`. A read tool's
  cancellation leaves no barrier (core semantics). Test: a Swift write handler that ignores its
  token and commits to its store 500 ms after cancellation; the session must still require
  recovery, and a naive retry must be refused by the barrier until `reconcile`.
- A handler that never completes and ignores its token is bounded by core's `withTimeoutOrNull(
  remainingWall)`; the deadline path is core's, unchanged.

Registration:

```kotlin
public class ToolDefinition(name, version, description, kind: ToolKind, inputSchemaJson: String)
public class ToolBinding(definition: ToolDefinition, handler: ToolHandler)
public class ToolRegistryHandle { companion fun build(bindings: List<ToolBinding>): RegistrationOutcome }   // registry or RegistrationError(name, path?, message) list
```

The adapter implements core `Tool<JsonElement, JsonElement>`: `validate` runs schema validation
(core) then `ToolHandler.validate` (business); `operationKey` delegates; `execute` decodes to
canonical JSON text, runs the handshake, maps the completion to the core return or
`raise(ToolFailure.Failure/Uncertain)`. The `idempotencyKey` in `ToolContext` is core's,
unchanged. Registry validation is generic: duplicate names, empty names, unsupported schema
constructs. Reserved names are **adapter-owned** and checked in `createSession` against
`ModelAdapterHandle.reservedToolNames` (§2.7), not in the registry, so a registry built for one
adapter can be reused with another.

**Schema subset.** `inputSchemaJson` is exactly the JSON that core's `Schema.toJsonSchema()`
produces, and round-trips to it: `type` in `object|string|number|integer|boolean|array`,
`properties`, `required`, `additionalProperties: false`, `description`, `enum` (strings),
`minimum`/`maximum` (inclusive), `minLength`/`maxLength`, `items`, `minItems`/`maxItems`, and
nullability as `{"anyOf": [inner, {"type": "null"}]}` — the one `anyOf` form core emits. Anything
else (`$ref`, `oneOf`, `allOf`, other `anyOf` shapes, `pattern`, `format`, `const`, a type array,
nested `additionalProperties` schemas) is rejected at registration with `RegistrationError` naming
the path. `SchemaSubsetTest` proves `parse(toJsonSchema(s)) == s` for every core `Schema` shape.

### 2.5 Store authored in Swift

```kotlin
public interface LoadCompletion { public fun found(revision: Long, stateJson: String); public fun missing(); public fun incompatibleFormat(found: Int, expected: Int); public fun io(message: String); public fun cancelled() }
public interface CasCompletion { public fun stored(newRevision: Long); public fun conflict(currentRevision: Long?, currentStateJson: String?); public fun incompatibleFormat(found: Int, expected: Int); public fun io(message: String); public fun cancelled() }
public interface SessionStoreHandler {
  public fun startLoad(sessionId: String, completion: LoadCompletion): HostCancelToken?
  public fun startCompareAndSet(sessionId: String, expectedRevision: Long?, stateJson: String, completion: CasCompletion): HostCancelToken?
}
```

- `expectedRevision == null` is create-if-absent (core semantics). The facade checks the returned
  revision equals `expected + 1` (or `1` on create) and maps anything else to
  `StoreError(REVISION_MISMATCH)`, so a store cannot silently reorder revisions.
- Atomicity is the handler's obligation, stated in KDoc and the Swift protocol doc: compare and
  write are one atomic step against the medium. The Swift test store uses a per-session lock held
  across compare and write plus temp-file + atomic rename; an actor alone is not enough because the
  method suspends between the two. Two concurrent CAS calls on one session yield exactly one
  `stored` and one `conflict` (test).
- `stateJson` is the serialised `SessionState` the in-memory store produces (`PizcoJson`, format
  version inside); the facade owns encode/decode; the handler stores bytes.
- Missing state, I/O failure, incompatible format and CAS conflict are four distinct completions
  and four distinct outcome kinds; none is folded into another.

### 2.6 Policy authored in Swift

```kotlin
public interface DecisionCompletion { public fun allow(); public fun deny(reason: String); public fun requireConfirmation(prompt: String, ttlMillis: Long?); public fun cancelled() }
public interface PolicyHandler {
  public fun allowedTools(sessionId: String, runId: String, turn: Int, registered: List<String>): List<String>     // synchronous
  public fun startDecide(action: ActionToDecide, sessionId: String, runId: String, turn: Int, completion: DecisionCompletion): HostCancelToken?
}
public class ActionToDecide(toolName, toolVersion, kind: ToolKind, argumentsJson, operationKey: String?)
```

A null policy is `AllowAllPolicy`. With `ConfirmationDecision`, hosts control approvals end to end.

### 2.7 Model adapters

```kotlin
public class ModelAdapterHandle internal constructor(...) { public val identity: String; public val reservedToolNames: List<String>; public fun close() }
public object Adapters {
  public fun http(baseUrl: String, model: String, apiKey: String?, temperature: Double?, seed: Int?): AdapterOutcome   // Ktor Darwin; reservedToolNames = ["ask_user"]; blank baseUrl/model validated before anything is built
  public fun host(handler: ModelAdapterHandler, identity: String, structuredActions: Boolean, streaming: Boolean, reservedToolNames: List<String>): ModelAdapterHandle
}
public class AdapterOutcome(handle: ModelAdapterHandle?, error: String?)
public interface EmitAck { public fun accepted(); public fun rejected(reason: String) }        // reason: "overrun" | "after_terminal" | "cancelled" | "closed"
public interface ModelEmitter {
  public fun textDelta(text: String, ack: EmitAck)                                              // producer must await `ack` before the next emission
  public fun complete(responseJson: String, ack: EmitAck)
  public fun fail(code: String, message: String, retryable: Boolean, ack: EmitAck)
  public fun cancelled(ack: EmitAck)
}
public interface ModelAdapterHandler { public fun startGenerate(requestJson: String, emitter: ModelEmitter): HostCancelToken? }
```

The emitter is an **acknowledged** protocol so backpressure reaches a Swift producer. Algorithm,
lossless by construction: the facade's host adapter implements core `generate()` as a
`channelFlow` with a bounded buffer (capacity 16) and **one** in-flight sender coroutine per
generation. An emission call hands over the pair *(event, ack)*: if no pair is pending, it becomes
the pending pair and the sender coroutine is resumed to `send(event)` — a suspending send that
waits for buffer space, so no collector-freed-slot callback is needed — and only **after `send`
returned** is the slot cleared and `ack.accepted()` called, in that order, so a producer that emits
again from inside its own acknowledgement callback is not refused by its own slot; if a pair is
already pending, the new call is refused immediately with `rejected("overrun")` and nothing is
allocated. A producer that
awaits its ack (the Swift protocol makes each emission `async` and does exactly that) is slowed to
the collector's pace. Shutdown and terminal ordering: a terminal (`complete`/`fail`/`cancelled`)
goes through the same pending slot, so it is delivered after every accepted delta; after a
terminal was accepted, further emissions are `rejected("after_terminal")` and counted; when
`generate()` is cancelled, the token is cancelled, the pending pair (if any) is dropped and its ack
resumed with `rejected("cancelled")`, and later emissions are rejected. A losslessness test fills
the buffer, parks one uniquely identified delta, resumes collection and asserts every acknowledged
event arrived exactly once and in order, and repeats it with a terminal in the pending slot. The
stalled-consumer test (§4 item 15) runs through `PizcoScripted` and this exact interface, not
through a Kotlin `Flow`.

`Adapters.host` is a production capability (a host may bring its own inference; 3.3 uses it for
on-device engines) and is what makes deterministic consumer tests possible without a second
framework: `PizcoScripted` (pure Swift, in the package) implements `ModelAdapterHandler` from a
list of scripted steps (`respond(text, calls)`, `fail(code)`, `malformed`, `hang`) mirroring
`pizco-testing`'s step vocabulary, and records every request. Core `ModelRequest` and
`GenerationLimits` are not `@Serializable` (`ModelResponse` is); the facade owns `@Serializable`
DTOs `HostModelRequest` (instructions, messages, tool specs with their JSON schemas, limits,
repair hint) and `HostModelResponse` (text, actions, finish reason, usage, encoded with the core
serializer) with a documented, versioned JSON shape (`"format": 1`), converts to and from the core
types, and applies the same validation core applies to any adapter. Adapters are caller-owned and closed after the
sessions using them.

## 3. Swift package

- `PizcoSwift` re-exports the facade under short names and converts every Kotlin enum to a Swift
  enum through an explicit function with an `.unknown(rawName)` case (classic export imports
  Kotlin enums as classes; a `switch` over them needs a `default`). A parity test iterates each
  Kotlin enum's `values()` and asserts no entry maps to `.unknown`, so a new Kotlin kind fails the
  Swift test suite rather than compiling silently.
- `enum RunOutcome`, `enum Event`, `enum ToolResult`, `enum StoreError` with associated values;
  `struct SessionSnapshot`.
- Streams: `Session.run(_ text:) -> RunStream`, a custom `AsyncSequence` whose iterator's
  `next()` awaits `RunHandle.nextEvent()` (pull; no buffer) inside
  `withTaskCancellationHandler`, whose handler calls `RunHandle.releaseEvents()`; `next()` also
  checks `Task.isCancelled` before awaiting and returns nil after release. A custom sequence has no
  `AsyncStream.onTermination`, so release is explicit: `RunStream.release()` for consumers that
  stop early without cancelling their task, and `deinit` of the iterator as the last resort
  (documented as best effort). `outcome` is awaited from the handle; `Session.cancel(run)` calls
  `cancel()`. `Session.snapshots: AsyncStream<SessionSnapshot?>` over the conflated subscription,
  built with `bufferingPolicy: .bufferingNewest(1)` so the stream conflates too (R-113); here
  `onTermination` exists and cancels the subscription.
- Concurrency: `Session` is an `actor`. Kotlin callbacks arrive on the facade dispatcher and reach
  the actor only through `Sendable` continuations and handshake completions; no facade class is
  `@unchecked Sendable`; the Kotlin handle never escapes the actor. Reentrancy: actor-isolated
  mutation never spans an `await`. The package builds with `-strict-concurrency=complete`;
  warnings are errors in CI.
- Protocols: `PizcoTool { validate; operationKey; func execute(_ input: JSONValue, context:) async throws -> JSONValue }`,
  `PizcoSessionStore`, `PizcoPolicy`, `PizcoModelAdapter` — all `Sendable`. Adapters to the Kotlin
  handshake interfaces run the Swift method in a `Task`, complete through the completion object,
  and return a token whose `cancel()` cancels that `Task`; `CancellationError` from the Swift
  method completes as `cancelled()`, which the facade turns into `CancellationException` (writes
  become `Uncertain`, per core). Completion after cancellation is a no-op by the handshake rule.

## 4. Consumer subset (Swift tests)

Deterministic, `PizcoScripted` adapter, run on macOS and iOS Simulator. Each test asserts domain
effects through the store (state JSON) and handler records, not only outcome text:

1. Swift tool round trip: scripted call to `swift_echo`; handler records input and
   `idempotencyKey`; `COMPLETED`; state holds one completed action.
2. Business validation: handler returns `INVALID`; `ACTION_REJECTED`; scripted repair succeeds;
   one execution.
3. Operation-key deduplication: two calls on **successive turns** (core repairs a response
   carrying more than one action), different argument order, same `operationKey`; one execution;
   `ACTION_DEDUPLICATED`.
4. Streamed deltas in order; `RUN_FINISHED` last; stream outcome equals `await()`.
5. Cancellation from Swift: a suspended **READ** handler; consumer `Task.cancel()` then
   `Session.cancel`; handler observes cancellation; `CANCELLED`; nothing after. A cancelled WRITE
   leaves an `Uncertain` record and reports `RECOVERY_REQUIRED` instead (R-87), which is item 8.
6. Cancellation from Kotlin: `RunHandle.cancel()` from another task while a handler is suspended;
   same assertions; handler's token was invoked.
7. Cancel-before-start: `CANCELLED`, `runId == nil`, adapter recorded no request.
8. Late commit after cancellation: write handler ignores its token and commits 500 ms later;
   outcome `CANCELLED`; recreation's `open()` returns `OPENED` with a snapshot listing the
   unresolved action and its identifiers; the next `startRun` is refused with
   `FAILED(invalid_resume)` without touching the host (R-87: only the run that hit the barrier
   reports `RECOVERY_REQUIRED`); the barrier stands until `reconcile`; `lateCompletions == 1`.
9. Confirmation: policy requires confirmation; `AWAITING_CONFIRMATION` carries `actionKey`; reject
   → no execution, transcript records rejection; approve → executes.
10. Uncertain write and recovery: `UNCERTAIN`; `RECOVERY_REQUIRED`; `recover(SUCCEEDED)`
    completes; `reconcile(DID_NOT_HAPPEN)` after recreation clears the barrier; `ABORT` via
    `reconcile` is `INVALID_ARGUMENT`.
11. Store failures: `conflict` on the second CAS → `STORE_CONFLICT`; `io` → `STORE_IO`;
    `incompatibleFormat` → as such; wrong returned revision → `REVISION_MISMATCH`; concurrent CAS →
    one stored, one conflict. A conflict carrying a `currentRevision` is asserted through
    `reconcile`: core absorbs a conflict on the create-if-absent write by adopting the state it
    reports, so `open()` never surfaces one (R-104).
12. Session recreation: run; drop the `Session`; new `Session`, same id, same file store; `open()`
    returns the persisted revision; next run continues the transcript; revision chain contiguous.
    Labelled "session recreation".
13. Registration: reserved `ask_user` rejected by `createSession` with the HTTP adapter and
    accepted with a host adapter that reserves nothing; an unsupported schema construct is rejected
    by the registry naming the path.
14. Close races: `close()` during a run → `CLOSED` (not `CANCELLED`: `close()` cancels its
    children with its own cause and the two outcomes are deliberately distinguishable, R-103),
    snapshots complete; `startRun` racing `close()` (50 iterations, R-106) never leaves a live
    child after `close()` returns; `open`/`reconcile` in flight are cancelled and report `CANCELLED`
    (from Swift, by cancelling the calling task, R-102); later `startRun` is `CLOSED`.
15. Stalled consumer through the emitter: `PizcoScripted` produces 10,000 deltas awaiting each
    ack; the consumer stops pulling after 10; the producer's acks slow to the deadline; the sink
    is detached; the run ends; `sinkDetached` set; `await()` returns; the scripted adapter records
    how many emissions were acked versus rejected.
16. Abandoning consumer: consuming task cancelled without `Session.cancel`; run completes;
    `await()` returns `COMPLETED`.
17. Full buffer, nobody reading: a run that emits more than 64 events completes with no
    `nextEvent()` call and `await()` returns; the same with `cancel()` issued mid-run; afterwards
    `nextEvent()` drains the buffered events, then `RUN_FINISHED`, then nil.
18. Emitter contract and losslessness: a scripted step that emits a second delta without awaiting
    the first ack gets `rejected("overrun")`; emissions after a terminal are rejected and counted;
    cancelling the run resumes a parked ack with `rejected("cancelled")`; filling the buffer,
    parking one uniquely identified delta, then resuming collection delivers every acknowledged
    event exactly once and in order, and the same holds with a terminal in the pending slot.
19. Enum parity (Swift) and header check (Gradle).
20. Push delivery through a Swift `EventSink` (`run(_:sink:)`, `resume(_:sink:)`): the sink is
    called one event at a time, never concurrently, in core order, and is never handed
    `RUN_FINISHED` — the outcome is the return value (R-93); a sink that blocks its third call is
    detached, the run still ends, `sinkDetached` names a real duration and the sink is fed nothing
    afterwards. A **throwing** push sink stays a Kotlin-side test: the Swift sink type is
    non-throwing and an Objective-C exception raised from it aborts the process, so
    `hostCallbackFailure` is unreachable from Swift (R-107).

Live subset (env-gated, macOS and iOS Simulator; skipped without `PIZCO_HTTP_*`): the Swift tool
round trip with a prompt asking the model to call `swift_echo`, streamed deltas observed,
cancellation of a real run, session recreation. Compatibility assertions only (a tool call
happened; deltas arrived; cancellation ended the run; the revision advanced). Evidence labelled
"iOS Simulator" or "macOS", never "device".

## 5. Build, CI and distribution

- `./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck`,
  then `swift/PizcoSwift/build.sh`: `xcodebuild test -scheme PizcoSwift-Package -destination
  'platform=macOS'` and `-destination 'platform=iOS Simulator,id=<first eligible iPhone>'`
  (R-99: SwiftPM's per-product schemes carry no test action). `Package.swift`
  points at `../../pizco-interop-apple/build/XCFrameworks/release/Pizco.xcframework`; the script
  proves from the **build products** that the package consumed the built artifact and fails
  otherwise (R-101): the `Pizco.framework` binary in the products is compared byte-for-byte with
  the slice Gradle wrote, and the test bundle's executable is checked for the framework's
  Objective-C classes, the framework being a static archive with no dylib load command. The build
  log is a secondary signal only — an incremental build re-runs no link step and names no path.
  Both xcodebuild invocations set `SWIFT_TREAT_WARNINGS_AS_ERRORS=YES`.
- CI: after the existing native steps, the Gradle tasks and `build.sh`. The self-hosted runner has
  Xcode 26.4; `build.sh` prints Xcode, Swift and simulator runtime versions, recorded in ADR 0008
  from the maintainer's run.
- `release.sh` zips `Pizco.xcframework`, prints `swift package compute-checksum`, and writes a
  `Package.swift` template with `url` + `checksum`. Publishing is a maintainer action.
- The 2.1 spike stays as it is; its CI step remains.

## 6. Documentation and rulings

- ADR 0008 "Swift facade and Apple packaging": research table (observations), binding export
  rules, contract equivalence table (core construct → facade construct → consumer test number),
  admission and ownership model, event delivery contract, host-call handshake and race rules,
  schema subset, store atomicity obligation, enum conversion rule, the "session recreation, not
  process death" label, toolchain and deployment targets actually tested, Swift Export migration
  note.
- Rulings: next free number after checking `docs/decisions/rulings.md` at implementation time
  (R-79 at spec time), one row per decision not derivable from code.
- README: Swift consumption section with the exact commands run. Roadmap: 3.1 row; 3.2 and 3.3
  split out. ADR 0006's per-target evidence table gains the Apple rows this milestone earns.

## 7. Tests (Kotlin side, `pizco-interop-apple` appleTest)

- `RunOutcomeMappingTest`: every `RunResult` subclass → exactly one kind with the right non-null
  fields; `runId` null only for `CANCELLED`-before-start and `CLOSED`.
- `HostCallTest`: handshake races (cancel before token, completion vs cancel, late completion
  counted and ignored), cancellation preserved as `CancellationException`, deadline path.
- `ToolAdapterTest`: schema then business validation; `operationKey` delegation; result mapping incl.
  `uncertain` → `ToolFailure.Uncertain`; write cancelled mid-flight leaves `Uncertain` in state.
- `StoreAdapterTest`: create-if-absent, revision check, four failure kinds, concurrent CAS.
- `EventDeliveryTest`: order; single drain; `RUN_FINISHED` last and enqueued before `await`
  completes; bounded channel (capacity observed ≤ 64 under a fast producer); stalled-consumer
  detachment; abandoning consumer keeps the run alive; throwing sink detached.
- `SessionHandleLifecycleTest`: `OPEN → CLOSING → CLOSED`; close cancels/joins runs, opens and
  reconciles; subscriptions complete; start/open/reconcile racing close; operations after close
  are `CLOSED`; guard not held while joining (a close during a run whose sink calls `currentSnapshot()`
  does not deadlock).
- `SchemaSubsetTest`: round-trip for every core shape; each rejected construct names its path.
- `AdapterHandleTest`: `Adapters.host` request/response JSON round-trip; reserved names honoured
  by `createSession`.
- `HeaderCheckTest` (Gradle task): leaked symbols; unlisted exports.

## Acceptance criteria

- Framework header contains only allow-listed facade symbols; no core, Arrow, coroutines or
  serialization types; no generics.
- Every core semantic in §2 has a facade equivalent covered by a Kotlin test and a Swift consumer
  test; the 20-item consumer subset passes on macOS and on an iOS Simulator from the built release
  XCFramework through SwiftPM under strict concurrency.
- Cancellation is preserved through the bridge in both directions with a suspended Swift handler;
  `CANCELLED` is an outcome; a late commit after cancellation leaves the barrier in place.
- No unbounded queue: a stalled consumer cannot grow memory or stall the run past its deadline; an
  abandoning consumer does not cancel the run.
- The live subset ran on at least one Apple target against a local server (maintainer), labelled
  by target; skipped is reported as skipped.
- `pizco-core`, `pizco-testing`, `pizco-model-http` unchanged except where a defect is found (then
  a ruling); scripted inference is Swift test code, not part of the `Pizco` framework.

## Out of scope

SwiftUI example app; Android (3.2); embedded inference and physical devices (3.3); process-death
recovery; x86_64; SKIE; Swift Export (migration path recorded); CocoaPods; publishing a release;
Combine.
