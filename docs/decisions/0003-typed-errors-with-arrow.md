# 0003: Typed errors with Arrow

- Status: Accepted
- Date: 2026-09-06

## Context

The maintainer directed a shift away from exception-based control flow: "too much throwing;
arrow-kt with context parameters" (R-24). Before this change, `pizco-core`'s public API and
internal engine used exceptions as the primary error-signalling mechanism:

- `RunFinishedSignal` — a private exception thrown to unwind `TurnEngine`'s turn loop to its
  terminal `RunResult`.
- `ModelException` — thrown by `ModelAdapter.generate`'s flow to signal a non-retryable model
  failure.
- `IncompatibleSessionFormatException` — thrown by `SessionStore.load`/`compareAndSet` when a
  persisted session's `formatVersion` did not match what the running build understands.
- `FaultInjectedException` — thrown by the testing module's `FaultInjectingSessionStore` to
  simulate store failures.
- 60 `throw`/`catch`/exception-construction sites across `pizco-core`/`pizco-testing` commonMain
  at commit `494eb35` (43 of them in `TurnEngine.kt`), mixing genuine control flow
  (the signal exception), typed-error propagation (`ModelException`,
  `IncompatibleSessionFormatException`), and ad hoc `catch (e: Exception)` boundaries.

After the refactor (Tasks 1-5 of this plan), the grep gate
`grep -rn "throw \|catch (\|Exception(" pizco-core/src/commonMain pizco-testing/src/commonMain`
returns only cancellation handlers:

```
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:183:    } catch (e: CancellationException) {
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:187:      throw e
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:242:    } catch (e: CancellationException) {
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:246:      throw e
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:297:    } catch (e: CancellationException) {
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:301:      throw e
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:515:    } catch (e: CancellationException) {
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:518:      throw e
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:738:    } catch (e: CancellationException) {
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:744:      throw e
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:1259:      } catch (e: CancellationException) {
pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/runtime/TurnEngine.kt:1333:        throw e
```

No `Exception(` construction sites remain in `commonMain` at all; every remaining hit is a plain
`CancellationException` handler that rethrows. The `RaiseCancellationException`/`DelicateRaiseApi`
guards that used to sit inside several of these handlers are gone — see "`Raise<RunResult>` replaced
by `Step`" below; a handler no longer needs to distinguish an in-flight `raise` from a genuine
cancellation because the engine's own termination no longer unwinds via `raise` at all. `require`
calls (duplicate tool registration) do not match this grep pattern and are covered separately (see
"What stays an exception").

## Decision

### Design rule: cancellation and typed failures

Use Arrow's public error-handling APIs rather than inspecting how a logical failure is implemented:

- **(a)** Do not inspect `RaiseCancellationException` or opt into `DelicateRaiseApi` in tools,
  stores, or orchestration code. Compose typed failures with `bind`, `withError`, `either`, and
  `recover`; use Arrow's `catch` for exception translation.
- **(b)** Normal completion and pauses are explicit `Step` values (`Step.Continue`/
  `Step.Stop(result)`). `Raise` represents typed tool/store/decode failures, not successful
  termination of the turn loop.
- **(c)** `either` materializes a typed failure as `Either`; `recover` handles a typed failure.
  `withError` transforms a typed error into an enclosing `Raise` scope — it does **not** resolve
  that scope. A recovery handler can also propagate an error into an outer scope. Do not assume
  that using either of those combinators automatically removes every ambient typed failure.
- **(d)** Use `arrow.core.raise.catch` or `Either.catch` to handle unexpected non-fatal exceptions.
  These helpers propagate cancellation and fatal exceptions automatically and compose safely
  with an unresolved `Raise` scope. If a manual broad catch is necessary, call
  `Throwable.nonFatalOrThrow()` before translating the exception. Do not hand-maintain a list of
  cancellation or fatal exception types.

Resource cleanup is separate from exception translation. Prefer `use` for compatible closeables
or `try`/`finally` for non-suspending cleanup on every exit, including typed failure and cancellation.
Arrow's `catch` deliberately does not run its handler for cancellation. Suspending cleanup must be
bounded and run under `NonCancellable` where needed.

The engine additionally needs cancellation-specific bookkeeping to preserve unresolved writes.
Its explicit cancellation handlers serve that purpose, not exception filtering. At these
boundaries, handle the local tool/store failures before cancellation-specific bookkeeping and
rethrow cancellation unchanged. The following schematic assumes `recordFailure` returns normally
and does not raise into an outer scope:

```kotlin
try {
  recover({ tool.execute(input, context) }) { failure ->
    recordFailure(failure)
  }
} catch (e: CancellationException) {
  cleanup() // bounded best-effort bookkeeping under NonCancellable
  throw e
}
```

This engine-specific nesting is not a requirement for ordinary Arrow `catch` or resource cleanup.
See Arrow's [typed-error guide](https://arrow-kt.io/learn/typed-errors/working-with-typed-errors/),
[`catch`](https://apidocs.arrow-kt.io/arrow-core/arrow.core.raise/catch.html), and
[`nonFatalOrThrow`](https://apidocs.arrow-kt.io/arrow-exception-utils/arrow.core/non-fatal-or-throw.html).

### Four error channels

Errors are now typed values raised or emitted through one of four channels, one per module
boundary:

1. **`ToolFailure`** (`es.wiyarmir.pizco.tool`) — raised by `Tool.execute` under
   `context(_: Raise<ToolFailure>)`. `ToolFailure.Failure(code, message, retry)` for an ordinary
   business failure; `ToolFailure.Uncertain(message)` when a WRITE tool cannot tell whether its
   side effect committed.
2. **`DecodeFailure`** (`es.wiyarmir.pizco.tool`) — raised by `RegisteredTool.decode` under
   `context(_: Raise<DecodeFailure>)`. `Malformed(message)` when the serializer itself failed;
   `Invalid(message)` when `Tool.validate` returned `ValidationResult.Invalid`.
3. **`StoreFailure`** (`es.wiyarmir.pizco.session`) — raised by `SessionStore.load`/
   `compareAndSet` under `context(_: Raise<StoreFailure>)`. `IncompatibleFormat(found, expected)`,
   `Conflict(current)`, `Io(message, cause)`.
4. **`ModelFailure`** (`es.wiyarmir.pizco.model`) — not raised but *emitted*, as the payload of
   the terminal `ModelEvent.Failed(failure)` event from `ModelAdapter.generate`'s `Flow`. A flow
   that throws a non-fatal exception instead of emitting `Failed` is treated by the runtime the
   same as if it had emitted `Failed(MODEL_ERROR, cause = e)`.

`RegisteredTool.execute` additionally raises `ToolFailure` (not `DecodeFailure`): it runs an
already-decoded input and, per house style, converts an unexpected non-fatal throwable from
`Tool.execute` into `ToolFailure.Failure(TOOL_ERROR, ...)` for a READ tool or `ToolFailure.Uncertain`
for a WRITE tool via Arrow's `catch`.

`TurnEngine`'s own termination path is **not** a `Raise` channel. It was, briefly, in the first cut
of this refactor (`context(_: Raise<RunResult>)` on every internal function that could end the run,
with `finish(result)` calling `raise(result)` and the turn loop `recover({ loop() }) { terminal ->
terminal }`), but milestone 1.2's PR review flagged the resulting hazard: because `raise` itself
unwinds via `RaiseCancellationException` (a `CancellationException` subclass, see Hazards below),
every one of the engine's own cancellation handlers had to distinguish "a raise is in flight" from
"the coroutine was genuinely cancelled" by inspecting `RaiseCancellationException` directly — a
delicate, Arrow-internal API (`@OptIn(DelicateRaiseApi::class)`) — before deciding whether to
rethrow. That guard was the smell, not just an inconvenience: getting it wrong in either direction
either swallows a real cancellation or corrupts an in-flight raise. ADR 0004 replaces
`Raise<RunResult>` with an explicit `internal sealed interface Step { Continue; Stop(result) }`
returned directly by every function that can end a run; `finish(result)` now returns
`Step.Stop(result)` instead of raising, and the loop is a plain `when` over `Step`, not a `recover`
boundary. `Raise` remains exactly where it always did for genuine typed failures — `Raise<StoreFailure>`
on the raw persist helper, `Raise<ToolFailure>`/`Raise<DecodeFailure>` on the tool path — it is only
the engine's own control-flow-shaped "how does this turn end" question that moved off `Raise`. See
ADR 0004 for the full `Step`/`RunStateTransitions` design.

### House style (binding, unchanged from the plan's Global Constraints)

- Context parameter form `context(_: Raise<E>)` on functions that can fail. `Either` and `Raise`
  are not banned outright on internal functions — ADR 0004 softens the original blanket rule to
  **choose the representation that makes each boundary clear**: a function whose only job is "fail
  with one of these typed errors" takes `context(_: Raise<E>)`; a function whose job is "decide how
  this unit of work ends" (the engine's own per-turn control flow) is better served by an explicit
  result type it returns directly (`Step`, see below) than by threading that decision through an
  ambient `Raise` context that also has to coexist with cancellation. The `Session.reconcile`/
  `Session.open()` public API and `Session.reconcile`'s own internal `either { }` block are the
  concrete precedent for the latter: an `Either` return value at a boundary, not a hot-path
  internal `Raise` scope.
- `raise`, `ensure`, `ensureNotNull`, and `bind` are imported from `arrow.core.raise.context` (the
  context-parameter overloads), not the plain `arrow.core.raise` receiver overloads.
- `either { }` / `recover` / `fold` are used at module boundaries: a public API that returns
  `Either` (`Session.open()`, `Session.reconcile()`), or wrapping a single typed-failure-raising
  call site (`recover({ persist(...) }) { f -> ... }`). The engine's own turn-to-turn control flow
  is no longer a `Raise` boundary at all (see "`Raise<RunResult>` replaced by `Step`" above) —
  internal engine functions consume `Raise<StoreFailure>`/`Raise<ToolFailure>`/`Raise<DecodeFailure>`
  by wrapping each fallible call with `recover`/`catch` at its own call site and converting the
  result to a `Step` directly, never by threading one ambient `Raise` context through the whole
  turn.
- Prefer `catch({ block() }) { e -> raise(mapped(e)) }` from `arrow.core.raise.catch` for
  exception translation at a boundary. A necessary manual broad catch must use
  `nonFatalOrThrow()` before translating; it must not duplicate Arrow's exception filtering.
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

**Historical note: why `Raise<RunResult>` was replaced.** Arrow's `raise` is implemented by
throwing `RaiseCancellationException`, itself a `CancellationException` subclass — an internal
detail of Arrow's implementation that, per rule (d) above, no Pizco code depends on today. When the
engine's own success/pause outcome briefly travelled through `Raise<RunResult>` (see
"`Raise<RunResult>` replaced by `Step`" above), every cancellation handler in `TurnEngine.kt` had
to recognise Arrow's internal exception type — guarding with
`if (e is RaiseCancellationException) throw e`, `@OptIn(DelicateRaiseApi::class)` — before its
genuine-cancellation handling, or risk silently swallowing an in-flight `raise` meant for the
engine's own `recover`/`either` boundary. ADR 0004's `Step` result removed the need entirely: with
no `Raise<RunResult>` scope ambient during the turn loop, every `catch (e: CancellationException)`
in `TurnEngine.kt` now only ever sees a genuine cancellation, and nothing in engine code needs to
inspect `RaiseCancellationException` or opt into `DelicateRaiseApi`.

**The actual hazard is swallowing control flow.** A broad Kotlin `catch` placed between a
`raise` and its handler can intercept the logical failure. Use Arrow's `catch` for translation;
it lets that failure reach its handler without depending on Arrow internals. A `finally` block
for resource release is valid inside a `Raise` scope. Cleanup must not replace the original
failure or cancellation with an unrelated exception.

The engine's cancellation-specific handlers resolve their local typed failures first, as described
above, so logical failures do not trigger cancellation bookkeeping. Replacing those handlers with
Arrow's `catch` would skip the bookkeeping on cancellation.

**Event sinks do not receive a `Raise` context from Pizco.** They still use the same non-fatal
exception handling and resource cleanup rules; cancellation must propagate. A sink may use typed
errors internally without exposing them through the `EventSink` API.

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
- The engine's turn loop is easier to reason about with an explicit `Step` result (ADR 0004) than it
  was under `Raise<RunResult>`: "this function only ever ends by producing a `RunResult`" is still a
  type-checked invariant (every path returns `Step`), without needing every cancellation handler in
  the file to also reason about `RaiseCancellationException`.

## Alternatives considered

- **Keep exceptions.** Rejected: this is exactly what R-24 directs away from. Exceptions do not
  give an exhaustive `when`, make "did I handle every failure mode" unverifiable by the compiler,
  and forced ad hoc `catch (e: Exception)` boundaries that risked catching more than intended (as
  seen in the pre-refactor `TurnEngine`).
- **`kotlin.Result`.** Rejected: `Result` erases the failure type to `Throwable`, so it does not
  give the exhaustive, typed failure surface this refactor is for; it also still boxes failures as
  exceptions internally, which does not remove the underlying throw/catch machinery.
- **`Either` return types everywhere.** Rejected as a blanket rule for hot-path internal functions
  (tool execution, store access, per-turn engine steps): threading `Either` through every internal
  call means manual `.bind()`/`.flatMap()` chains or nested `either { }` blocks at every call site,
  which is exactly the boilerplate `Raise` with context parameters exists to avoid. This is now a
  default, not an absolute ban, per "choose the representation that makes each boundary clear"
  above — `Session.reconcile()`'s own body is an `either { }` block precisely because that function
  *is* a module boundary. `Either` is used only
  at the four points called out above where a genuine module boundary or public API return type
  needs a concrete value (not an ambient context) to hand back to the caller.
