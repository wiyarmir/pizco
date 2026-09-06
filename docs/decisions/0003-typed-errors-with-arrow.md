# 0003: Typed errors with Arrow

- Status: Accepted
- Date: 2026-09-06

## Context

The maintainer directed a shift away from exception-based control flow: "too much throwing;
arrow-kt with context parameters" (R-24). Before this change, `pizca-core`'s public API and
internal engine used exceptions as the primary error-signalling mechanism:

- `RunFinishedSignal` — a private exception thrown to unwind `TurnEngine`'s turn loop to its
  terminal `RunResult`.
- `ModelException` — thrown by `ModelAdapter.generate`'s flow to signal a non-retryable model
  failure.
- `IncompatibleSessionFormatException` — thrown by `SessionStore.load`/`compareAndSet` when a
  persisted session's `formatVersion` did not match what the running build understands.
- `FaultInjectedException` — thrown by the testing module's `FaultInjectingSessionStore` to
  simulate store failures.
- 55 `throw`/`try`/`catch` sites across `pizca-core`/`pizca-testing` commonMain at commit
  `494eb35` (the pre-refactor baseline), the large majority in `TurnEngine.kt`, mixing genuine
  control flow
  (the signal exception), typed-error propagation (`ModelException`,
  `IncompatibleSessionFormatException`), and ad hoc `catch (e: Exception)` boundaries.

After the refactor (Tasks 1-5 of this plan), the grep gate
`grep -rn "throw \|catch (\|Exception(" pizca-core/src/commonMain pizca-testing/src/commonMain`
returns only the cancellation handlers:

```
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:144:        } catch (e: CancellationException) {
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:148:            throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:200:        } catch (e: CancellationException) {
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:204:            throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:243:        } catch (e: CancellationException) {
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:247:            throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:330:        } catch (e: CancellationException) {
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:331:            if (e is RaiseCancellationException) throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:334:            throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:423:        } catch (e: CancellationException) {
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:427:            if (e is RaiseCancellationException) throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:433:            throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:661:            } catch (e: CancellationException) {
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:666:                if (e is RaiseCancellationException) throw e
pizca-core/src/commonMain/kotlin/es/wiyarmir/pizca/runtime/TurnEngine.kt:696:                throw e
```

No `Exception(` construction sites remain in `commonMain` at all; every remaining hit is a
`CancellationException` handler, several of which additionally guard against Arrow's own
cancellation-shaped raise (see Hazards below). `require` calls (duplicate tool registration) do
not match this grep pattern and are covered separately (see "What stays an exception").

## Decision

### Four error channels

Errors are now typed values raised or emitted through one of four channels, one per module
boundary:

1. **`ToolFailure`** (`es.wiyarmir.pizca.tool`) — raised by `Tool.execute` under
   `context(_: Raise<ToolFailure>)`. `ToolFailure.Failure(code, message, retry)` for an ordinary
   business failure; `ToolFailure.Uncertain(message)` when a WRITE tool cannot tell whether its
   side effect committed.
2. **`DecodeFailure`** (`es.wiyarmir.pizca.tool`) — raised by `RegisteredTool.decode` under
   `context(_: Raise<DecodeFailure>)`. `Malformed(message)` when the serializer itself failed;
   `Invalid(message)` when `Tool.validate` returned `ValidationResult.Invalid`.
3. **`StoreFailure`** (`es.wiyarmir.pizca.session`) — raised by `SessionStore.load`/
   `compareAndSet` under `context(_: Raise<StoreFailure>)`. `IncompatibleFormat(found, expected)`,
   `Conflict(current)`, `Io(message, cause)`.
4. **`ModelFailure`** (`es.wiyarmir.pizca.model`) — not raised but *emitted*, as the payload of
   the terminal `ModelEvent.Failed(failure)` event from `ModelAdapter.generate`'s `Flow`. A flow
   that throws a non-fatal exception instead of emitting `Failed` is treated by the runtime the
   same as if it had emitted `Failed(MODEL_ERROR, cause = e)`.

`RegisteredTool.execute` additionally raises `ToolFailure` (not `DecodeFailure`): it runs an
already-decoded input and, per house style, converts an unexpected non-fatal throwable from
`Tool.execute` into `ToolFailure.Failure(TOOL_ERROR, ...)` for a READ tool or `ToolFailure.Uncertain`
for a WRITE tool via Arrow's `catch`.

`TurnEngine`'s own termination path is a fifth, engine-internal channel: **`Raise<RunResult>`**.
Every internal function that can end the run declares `context(_: Raise<RunResult>)`; `finish(result)`
persists the terminal state and then `raise(result)`. The turn loop itself is
`recover({ loop() }) { terminal: RunResult -> terminal }`, where `loop(): Nothing` runs until a
`raise` unwinds it. This replaces the old `RunFinishedSignal` private exception with the same
raise-based control flow used everywhere else in the codebase, rather than a bespoke exception
type.

### House style (binding, unchanged from the plan's Global Constraints)

- Context parameter form `context(_: Raise<E>)` on functions that can fail; never a `Raise<E>`
  receiver parameter and never an `Either` return type on a hot-path internal function.
- `raise`, `ensure`, `ensureNotNull`, and `bind` are imported from `arrow.core.raise.context` (the
  context-parameter overloads), not the plain `arrow.core.raise` receiver overloads.
- `either { }` / `recover` / `fold` are used only at module boundaries: a public API that returns
  `Either` (`Session.open()`), or the engine's own top-level loop (`recover({ loop() }) { ... }`).
  Internal engine functions consume `Raise<StoreFailure>`/`Raise<ToolFailure>`/etc. directly
  through the ambient `Raise<RunResult>` context (via `recover`/`withError`), never by wrapping
  each call in its own `either { }`. The one exception is `loadOrCreateSessionState` (shared by
  `Session.open()` and `TurnEngine`), which still uses `either { }.fold` internally to branch on a
  `StoreFailure.Conflict` from its own create-if-absent write — a TODO for a later cleanup pass
  rather than a deliberate second pattern.
- Exception wrapping at a boundary is always `catch({ block() }) { e -> raise(mapped(e)) }` from
  `arrow.core.raise.catch`, never a manual `try`/`catch` that re-raises.
- Every error *channel* (`ToolFailure`, `DecodeFailure`, `StoreFailure`) is a `sealed interface` of
  `data class`/`data object` variants, except `ModelFailure` and `RunFailure`, which are plain
  `data class`es (a single-shape payload, not a closed set of variants to `when` over). No error
  type is a `class` extending `Throwable`/`Exception`.

### What stays an exception

Per R-25, three things remain exceptions rather than typed values:

1. **Coroutine cancellation.** `CancellationException` (and its subtypes) must continue to
   propagate unchanged; catching it broadly and not rethrowing would break structured concurrency.
2. **`require`** for construction-time programmer errors — e.g. `ToolRegistry.Builder.add`
   rejecting a duplicate tool name. This is a precondition violation, not a runtime failure a
   caller is expected to recover from.
3. **Arrow `catch` boundaries with non-fatal semantics.** At each module boundary
   (`RegisteredToolImpl.decode`/`execute`, `InMemorySessionStore`'s JSON decode, `Session`'s
   host-callback wrapper, `TurnEngine`'s entry points), an unexpected non-fatal `Throwable` thrown
   by tool code, store code, or a host-supplied callback is caught exactly once via Arrow's
   `catch` and converted into the boundary's typed failure (`ToolFailure.Failure`/`Uncertain`,
   `StoreFailure.Io`, `RunResult.Failed(HOST_ERROR)`). It is never rethrown as-is past that
   boundary.

## Hazards

**(a) `Raise` unwinds via `RaiseCancellationException`.** Arrow's `raise` is implemented by
throwing `RaiseCancellationException`, which is itself a `CancellationException` subclass. Any
`catch (e: CancellationException)` block sitting between a `raise` call and its `recover`/`either`
boundary will intercept it unless it explicitly re-throws. `TurnEngine`'s cancellation handlers
therefore guard with:

```kotlin
} catch (e: CancellationException) {
    if (e is RaiseCancellationException) throw e
    // ... genuine-cancellation handling ...
    throw e
}
```

annotated `@OptIn(DelicateRaiseApi::class)` at the containing class, because inspecting
`RaiseCancellationException` directly is a delicate/internal Arrow API. Every cancellation handler
in `TurnEngine.kt` that sits inside a `Raise` scope carries this guard; the guard is unnecessary
(and absent) at the three outermost `catch (e: CancellationException)` blocks — one each in
`send`, `resume`, and `recover` — that wrap the already-`recover`-bounded loop, because no `raise`
can be in flight there.

**(b) Broad exception handling inside host-supplied code can swallow a raise.** The same hazard
applies to any `Tool.execute` implementation or `EventSink` that the engine calls while a `Raise`
is ambient: a broad `catch (e: CancellationException)` or `catch (e: Exception)`/`catch (e:
Throwable)` written inside that host code can intercept an in-flight `RaiseCancellationException`
meant for the engine's own `Raise<RunResult>`/`Raise<ToolFailure>` scope, silently discarding the
raise instead of letting it propagate. The rule, restated in the README's "Tool authoring"
section: **never catch `CancellationException` or `Throwable` broadly inside `Tool.execute` or an
`EventSink`; use `catch` from Arrow (which has correct non-fatal/cancellation semantics) or simply
let the exception propagate.**

## Consequences

- **Host surface.** `Session.send`/`resume`/`recover` are unchanged in shape: they still return a
  plain `RunResult` (never `Either`), so a host consuming this library from Kotlin does not need
  to understand `Raise`/context parameters to drive a run. `Session.open()` is the one exception
  (R-26): it returns `Either<StoreFailure, SessionSnapshot>`, so a host must unwrap it (`fold`,
  `getOrElse`, or `when` on `Either.Left`/`Right`) once per session before starting a run.
- **Swift facade note.** Kotlin context parameters and `Raise` are Kotlin-compiler-only
  constructs — they do not export to Objective-C/Swift via the Kotlin/Native interop layer. A
  future Swift consumption facade (deferred past milestone 1, per ADR 0002's Deferred section)
  will need to wrap every `Raise`-based entry point with `either { }` internally and expose plain
  `Result`-shaped or throwing Swift-friendly types at the facade boundary; `Tool` implementations
  written in Swift cannot implement `context(_: Raise<ToolFailure>)` directly and will need an
  adapter that turns a Swift-facing callback contract (e.g. returning an enum or throwing a Swift
  error) into a `raise` call on the Kotlin side.
- Tool and store authors get a closed, exhaustive `sealed interface` to `when` over instead of
  guessing which exception types a dependency might throw.
- The engine's turn loop is easier to reason about: `loop(): Nothing` under `Raise<RunResult>`
  makes "this function only ever ends by producing a `RunResult`" a type-checked invariant instead
  of a convention enforced by code review.

## Alternatives considered

- **Keep exceptions.** Rejected: this is exactly what R-24 directs away from. Exceptions do not
  give an exhaustive `when`, make "did I handle every failure mode" unverifiable by the compiler,
  and forced ad hoc `catch (e: Exception)` boundaries that risked catching more than intended (as
  seen in the pre-refactor `TurnEngine`).
- **`kotlin.Result`.** Rejected: `Result` erases the failure type to `Throwable`, so it does not
  give the exhaustive, typed failure surface this refactor is for; it also still boxes failures as
  exceptions internally, which does not remove the underlying throw/catch machinery.
- **`Either` return types everywhere.** Rejected for hot-path internal functions (Tool execution,
  store access, per-turn engine steps): threading `Either` through every internal call means
  manual `.bind()`/`.flatMap()` chains or nested `either { }` blocks at every call site, which is
  exactly the boilerplate `Raise` with context parameters exists to avoid. `Either` is used only
  at the four points called out above where a genuine module boundary or public API return type
  needs a concrete value (not an ambient context) to hand back to the caller.
