# Pizco

Pizco is a small, embeddable Kotlin Multiplatform library for adding AI capabilities to existing applications through a controlled set of domain actions. Android and iOS are the first delivery targets. The same orchestration, tool definitions, and execution policies must also work on JVM backends and the web.

**Status: milestone 1.2 — core alpha with replay-safe recovery; no remote or local model adapters yet.**

## Modules

- `pizco-core` — the core runtime and public API.
- `pizco-testing` — testing utilities built on top of `pizco-core`.

## Usage

```kotlin
@Serializable
data class GreetInput(val name: String)

@Serializable
data class GreetOutput(val greeting: String)

class GreetTool : Tool<GreetInput, GreetOutput> {
    override val name = "greet"
    override val version = 1
    override val description = "Greets a person by name."
    override val inputSerializer = GreetInput.serializer()
    override val outputSerializer = GreetOutput.serializer()
    override val inputSchema = Schema.Obj(properties = mapOf("name" to Schema.Str(maxLength = 100)))

    context(_: Raise<ToolFailure>)
    override suspend fun execute(input: GreetInput, context: ToolContext): GreetOutput {
        ensure(input.name.isNotBlank()) { ToolFailure.Failure("empty_name", "name must not be blank") }
        return GreetOutput("Hello, ${input.name}!")
    }
}

val tools = ToolRegistry.build { add(GreetTool()) }

val adapter = ScriptedModelAdapter(
    listOf(
        ScriptedModelAdapter.call("greet", buildJsonObject { put("name", "Ada") }),
        ScriptedModelAdapter.text("Done!"),
    ),
)

val config = SessionConfig(adapter = adapter, tools = tools, instructions = "You can greet people by name.")
val session = Session(SessionId("demo"), config)

val snapshot = session.open().getOrElse { failure -> error("could not open session: $failure") }

when (val result = session.send("Please greet Ada")) {
    is RunResult.Completed -> println(result.text)
    is RunResult.AwaitingInput -> TODO("show ${result.question} to the user")
    is RunResult.AwaitingConfirmation ->
        TODO("ask the user to approve ${result.pending.actionKey}: ${result.pending.prompt}")
    is RunResult.Exhausted -> TODO("hit budget limit ${result.limit}")
    is RunResult.Failed -> TODO("handle ${result.failure}")
    is RunResult.RecoveryRequired ->
        TODO("resolve ${result.action.key} via session.recover(result.action.key, ...)")
    is RunResult.Busy -> TODO("another run is already active")
}
```

`ScriptedModelAdapter` is a real dependency-free model adapter shipped in `pizco-testing`, useful
for tests and prototyping before a live model adapter is available. An equivalent snippet is
compiled and run in
[`ReadmeExampleTest`](pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/ReadmeExampleTest.kt).

See [`docs/decisions/0002-core-execution-contract.md`](docs/decisions/0002-core-execution-contract.md)
for the execution contract (one action per turn, the three validation checks, READ/WRITE tool
kinds, idempotency and dedupe, confirmation, cancellation, and reopen normalisation) and
[`docs/schema-subset.md`](docs/schema-subset.md) for the argument schema subset.

## Error codes

Stable, model-facing codes produced by the runtime itself (tools may define their own additional
codes on their `ToolFailure.Failure` (raised by tools) / `ToolOutcome.Failure` (persisted in the
transcript)).

### `es.wiyarmir.pizco.ErrorCodes` — action rejections (`Message.ToolResult` failures)

| Constant | Value | Meaning |
| --- | --- | --- |
| `TOOL_NOT_AVAILABLE` | `tool_not_available` | The named tool is not registered, or not in the current turn's allowed set. |
| `SCHEMA_INVALID` | `schema_invalid` | Arguments failed wire/schema validation (`SchemaValidator`). |
| `DECODE_FAILED` | `decode_failed` | Arguments passed schema validation but failed typed deserialization. |
| `INVALID_ARGUMENTS` | `invalid_arguments` | Arguments decoded but failed `Tool.validate`. |
| `DENIED` | `denied` | `ExecutionPolicy.decide` returned `Deny`, or a confirmation's TTL expired before it was resolved. |
| `DENIED_BY_USER` | `denied_by_user` | A pending confirmation was rejected by the host/user. |
| `ARGUMENTS_TOO_LARGE` | `arguments_too_large` | Encoded arguments exceeded `Budgets.maxArgumentBytes`. |
| `RESULT_TOO_LARGE` | `result_too_large` | Encoded tool result exceeded `Budgets.maxToolResultBytes` — the WRITE tool's side effect still committed (see [Operation identity and replay safety](#operation-identity-and-replay-safety) below). |
| `TOOL_ERROR` | `tool_error` | A READ tool raised `ToolFailure.Failure(tool_error)` or threw during execution, or the host resolved a `RecoveryRequired` run with `recover(DidNotHappen(...))`. |
| `UNRESOLVED_WRITE` | `unresolved_write` | A WRITE action was rejected because a previous attempt at the same operation has an unresolved outcome (`Started`/`Uncertain`) that a host has not yet reconciled; zero tool invocations. See [Reconciling unresolved writes](#reconciling-unresolved-writes). |
| `INTERRUPTED` | `interrupted` | The runtime interrupted this action (cancellation, deadline, host failure or reopen) before it produced a result; the model may retry (`RetryHint.LATER`). |

A model response with more than one action, or any other protocol-invalid output, is not a
rejected action / `Message.ToolResult` at all — it is a *repair* (the model is regenerated with a `repairHint`, and
nothing is persisted). If repairs keep recurring, `Budgets.maxRepairs` is exhausted and the run
ends as `RunResult.Exhausted(BudgetLimit.REPAIRS)`, not a `Failure`/`Failed` code.

### `es.wiyarmir.pizco.runtime.FailureCodes` — run-level `RunResult.Failed` codes

| Constant | Value | Meaning |
| --- | --- | --- |
| `MODEL_ERROR` | `model_error` | The adapter emitted `ModelEvent.Failed` or its flow threw. |
| `ADAPTER_UNSUPPORTED` | `adapter_unsupported` | The adapter's declared capabilities don't meet what the run requires. |
| `STORE_CONFLICT` | `store_conflict` | A concurrent writer won a compare-and-set race against the session store. |
| `STORE_ERROR` | `store_error` | The session store failed unexpectedly (not a version/format issue). |
| `STORE_INCOMPATIBLE_FORMAT` | `store_incompatible_format` | The store holds a session encoded with a `formatVersion` this build doesn't understand (`StoreFailure.IncompatibleFormat`). `Session.open()` returns `Left(StoreFailure.IncompatibleFormat)` for the same condition. |
| `INVALID_RESUME` | `invalid_resume` | `send()` was called on a paused session; or `resume()`/`recover()` found no matching pending action, or was called with a decision/`actionKey` that does not target the pending action; or the Approve path's revalidation (tool version, schema, decode) failed. A tampered/stale `resume()`/`recover()` call (no pending action found, or it doesn't match the recorded one) fails closed and leaves the session paused; the Approve-path revalidation failures instead end the run and clear `activeRun`, same as any other `Failed`. |
| `RECOVERY_ABORTED` | `recovery_aborted` | The host resolved a `RecoveryRequired` run with `RecoveryResolution.Abort`. |
| `HOST_ERROR` | `host_error` | A host-supplied callback (`ExecutionPolicy`, `ContextSelector`, `EventSink`, ...) threw an unexpected non-fatal `Throwable`. If the run was still active, it is folded best-effort into session history the same as any other terminal `Failed`; if the run had already paused (`AwaitingConfirmation`/`RecoveryRequired`), the pause is preserved and `resume()`/`recover()` still work. Per Arrow's non-fatal semantics, only `CancellationException`, `InterruptedException`, `LinkageError`, and JVM `VirtualMachineError`s (`OutOfMemoryError`, `StackOverflowError`, ...) — and, on the JVM, `ThreadDeath` — propagate unchanged instead of becoming `host_error`; every other throwable is caught here. |

### Action record status codes

`FailureCodes.CONFIRMATION_EXPIRED` is not a `RunResult.Failed` code: it is used as the `code` on
an `ActionStatus.Rejected` action record when a pending confirmation's TTL elapses before it is
resolved. That rejection feeds the model a `Message.ToolResult` `Failure(ErrorCodes.DENIED,
"confirmation expired", RetryHint.LATER)`, and the loop continues — the run does not stop.
Rejecting a resumed confirmation via policy re-check (`policy.decide` returning `Deny` on
`Approve`) similarly records `ActionStatus.Rejected(ErrorCodes.DENIED, ...)` and feeds back
`Failure(ErrorCodes.DENIED, ..., RetryHint.NEVER)` without stopping the run.

## Error model

`pizco-core` reports errors as typed values, not exceptions: tools raise `ToolFailure` under a
`context(_: Raise<ToolFailure>)`, the tool registry raises `DecodeFailure`, session stores raise
`StoreFailure`, and a model adapter's terminal `ModelEvent.Failed` carries a `ModelFailure`. The
engine's own turn-by-turn control flow is an explicit `Step` result (`Continue`/`Stop(result)`)
rather than a `Raise` early-exit channel or a signal exception. See
[`docs/decisions/0003-typed-errors-with-arrow.md`](docs/decisions/0003-typed-errors-with-arrow.md)
for the full decision record, including which exceptions still exist (coroutine cancellation,
`require`/`check` for programmer errors, and Arrow `catch` boundaries) and the hazards of mixing
`Raise` with broad exception handling.

### Tool authoring

Use `raise`/`ensure` for expected typed failures and Arrow's `catch` to translate unexpected
non-fatal exceptions when your tool needs a specific error code. `catch` preserves cancellation
and fatal exceptions automatically; no manual cancellation filter is needed. For example, inside
`execute`:

```kotlin
import arrow.core.raise.catch
import arrow.core.raise.context.raise

val response = catch({ client.fetch() }) { error ->
  raise(ToolFailure.Failure("fetch_failed", error.message.orEmpty()))
}
```

Otherwise, let exceptions propagate: the registry already converts unexpected non-fatal
exceptions into `ToolFailure.Failure` for READ tools or `ToolFailure.Uncertain` for WRITE tools.
For a WRITE, only report an ordinary failure when you know the mutation did not commit; an
exception after dispatch may leave its outcome uncertain.

Resource cleanup belongs in `use` (for a compatible closeable) or `try`/`finally`, so it runs on
success, typed failure, exception, and cancellation alike:

```kotlin
val handle = openHandle(input)
try {
  return handle.run()
} finally {
  handle.close() // non-suspending cleanup
}
```

Arrow's `catch` handler is not a cancellation-cleanup hook: cancellation bypasses it. Suspending
cleanup needs a bounded `NonCancellable` region, as used by the runtime's recovery bookkeeping.

Use `either` to materialize typed failures as values, `recover` to handle them, and `withError`
to map them into an enclosing `Raise` scope. `withError` does not resolve that outer scope.
Arrow's safe `catch` composes with `Raise` directly; it does not require an intervening `either`.
If a manual broad catch is necessary, call `Throwable.nonFatalOrThrow()` before translating the
exception rather than maintaining your own cancellation/fatal-exception filter.

See [ADR 0003](docs/decisions/0003-typed-errors-with-arrow.md#design-rule-cancellation-and-typed-failures)
for runtime-specific cancellation handling, and Arrow's
[`catch`](https://apidocs.arrow-kt.io/arrow-core/arrow.core.raise/catch.html),
[`nonFatalOrThrow`](https://apidocs.arrow-kt.io/arrow-exception-utils/arrow.core/non-fatal-or-throw.html),
and [typed-error guide](https://arrow-kt.io/learn/typed-errors/working-with-typed-errors/)
for the public error-handling APIs.

## Operation identity and replay safety

A WRITE tool's idempotency key is `"$toolName@$toolVersion:" + key`, where `key` is
`Tool.operationKey(input)` when the tool supplies one, else the canonical arguments JSON. Model
call ids never participate in identity. A record is only reused for dedupe once it is `committed`
(the tool returned normally); an unresolved outcome (`Started`/`Uncertain`, e.g. left behind by a
crash, an abort, or a deadline mid-execution) is a **replay barrier**: a later request for the same
operation is rejected with `ErrorCodes.UNRESOLVED_WRITE` rather than either replaying the mutation
or running it again. See
[`docs/decisions/0004-operation-identity-and-replay-barriers.md`](docs/decisions/0004-operation-identity-and-replay-barriers.md)
for the full identity rules and the dedupe/barrier decision table.

This idempotency key is separate from `ActionKey`, the runtime-owned durable identity every
`ActionRecord` carries so a host's approvals, recoveries and reconciliations address one
unambiguous record even across runs and provider call-id reuse. A host reads the key it needs to
act on off the pausing result — `RunResult.AwaitingConfirmation.pending.actionKey` for
`Approve`/`Reject`, `RunResult.RecoveryRequired.action.key` for `recover()` — never from the model's
own call id. See
[Durable action identity](docs/decisions/0004-operation-identity-and-replay-barriers.md#durable-action-identity)
in ADR 0004.

## Deadlines

`Budgets.wallDeadline` bounds the whole run, not just the gaps between engine steps: every
suspending host boundary (model generation, `ExecutionPolicy`, `EventSink.emit`, and tool
execution) is individually wrapped so a single hanging call cannot hold the run lock past the
deadline. A timeout during generation, policy, a sink, or a READ tool ends the run as
`RunResult.Exhausted(BudgetLimit.WALL_DEADLINE)`. A timeout **during a WRITE tool's execution**
does not: because the mutation may or may not have committed, it is treated exactly like an
uncertain tool failure — the action is recorded `Uncertain`, and the run becomes
`RunResult.RecoveryRequired`, requiring an explicit `recover()`/`reconcile()` before the barrier
lifts. `Budgets.cleanupDeadline` separately bounds every terminal or best-effort boundary that runs
after the run has already decided its outcome, so a hung store or sink cannot block your own
cancellation (or a terminal result) from completing: the best-effort cleanup persist
(`persistBestEffort`, used on cancellation and host failure), the terminal archive CAS in
`persistFinalOrFail`, and the two terminal `RunFinished` event emissions. Resolving that barrier —
`recover(Succeeded/DidNotHappen)` — is persisted under `cleanupDeadline` too, regardless of how much
wall budget remains: it is only *further* model/tool work that the wall deadline still governs. A
confirmation rejection on `resume()` (expiry, `Reject`, or a `Deny` from the resume-time policy
recheck) is persisted the same way, for the same reason.

## Reconciling unresolved writes

A WRITE left `Started`/`Uncertain` by a run that already finished — one your own `recover()` call
never got a chance to resolve, for example because the process restarted first — stays a replay
barrier in `SessionState.completedActions` until a host reconciles it, even with no active run:

```kotlin
session.reconcile(actionKey, RecoveryResolution.Succeeded(verifiedOutput))
// or: session.reconcile(actionKey, RecoveryResolution.DidNotHappen("verified: nothing committed"))
```

This returns `Either<ReconcileFailure, SessionSnapshot>` (`NotFound`, `NotUnresolved`, `Busy`, or
`Store`), rewrites only the one record whose durable `ActionKey` matches — never a lookalike record
that merely shares a provider call id — without touching the transcript, and unblocks any later
request for the same operation. Use `Session.recover(actionKey, resolution)` instead while the
owning run is still active or paused; `reconcile()` is for a barrier left behind after the run
itself is gone.

`SessionState.lastRun: RunSummary?` retains the outcome (`RunOutcome`, usage, failure code/message)
of the most recently finished run after `activeRun` is cleared, so a host can read what happened
without subscribing to events.

Both `recover()` and `reconcile()` durably record a resolution even when the run's wall budget is
already exhausted (R-46): a WRITE that timed out has, by definition, no remaining wall time left, so
resolving it must not depend on any being left.

## Target support

| Target | pizco-core | pizco-testing |
| --- | --- | --- |
| JVM | ✅ | ✅ |
| Android | ✅ host tests | ✅ host tests |
| iOS | ✅ simulator tests + device compile | ✅ simulator tests + device compile |
| JS (Node) | ✅ | ✅ |
| Wasm | deferred | deferred |

## Testing

The test strategy (layers, required sequence-coverage rows, and CI scope) lives in
[`docs/testing-strategy.md`](docs/testing-strategy.md). `pizco-testing` implements Layer 1
(deterministic runtime scenarios) with a scripted adapter, fake tools/stores/sinks, and a set of
barrier fixtures (`pizco-testing/.../testing/Barriers.kt`) — a single-use suspension point plus
tool, store, and sink wrappers that each pause at one of the strategy's six named ordering points
(a `Barrier`'s `arrive()` completes then suspends until `release()`) so a test can sequence a race
deterministically without sleeps. Barriers control *ordering* only; virtual-time advancement (for
deadline/timeout scenarios) comes from an injected `TestTimeSource`, frozen or advanced explicitly
by the test, not from the barriers themselves.

See `SequenceTest.kt` and `BudgetAndCancellationTest.kt` for examples of driving cancellation,
faults, and deadline timing through these fixtures under `runTest` virtual time.

## CI

CI runs on a `self-hosted` macOS runner and verifies every target with these exact Gradle tasks:

- `./gradlew ktfmtCheck`
- `./gradlew jvmTest`
- `./gradlew testAndroidHostTest`
- `./gradlew iosArm64MainKlibrary iosSimulatorArm64Test`
- `./gradlew jsNodeTest`

## Building

```
./gradlew check
```

Code style is enforced with [ktfmt](https://github.com/facebook/ktfmt) (Google style, 2-space
indent). Run `./gradlew ktfmtFormat` to reformat, or `./gradlew ktfmtCheck` to verify formatting
without changing files (this runs in CI).

## Inspiration

Pizco is heavily inspired by [Pi](https://github.com/earendil-works/pi), in particular the
separation its agent core draws between agent state and tool execution on one side and model
integration on the other. Pizco ports that shape to Kotlin Multiplatform for embedding in mobile
and backend applications; it is not API-compatible with Pi's JavaScript packages. Erik Hellman's
[dinner planner assistant](https://github.com/ErikHellman/dinner-planner-assistant) is the
architectural reference for the recipe example: builtin shell and file tools disabled, domain
tools supplied by the application, and aggregation done in code.

## License

Apache-2.0. See [LICENSE](LICENSE).
