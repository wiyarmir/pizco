# Pizco

Pizco is a small, embeddable Kotlin Multiplatform library for adding AI capabilities to existing applications through a controlled set of domain actions. Android and iOS are the first delivery targets. The same orchestration, tool definitions, and execution policies must also work on JVM backends and the web.

**Status: milestone 1 (core alpha) — no remote or local model adapters yet.**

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
        TODO("ask the user to approve ${result.pending.actionId}: ${result.pending.prompt}")
    is RunResult.Exhausted -> TODO("hit budget limit ${result.limit}")
    is RunResult.Failed -> TODO("handle ${result.failure}")
    is RunResult.RecoveryRequired ->
        TODO("resolve ${result.action.actionId} via session.recover(result.action.actionId, ...)")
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
| `RESULT_TOO_LARGE` | `result_too_large` | Encoded tool result exceeded `Budgets.maxToolResultBytes`. |
| `TOOL_ERROR` | `tool_error` | A READ tool raised `ToolFailure.Failure(tool_error)` or threw during execution, or the host resolved a `RecoveryRequired` run with `recover(DidNotHappen(...))`. |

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
| `INVALID_RESUME` | `invalid_resume` | `send()` was called on a paused session; or `resume()`/`recover()` found no matching pending action, or was called with a decision/`actionId` that does not target the pending action; or the Approve path's revalidation (tool version, schema, decode) failed. A tampered/stale `resume()`/`recover()` call (no pending action found, or it doesn't match the recorded one) fails closed and leaves the session paused; the Approve-path revalidation failures instead end the run and clear `activeRun`, same as any other `Failed`. |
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
engine itself terminates a run through a `Raise<RunResult>` early-exit channel rather than a
signal exception. See
[`docs/decisions/0003-typed-errors-with-arrow.md`](docs/decisions/0003-typed-errors-with-arrow.md)
for the full decision record, including which exceptions still exist (coroutine cancellation,
`require`/`check` for programmer errors, and Arrow `catch` boundaries) and the hazards of mixing
`Raise` with broad exception handling.

### Tool authoring

Never catch `CancellationException` or `Throwable` broadly inside `Tool.execute` or an
`EventSink`: Arrow's `raise` unwinds through a `RaiseCancellationException` (a
`CancellationException` subclass), so a broad `catch (e: CancellationException)` or
`catch (e: Exception)` inside your tool or sink can silently swallow a raise meant for the engine.
Use Arrow's `catch` (which rethrows non-fatal-but-cancellation-flavoured exceptions correctly) or
simply let exceptions propagate — the registry already converts an unexpected non-fatal throwable
from `Tool.execute` into `ToolFailure.Failure`/`ToolFailure.Uncertain` for you.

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
barrier fixtures (`pizco-testing/.../testing/Barriers.kt`) for pausing at the strategy's six named
ordering points without sleeps:

- `Barrier` — a single-use suspension point: `arrive()` completes `arrived` then suspends until
  `release()`; releasing before arrival leaves a permit so the next `arrive()` returns immediately.
- `BarrierTool` — wraps a `RecordingTool` with `beforeExecute`, `afterDomainCommit` (triggered by
  the tool's own behaviour lambda calling `domainCommitted()`), and `beforeReturn`.
- `BarrierStore` — wraps a `SessionStore`; `beforePersist(predicate)`/`afterPersist(predicate)`
  gate the first `compareAndSet` whose new state matches the predicate.
- `BarrierSink` — wraps an `EventSink`; `beforeEvent(predicate)` gates the first matching event.

See `SequenceTest.kt` and `BudgetAndCancellationTest.kt` for examples of driving cancellation,
faults, and clock advancement through these barriers under `runTest` virtual time.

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
