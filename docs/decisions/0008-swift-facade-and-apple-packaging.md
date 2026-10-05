# 0008: Swift facade and Apple packaging

- Status: Accepted
- Date: 2026-09-11

## Context

Milestone 2.1 proved that a Kotlin/Native framework built from `pizco-core` can be loaded from
Swift, and recorded in [ADR 0006](0006-http-adapter-and-swift-probe.md) that the core API itself
cannot be consumed from Swift: `spikes/swift-probe/direct-probe.log` is the type-checker's own
report on generics, context parameters, `Either` and value classes. Milestone 3.1 answers that with
a facade — a second Kotlin module whose only job is to present export-safe shapes — plus a Swift
package on top, and a Swift test suite that consumes the *packaged* artifact rather than the source.

Milestone 3 was split on 2026-09-11: 3.1 is the Apple consumer (this ADR), 3.2 is the Android
consumer, 3.3 is embedded inference and process-death recovery.

### Research record (observations, not binding)

Toolchain on record at design time: Kotlin 2.4.10, kotlinx-coroutines 1.11.0, Arrow 2.2.3,
Ktor 3.5.2, Swift 6.3, Xcode 26.4, Gradle 9.7.1. What was observed:

| Observation | Where it came from | What it ruled out or shaped |
|---|---|---|
| Value classes export as final classes; default arguments are all-required; the sealed `RunResult` becomes a protocol plus seven final classes with no Swift enum; `StateFlow<SessionSnapshot?>` becomes `KotlinTypedStateFlow`; `Either` is erased; `Tool.validate` erases to `KotlinBridgeable?`; `Tool.execute` (a context parameter) is absent; the compile step failed on opt-in requirements inside the generated coroutines and stdlib bridges | A throwaway Swift Export trial on the 2.1 spike module (Kotlin 2.4.10, `swiftExport { }`, reverted) | Swift Export is Alpha in 2.4.x and is not a shortcut past the facade; the facade's shapes are chosen so a later switch is a packaging change, not an API change |
| A Swift `final class … : NSObject, EventSink` implementing `func emit(event:) async throws`, and a class implementing `IdGenerator`, both conform and can be passed where Kotlin expects the interface (`swiftc -typecheck`, macOS 14 target, `-strict-concurrency=complete`, zero diagnostics) | Classic-export type-check on the 2.1 spike framework | Swift *can* implement exported Kotlin interfaces whose methods are non-generic. The 2.1 `Tool` failure was generics and the context parameter, not conformance — so host-authored tools, stores and policies are reachable through non-generic interfaces |
| Classic export imports a Kotlin `enum class` as an Objective-C class with static instances; a Swift `switch` over it needs a `default` | kotlinlang.org/docs/native-objc-interop.html#enums, confirmed by the 2.1 header (`PizcoProbeToolKind *kind`) | The Swift package converts every Kotlin enum through an explicit function with an `.unknown(rawName)` case, guarded by a parity test |
| SKIE 0.10.14 supports Kotlin 2.0–2.4.10 and generates enums and `AsyncSequence`, but is a compiler plugin tied to Kotlin releases, has no `Sendable` story, and addresses neither generic interface members nor context parameters | Vendor documentation | SKIE would not have unblocked a Swift-authored tool, which is the milestone's point |
| Generics only on classes, prefer final classes, `@ObjCName`/`@HiddenFromObjC` for surface control; Swift-implementable extension points converge on non-generic protocols with boxed or string payloads | JetBrains interop guidance | The whole shape of §2 below: string (JSON) payloads, no generics anywhere on the boundary |
| Debug Kotlin/Native binaries can fail to load on newer SDKs; CocoaPods trunk goes read-only on 2026-12-02; Kotlin 2.4.20 generates `Package.swift` from `assembleSharedXCFramework` | The 2.1 spike, vendor announcements | Release-only static XCFramework through a SwiftPM `binaryTarget`; no CocoaPods; the manifest is written by `release.sh` because the repository stays on 2.4.10 |
| Exported Kotlin classes are not `Sendable`; the recommended consumer shape is one actor owning SDK access with continuations and streams at the boundary | Swift 6 strict-concurrency guidance | `Session` is an `actor`; no `@unchecked Sendable` anywhere (R-98) |
| `Schema.Nullable` renders as `{"anyOf":[inner,{"type":"null"}]}`; a `CancellationException` inside a write tool's `execute` leaves the action `Uncertain("cancelled during execution")`; `EventSink.emit` is `suspend`, so a slow sink already applies backpressure; the `ask_user` reservation is owned by the HTTP adapter, not by core | Reading `pizco-core` and `pizco-model-http` | The schema subset (§ Tools), the cancellation contract, the event contract, and adapter-owned reserved names |

## Decision

### Modules and boundary

```
pizco-interop-apple/     Kotlin, explicitApi, targets iosArm64 iosSimulatorArm64 macosArm64
  src/appleMain/…        the exported facade (package es.wiyarmir.pizco.interop.apple)
  src/appleTest/…        twelve Kotlin test classes, run on macosArm64 and iosSimulatorArm64
  exported-symbols.txt   the reviewed allow-list for the header check
tools/apple-header-check/  the JVM checker and its fixture tests
swift/PizcoSwift/        the SwiftPM package, its consumer suite, build.sh and release.sh
```

Binding rules, checked rather than aspirational:

- `pizco-interop-apple` depends on `pizco-core` and `pizco-model-http` with `implementation`, never
  `api`; the framework exports only `pizco-interop-apple`. `pizco-testing` reaches neither
  `appleMain` nor the shipped framework — it is an `appleTest` dependency only, so the Apple test
  binaries link it and nothing a host consumes does.
- No public declaration mentions a core, Arrow, coroutines or serialization type in its signature,
  and no exported signature uses a generic type. Wrapping is by private delegates.
- **The generated header is the gate.** `:pizco-interop-apple:headerCheck` parses
  `Pizco.framework/Headers/Pizco.h` and fails if the declared classes and protocols differ from
  `exported-symbols.txt`, or if a signature names an identifier outside that list plus
  Foundation/ObjC primitives. Three details are load-bearing and were each earned by a hole found
  while building it: the generic rule is a **bracket-depth scan**, not a regex over `<[^<>]*>`,
  because the regex saw only the innermost group and read `NSArray<NSArray<Pizco… *> *>` as
  permitted (R-81); the runtime classes Kotlin/Native always emits sit under a `# runtime` comment
  in the allow-list, including the enum boilerplate (R-82) and the five exception classes that any
  exported `suspend` function drags in, exempted **class-scoped** and by whole-line shape rather
  than by line pattern alone (R-94); and `swift_name` payloads are blanked before the checks, so
  the allow-list is the Objective-C boundary and not the Swift-name boundary (R-81). The Swift API
  is reviewed through the Swift package instead.
- Static **release** framework, `baseName = "Pizco"`, `binaryOption("bundleId")`, deployment
  targets iOS 17.0 and macOS 14.0 set through `-Xoverride-konan-properties` because Kotlin/Native
  2.4.10 has no Gradle DSL for them, and verified on the linked slices with `xcrun vtool
  -show-build` (R-80).

### Export-safe shapes

Final classes; no generics, value classes, default arguments, context parameters, `Flow` or
`Either` in a signature; kinds are Kotlin `enum class`; ids are `String`; payloads are JSON strings;
optionals are nullable properties. Every host interface method that may take time is
**start / completion / cancel token**, never a bare `suspend` method Swift cannot cancel.

### Per-operation outcomes

One final class per core return type — `CreateOutcome`, `OpenOutcome`, `RunOutcome`,
`ReconcileOutcome` — each carrying a kind enum and exactly the fields that kind fills. Everything
core would `require` is validated in `Pizco.createSession` before core is built, so no Kotlin
exception crosses into Swift (from a function that is not `@Throws`, one terminates the process).
`CANCELLED` is an outcome, never an exception across the bridge, and a completion racing `cancel()`
keeps the completed outcome.

`RunOutcome.runId` is null **exactly when core never assigned one** — a `CANCELLED` or `CLOSED`
operation that never started. A run cancelled or closed mid-flight carries the id core gave it,
learned from that run's first event (R-95). No id is fabricated.

Two outcomes are not what a first reading of the spec suggested, and both were corrected in place
after measuring core:

- After a WRITE tool is cancelled mid-flight, the **next** `send` is `FAILED(invalid_resume)`, not
  `RECOVERY_REQUIRED`: core produces `RecoveryRequired` only from the run that hit the barrier, and
  fails a later `send` closed. What reports the barrier to a recreated host is
  `SessionSnapshot.unresolvedActions` (R-87).
- `close()` during a run reports `CLOSED`, not `CANCELLED`: the two are deliberately
  distinguishable, because `close()` cancels its children with its own cause (R-103).

`lateCompletions` is **per operation** on all three long-running outcomes. One
`LateCompletionCounter` is installed for the operation that is running, and every bridge — tools,
store, policy, host model adapter — increments through it; counters forward through `bindTo`, at
most bridge → session → operation deep (R-86, R-91).

### Admission and ownership

`SessionHandle` has one state, `OPEN → CLOSING → CLOSED`, guarded by a single coroutine `Mutex`
(AGENTS.md: one mechanism per protected state, no JVM locks, no `runBlocking`). `start*` and `open`
are non-suspending and therefore never take the mutex themselves: each creates its handle and
launches **the handle's own coroutine** into the session scope, and that coroutine performs
admission under the mutex and then works outside it. So there is no blocking bridge, and a handle
still waiting for admission is cancellable. A handle cancelled before its body ever ran is
completed `CANCELLED` by a completion handler registered on the job outside the body.

`close()` is: switch to `CLOSING` under the mutex; outside the mutex under `NonCancellable`, cancel
and join every child and end every subscription with `onCompleted()`; switch to `CLOSED` under the
mutex. A `startRun` racing `close()` therefore either wins admission and is cancelled and joined,
or loses and reports `CLOSED`. The guard is never held while joining or while running a host call.
Adapters and stores are caller-owned; a session never closes them.

### Event delivery

- Core emits through its `suspend` `EventSink.emit`; the facade's sink sends into a **bounded**
  `Channel(capacity = 64)` per run, so backpressure reaches the model turn itself.
- Delivery is **pull**: the Swift `AsyncSequence` iterator calls `nextEvent()`. The exported push
  form `EventSink.onEvent` exists for hosts that want callbacks and is fed by the same single drain,
  one event at a time. A run is **either** pull or push, never both (R-93).
- **Stall bound is half the remaining wall.** The facade's `send` runs under
  `withTimeoutOrNull(remainingWall / 2)`, because core wraps the very same `emit` in
  `withTimeoutOrNull(remainingWall)` and turns *its* timeout into `Exhausted(WALL_DEADLINE)`. With
  the full budget the two timers landed 2 ms apart on a loaded machine and core won, which killed
  the run instead of detaching the sink — the opposite of the contract (R-92).
- **Post-run drain has its own fixed 2 s budget**, not a slice of the wall deadline: a run that
  ended *at* its deadline has none of it left, and a healthy sink would be cut off and blamed for a
  stall of zero milliseconds. On expiry `sinkDetached` carries the real elapsed time. A sink
  already detached mid-run is not drained at all.
- **The terminal outcome lives apart from the buffer**, in a `CompletableDeferred` owned by the
  handle and completed under `NonCancellable`. `RUN_FINISHED` is **synthesised** by `nextEvent()`
  once the channel is closed and the deferred is complete. A full 64-slot buffer with nobody
  reading therefore never blocks completion or cancellation.
- **Detach on stall, detach on throw.** A stalled sink is detached with a note; later events are
  dropped and the run continues to its natural end. A push `onEvent` or `SnapshotObserver` that
  throws is caught and detached after the first throw, and `hostCallbackFailure` names the
  exception. A host callback never fails a run.
- **Abandoning is not cancelling.** A consumer that walks away releases the stream
  (`releaseEvents()`); the run continues and `await()` still returns its outcome. A **released**
  stream drops its buffer and ends the read already parked in `nextEvent()`: that read yields
  `RUN_FINISHED` only if the outcome was known at release and otherwise returns null at once, so a
  consumer never waits on a run it has left; a later call once the outcome is known still yields
  the terminal event once (R-111). What a **detached** stream does depends on which form it is: a *pull*
  stream keeps what it already buffered, so a consumer that comes back late can still read it after
  `await()`, while a *push* stream drops it and stops its drain at once — the sink has been declared
  stalled, and feeding it the rest of the buffer is exactly what the detach exists to stop.
- Snapshot observers collect core's `StateFlow` directly: each gets the current value on
  subscribe and then every change, one at a time, and a slow observer sees the latest state rather
  than a backlog. A subscription is admitted under the same mutex as an operation, so one taken
  when the session is no longer `OPEN` collects nothing; `onCompleted()` comes from a completion
  handler on the job, exactly once, whether the body ran or not (R-112). `close()` ends the rest
  the same way.

### Host-call handshake and races

```kotlin
public interface HostCancelToken { public fun cancel() }
```

Kotlin side: `suspendCancellableCoroutine { cont -> val token = handler.start(…);
cont.invokeOnCancellation { token?.cancel() } }`, with a completion object that resumes exactly
once. The rules, each with a test:

- Cancellation arriving before `start` returned its token: the token is checked against a
  cancellation flag when it arrives and cancelled immediately.
- Completion racing cancellation: the first wins; a completion after cancellation is
  `lateCompletions += 1` and otherwise ignored, so a Swift write that commits after cancellation
  does not change what core recorded.
- Genuine cancellation is **preserved** through the bridge as a `CancellationException`, so core
  records a write as `Uncertain("cancelled during execution")` and the barrier stands. It is never
  mapped to `host_error`.
- A handler that never completes and ignores its token is bounded by core's deadline, unchanged.

### Tools, and the schema subset

`ToolHandler` is `validate` (synchronous business validation), `operationKey` (null → canonical
arguments JSON, as in core) and `start`. `HostTool.validate` runs the **business** validation only:
core already validated the arguments against `Tool.inputSchema` before the tool is consulted, and a
second run of the same check could only produce a second wording for a rejection core already made
(R-85). Registry validation is generic — duplicate names, empty names, unsupported schema
constructs; reserved names are **adapter-owned** and checked in `createSession`, so a registry built
for one adapter can be reused with another.

`inputSchemaJson` is exactly the JSON core's `Schema.toJsonSchema()` produces, and round-trips to
it: `type` in `object|string|number|integer|boolean|array`, `properties`, `required`,
`additionalProperties: false`, `description`, `enum` (strings), `minimum`/`maximum`,
`minLength`/`maxLength`, `items`, `minItems`/`maxItems`, and nullability as the one `anyOf` form
core emits. Anything else is rejected at registration with the offending path named.

### Store

`SessionStoreHandler` is `startLoad` and `startCompareAndSet` over `LoadCompletion`/`CasCompletion`
with four distinct failure completions, none folded into another. `expectedRevision == null` is
create-if-absent. The facade checks that the returned revision is `expected + 1` (or `1` on create)
and maps anything else to `StoreError(REVISION_MISMATCH)`; because core's `StoreFailure` is a sealed
interface in `pizco-core` and adding a case for a facade concern is out of scope, that case travels
as an `Io` whose message begins with the namespaced literal `pizco.revision_mismatch:`, and both
halves of the coupling name each other in KDoc (R-89).

**Atomicity is the host's obligation**, stated in the Kotlin KDoc and repeated on the Swift
protocol. The revision guard catches a store that *reports* the wrong revision; it cannot catch an
unlocked store that writes twice and reports `expected + 1` both times (R-90). The package's test
store holds a per-session lock across compare and write and renames a temp file into place.

### Policy

`PolicyHandler` is a synchronous `allowedTools` plus `startDecide` over `DecisionCompletion`
(`allow` / `deny` / `requireConfirmation` / `cancelled`). A null policy is allow-all. With
`ConfirmationDecision`, hosts control approvals end to end.

### Model adapters

`Adapters.http(…)` returns an `AdapterOutcome` (blank `baseUrl`/`model` validated before anything is
built) over Ktor Darwin, reserving `ask_user`. `Adapters.host(…)` wraps a host-authored
`ModelAdapterHandler`: a production capability — a host may bring its own inference, and 3.3 will —
and the thing that makes deterministic consumer tests possible **without a second framework**.

The emitter is an **acknowledged single-sender** protocol. `generate()` is a `channelFlow` with a
bounded buffer (16) and one in-flight sender per generation. An emission hands over the pair
*(event, ack)*: if the slot is free it is taken and the sender is woken to a suspending `send`, and
only **after `send` returned** is the slot cleared and `accepted()` called, in that order, so a
producer that emits from inside its own acknowledgement is not refused by its own slot; if the slot
is taken the emission is `rejected("overrun")` and nothing is allocated. A terminal goes through the
same slot, so it lands after every accepted delta; afterwards emissions are
`rejected("after_terminal")`. Cancelling the generation cancels the token, drops the pending pair
with `rejected("cancelled")`, and refuses later emissions.

`ModelEmitter.cancelled(ack)` is reported to core as a **model failure**,
`ModelFailure("model_cancelled", retryable = true)`, not as a cancellation of a run its owner never
cancelled. Core folds every `ModelEvent.Failed` into `MODEL_ERROR` plus the message, so the code and
`retryable` are recorded on the model event for adapters and diagnostics and never reach the run
owner (R-108).

### The Swift package

- `actor Session` owns every Kotlin handle; no Kotlin object escapes it. `Session.run(_:)` returns
  `RunStream`, a custom pull `AsyncSequence` whose `next()` awaits `nextEvent()` inside
  `withTaskCancellationHandler` and whose cancellation releases the stream. `RunStream` is a
  custom sequence with no buffer of its own, so run-event demand comes from the consumer;
  `Session.snapshots` is an `AsyncStream`, which is a different path with different semantics: it
  buffers the newest value only, because the Kotlin observer yields immediately and a paused Swift
  consumer would otherwise resume on a stale revision (R-113).
- Every Kotlin enum is converted through an explicit function with an `.unknown(rawName)` case
  (classic export imports enums as classes), and a **parity test** iterates each Kotlin enum's
  `values()` and asserts nothing maps to `.unknown`, so a new Kotlin kind fails the Swift suite
  rather than compiling silently.
- **No `@unchecked Sendable` anywhere.** Where a Kotlin object must cross an isolation boundary it
  is held by a small `Sendable` final class with a `nonisolated(unsafe)` stored property —
  `OnceBox` and `SendableSlot` under an `NSLock` (which is also what makes a handshake completion
  fire exactly once) and the immutable `KotlinRef` (R-98).
- The package has a third source target, **`PizcoKotlin`**, holding nothing but typealiases over the
  generated framework and two helpers. It exists because the framework exports an object whose
  `swift_name` is `Pizco`, which shadows the module of the same name, and Swift has no module alias
  for a binary target without `unsafeFlags` (R-96). `PizcoSwift` imports `PizcoKotlin`, never
  `Pizco`, and every member naming a `K…` type is `internal`.
- Outcomes are Swift **structs** carrying an enum with associated values beside the fields their
  Kotlin counterparts fill for every kind, rather than one enum repeating those fields nine times
  (R-97).
- M3.3 changed the surface twice: `EventKind.assistantMessage` carries `actions: Int` (source-breaking
  for a consumer matching the one-value case), and `Grading` is a new public enum (R-202, R-207).

### Embedded inference: `PizcoLlama`

The package has a fourth target and a fourth product, `PizcoLlama`: an `actor LlamaEngine` over
`pizco-model-llama`'s C shim and a `LlamaAdapter` conforming to `PizcoModelAdapter`, so embedded
llama.cpp inference reaches a `Session` through the same `Adapters.host` seam a Swift-authored
adapter does. It owns no protocol: the prompt, the grammar, the envelope decoder and the
incremental extractor are the Kotlin `LlamaProtocol`, exported from this framework as
`LlamaBridge`/`LlamaExtractor`, later joined by `LlamaGradingBridge` (R-202) — three deliberate `exported-symbols.txt` additions rather than a
second Kotlin framework, which would duplicate core and the Kotlin runtime (M3.3 design §3.3,
R-187). Only JSON and primitives cross, and nothing throws: a Kotlin exception from a function that
is not `@Throws` terminates the Swift process, so every failure is `{"invalid": <reason>}`.

It links two more binary targets: `llama`, the upstream XCFramework at the pinned build, and
`PizcoLlamaC`, the shim compiled from the same `native/CMakeLists.txt` as the two JNI libraries.
`./gradlew :pizco-model-llama:buildNativeApple` fetches and checksums the first and builds the
second (R-184).

The pinned llama.cpp release has an `ios-arm64` and a `macos-arm64_x86_64` slice and **no iOS
Simulator slice** (R-152), so `PizcoLlama` cannot be built there at all. `PizcoSwift` and
`PizcoScripted` link no engine and build everywhere; the simulator destination uses the committed
`PizcoSwift-Simulator` scheme, which leaves `PizcoLlama` out (R-185). The fixture parity suite is in
`PizcoSwiftTests` for the same reason — the bridge is pure Kotlin — while the engine contract suite
is macOS-only and gated on `PIZCO_LLAMA_MODEL` (R-186).

### Distribution

Release-only static XCFramework consumed through a SwiftPM `binaryTarget`. `build.sh` assembles the
XCFramework first (a committed path can otherwise go stale), runs `xcodebuild test` — scheme
`PizcoSwift-Package` on macOS, `PizcoSwift-Simulator` on the simulator — on macOS and on the first
eligible iPhone simulator selected **by id**, with
`SWIFT_TREAT_WARNINGS_AS_ERRORS=YES` (R-99), and proves the linkage **from the products**, not from
the log: the `Pizco.framework` binary in the build products is compared by SHA-256 with the slice
Gradle wrote, and the test bundle's executable must carry at least ten `OBJC_CLASS_$_Pizco…`
symbols — the framework is a static archive, so its Objective-C classes *are* the link, and a warm
build re-runs no link step and prints no path (R-101). The same product check covers the engine:
`PizcoLlamaTests.xctest` must exist on macOS and define the shim's symbols while referencing
llama.cpp's, and must **not** exist on the simulator. Env-gated suites are switched on by
`TEST_RUNNER_`-prefixed variables, which is the only way one reaches an `xcodebuild` test process
(R-188). `release.sh` zips the XCFramework, prints
`swift package compute-checksum`, and writes a `Package.swift` template with the URL and checksum
filled in; publishing is a maintainer action.

**Linkage (R-229).** Every SwiftPM product — `PizcoSwift`, `PizcoScripted` and `PizcoLlama` in the
in-repo manifest, and `PizcoSwift` in the template `release.sh` writes — declares `type: .static`
rather than leaving linkage to Xcode, and a hosted test target depends on its host app instead of
relinking the package products. Automatic linkage placed the static Kotlin runtime in several
package frameworks at once, and the physical iPhone crashed at startup in
`KotlinBase.createRetainedWrapper`; `examples/ios/build.sh` and `examples/ios/device.sh` now check
(`tests/kotlin-linkage-check.py`) that exactly one binary in the app bundle defines
`PizcoSessionHandle`. For consumers, static linkage means one Kotlin runtime
per binary that links the product: an app and an app extension that each link it each carry their
own copy of the runtime and the framework's code.

## Contract equivalence

Every core construct, the facade construct that carries it, and the consumer test item that
exercises it (items 1-19 are the numbered `// MARK:` sections of
`swift/PizcoSwift/Tests/PizcoSwiftTests/ConsumerSubsetTests.swift`; item 20, the env-gated live
subset, is its own suite in `LiveSubsetTests.swift`. The Kotlin column names the
`pizco-interop-apple` appleTest class).

| Core construct | Facade construct | Kotlin test | Consumer item |
|---|---|---|---|
| `Tool<I, O>` with a context parameter | `ToolHandler` + `ToolDefinition`/`ToolBinding`, JSON payloads | `ToolAdapterTest` | 1 |
| `Tool.validate` (business) | `ToolHandler.validate → ValidationOutcome`, after core's schema check (R-85) | `ToolAdapterTest` | 2 |
| `Tool.operationKey` / write deduplication | `ToolHandler.operationKey`, null → canonical arguments | `ToolAdapterTest` | 3 |
| `ToolContext.idempotencyKey` | `ToolContext`, core's key unchanged | `ToolAdapterTest` | 1 |
| `Schema` / `toJsonSchema()` | `inputSchemaJson`, the declared subset, path-named rejections | `SchemaSubsetTest`, `ToolRegistryHandleTest` | 13 |
| `EventSink.emit` (suspend) | bounded `Channel(64)` + `nextEvent()` pull, or `EventSink.onEvent` push | `EventDeliveryTest` | 4, 20 |
| `ModelEvent.TextDelta` ordering | single drain per run, core order | `EventDeliveryTest` | 4 |
| run cancellation | `RunHandle.cancel()` / Swift task cancellation → `CANCELLED` | `SessionHandleLifecycleTest` | 5, 6, 7 |
| `CancellationException` in a WRITE `execute` → `Uncertain` | handshake preserves cancellation; late completion counted and ignored | `HostCallTest`, `ToolAdapterTest` | 8 |
| `RunResult.AwaitingConfirmation` / `ConfirmationDecision` | `PendingConfirmation` + `startResume(ConfirmationDecision)` | `RunOutcomeMappingTest`, `PolicyAdapterTest` | 9 |
| `RunResult.RecoveryRequired`, `recover`, `reconcile` | `RecoveryRequest`, `startRecover`, `startReconcile`, `RecoveryResolution` | `RunOutcomeMappingTest` | 10 |
| `SessionStore` compare-and-set, `StoreFailure` | `SessionStoreHandler` + four completions, revision guard (R-89) | `StoreAdapterTest` | 11 |
| session state persistence / recreation | `stateJson` owned by the facade, handler stores bytes | `StoreAdapterTest` | 12 |
| adapter-reserved tool names (`ask_user`) | `ModelAdapterHandle.reservedToolNames`, checked in `createSession` | `AdapterHandleTest` | 13 |
| session lifetime | `OPEN → CLOSING → CLOSED` admission, handle-owned coroutines | `SessionHandleLifecycleTest` | 14 |
| wall deadline vs a slow sink | half-wall stall bound (R-92), detach, `sinkDetached` | `EventDeliveryTest` | 15 |
| a collector that walks away | `releaseEvents()`; the run is not cancelled and a parked read ends at once (R-111) | `EventDeliveryTest` | 16 |
| `RunResult` (terminal) | `CompletableDeferred` apart from the buffer, synthesised `RUN_FINISHED` | `EventDeliveryTest`, `RunOutcomeMappingTest` | 17 |
| `ModelAdapter.generate(): Flow<ModelEvent>` | `ModelAdapterHandler` + acknowledged single-sender `ModelEmitter` | `EmitterTest`, `AdapterHandleTest` | 18 |
| every core enum (`RunOutcomeKind`, `ToolKind`, …) | Kotlin `enum class` → Swift enum with `.unknown` + parity | none (the parity claim is Swift-only) | 19 |
| `SessionSnapshot` / `StateFlow` | `SnapshotObserver` collecting core's `StateFlow` directly (conflated by nature), admitted like an operation (R-112), `Subscription`; the Swift `AsyncStream` keeps the newest value only (R-113) | `SnapshotMappingTest`, `SessionHandleLifecycleTest` | 12, 14 |
| `Policy.decide` | `PolicyHandler.startDecide` + `DecisionCompletion` | `PolicyAdapterTest` | 9 |

## What was tested, on what

Toolchain, as printed by `swift/PizcoSwift/build.sh` on the implementer's machine — every row
below comes out of that script's `== toolchain` block and its deployment-target probe, except the
Kotlin version, which is `gradle/libs.versions.toml`:

| | |
|---|---|
| Xcode | 26.4 (17E192) |
| Swift | 6.3 (swiftlang-6.3.0.123.5) |
| Host | macOS 26.3 (25D125), arm64 — `sw_vers` |
| iOS Simulator | iPhone 16, iOS 18.4 — xcodebuild's first eligible destination for the package scheme (the machine also carries 18.6, 26.0, 26.3 and 26.4 runtimes, which the scheme did not select) |
| Deployment targets | `macos-arm64` minos 14.0, `ios-arm64` minos 17.0, `ios-arm64-simulator` minos 17.0 — read back from each linked slice's `LC_BUILD_VERSION`, verified with `otool -l` on the framework and `xcrun vtool -show-build` on the extracted archive member, the framework being a static archive `vtool` cannot read in place (R-80 verified them that way in task 1) |
| Kotlin / Gradle | Gradle 9.7.1 and JDK 21 from `./gradlew --version`; Kotlin 2.4.10 from `gradle/libs.versions.toml` |

The 2026-09-14 maintainer run passed all 36 Swift tests in 5 suites on each destination,
including all four live-subset tests with zero skips, against local Ollama `qwen3.8:27b-mlx`
(MLX nvfp4). The live cancellation check waited for a model delta before cancelling (R-114).
Formatting, JVM tests, Kotlin facade tests on macOS and iOS Simulator, and both header checks
also passed. Commands, source revision, model digest, result excerpts and artifact checks are
recorded in [the evidence report](../evidence/2026-09-14-apple-live.md).

[Self-hosted CI run 34834999329](https://github.com/wiyarmir/pizco/actions/runs/34834999329)
passed at `3010a72`, including the Swift consumer and probe steps. That run precedes the
additional live cancellation assertion; the maintainer run exercises it.

Labels, which the evidence does not outgrow:

- **Session recreation, not process death.** Item 12 drops the `Session`, builds a new one with the
  same id over the same file store, and asserts a contiguous revision chain. Nothing here kills a
  process. Process-death recovery is milestone 3.3.
- **iOS Simulator / macOS, never device.** The consumer suite runs on `platform=macOS` and on an
  iPhone simulator. No physical device was involved; 3.3 owns device evidence.
- **Live evidence uses a locally served model.** All four checks passed on macOS and iOS
  Simulator through Ktor Darwin. This demonstrates compatibility, not embedded inference or
  model reliability. Unconfigured runs still report the live tests as skipped.

## Known limits

- **`hostCallbackFailure` is unreachable from Swift** (R-107, open). The Swift sink type is
  non-throwing, and a probe raising `NSException` from inside a sink aborted the test process with
  signal 6 — Kotlin/Native's default foreign-exception mode. A throwing sink stays a Kotlin-side
  test. Closing the gap needs `EventSink.onEvent` to return a failure the bridge can read; it is a
  roadmap follow-up and an exported-API change.
- **`swift test` has no warnings-as-errors.** `SwiftSetting.treatAllWarnings(as:)` is unavailable at
  swift-tools-version 6.0, so the setting lives in `build.sh`'s xcodebuild invocations (R-99). A
  bare `swift test` is therefore weaker than CI.
- **Two live sessions sharing one registry or adapter** report late completions on whichever bound
  the counter last (R-86). Core serialises runs, so runs never overlap, but `open`/`reconcile` can:
  each operation binds its counter on admission and puts the previous binding back when it finishes,
  so an overlapping operation cannot steal another's increments. What is left is a completion that
  arrives **after** the operation that caused it finished: it is counted on whichever operation is
  current at that moment, or dropped when none is. No facade mechanism can attribute it, because the
  bridge learns of it only when the host calls back.
- **`ToolResultKind` and `PolicyOutcomeKind` are exported and unused** by any facade signature
  (R-88). The Swift package mirrors and parity-tests them but consumes neither.
- **Swift Export migration.** The facade's shapes are export-clean by construction — no generics,
  no context parameters, no `Either`, no value classes on the boundary — so a later switch from the
  classic Objective-C export to Swift Export should be a packaging change rather than an API
  change. It is not attempted while Swift Export is Alpha.

## Consequences

- There is **one** Kotlin artifact. Determinism in consumer tests comes from `PizcoScripted`, pure
  Swift implementing the exported host-adapter interface, so no test-only framework is shipped or
  built.
- The export boundary is now a reviewed file. Widening it is a diff to `exported-symbols.txt` that
  a reviewer sees, and the header check fails loudly — never silently — when Kotlin/Native changes
  what it emits.
- `pizco-core`, `pizco-testing` and `pizco-model-http` are unchanged by this milestone. Every
  place where core's behaviour differed from the spec was recorded as a ruling and the **facade**
  moved (R-83, R-85, R-87, R-89, R-92, R-95, R-104).
- Every host extension point is a start/completion/token handshake. That is more verbose than a
  `suspend` method, and it is what makes cancellation and late completions expressible at all from
  a language with no coroutines.
- CI now builds an XCFramework and runs xcodebuild twice per push, on a self-hosted macOS runner.
  It cannot run on a hosted Linux runner.

## Commands

Run on the implementer's machine at the head of `m3-1-swift-facade`, all exit 0:

```
./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test \
  macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test
swift/PizcoSwift/build.sh
spikes/swift-probe/run.sh
git diff --exit-code -- spikes/swift-probe/direct-probe.log
swift/PizcoSwift/release.sh
```

`build.sh` prints the toolchain rows above, the deployment targets read back from each linked
slice, the product-based linkage proof for each destination,
and each destination's skipped count — the live subset, reported as skipped.
