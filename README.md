# Pizca

Pizca is a small, embeddable Kotlin Multiplatform library for adding AI capabilities to existing applications through a controlled set of domain actions. Android and iOS are the first delivery targets. The same orchestration, tool definitions, and execution policies must also work on JVM backends and the web.

**Status: milestone 1 (core alpha) — no remote or local model adapters yet.**

## Modules

- `pizca-core` — the core runtime and public API.
- `pizca-testing` — testing utilities built on top of `pizca-core`.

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

    override suspend fun execute(input: GreetInput, context: ToolContext): ToolResult<GreetOutput> =
        ToolResult.Success(GreetOutput("Hello, ${input.name}!"))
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

when (val result = session.send("Please greet Ada")) {
    is RunResult.Completed -> println(result.text)
    is RunResult.AwaitingInput -> TODO("show ${result.question} to the user")
    is RunResult.AwaitingConfirmation -> TODO("ask the user to approve ${result.pending.prompt}")
    is RunResult.Exhausted -> TODO("hit budget limit ${result.limit}")
    is RunResult.Failed -> TODO("handle ${result.failure}")
    is RunResult.RecoveryRequired -> TODO("resolve action ${result.action.actionId} via session.recover(...)")
    is RunResult.Busy -> TODO("another run is already active")
}
```

`ScriptedModelAdapter` is a real dependency-free model adapter shipped in `pizca-testing`, useful
for tests and prototyping before a live model adapter is available. This exact snippet is compiled
and run as part of the test suite; see
[`ReadmeExampleTest`](pizca-testing/src/commonTest/kotlin/eu/orellana/pizca/testing/ReadmeExampleTest.kt).

See [`docs/decisions/0002-core-execution-contract.md`](docs/decisions/0002-core-execution-contract.md)
for the execution contract (one action per turn, the three validation checks, READ/WRITE tool
kinds, idempotency and dedupe, confirmation, cancellation, and reopen normalisation) and
[`docs/schema-subset.md`](docs/schema-subset.md) for the argument schema subset.

## Error codes

Stable, model-facing codes produced by the runtime itself (tools may define their own additional
codes on their `ToolResult.Failure`/`ToolOutcome.Failure`).

### `eu.orellana.pizca.ErrorCodes` — action rejections (`Message.ToolResult` failures)

| Constant | Value | Meaning |
| --- | --- | --- |
| `TOOL_NOT_AVAILABLE` | `tool_not_available` | The named tool is not registered, or not in the current turn's allowed set. |
| `SCHEMA_INVALID` | `schema_invalid` | Arguments failed wire/schema validation (`SchemaValidator`). |
| `DECODE_FAILED` | `decode_failed` | Arguments passed schema validation but failed typed deserialization. |
| `INVALID_ARGUMENTS` | `invalid_arguments` | Arguments decoded but failed `Tool.validate`. |
| `DENIED` | `denied` | `ExecutionPolicy.decide` returned `Deny`. |
| `DENIED_BY_USER` | `denied_by_user` | A pending confirmation was rejected by the host/user. |
| `ARGUMENTS_TOO_LARGE` | `arguments_too_large` | Encoded arguments exceeded `Budgets.maxArgumentBytes`. |
| `RESULT_TOO_LARGE` | `result_too_large` | Encoded tool result exceeded `Budgets.maxToolResultBytes`. |
| `TOOL_ERROR` | `tool_error` | A READ tool threw during execution. |
| `BATCH_REJECTED` | `batch_rejected` | The model proposed more than one action in a turn (batch mode is not yet supported). |

### `eu.orellana.pizca.runtime.FailureCodes` — run-level `RunResult.Failed`/error codes

| Constant | Value | Meaning |
| --- | --- | --- |
| `MODEL_ERROR` | `model_error` | The model adapter threw a non-retryable `ModelException`. |
| `MODEL_PROTOCOL` | `model_protocol` | The model produced protocol-invalid output beyond `maxRepairs`. |
| `ADAPTER_UNSUPPORTED` | `adapter_unsupported` | The adapter's declared capabilities don't meet what the run requires. |
| `STORE_CONFLICT` | `store_conflict` | A concurrent writer won a compare-and-set race against the session store. |
| `STORE_ERROR` | `store_error` | The session store failed unexpectedly (not a version/format issue). |
| `INVALID_RESUME` | `invalid_resume` | A `resume()`/`recover()` call did not match the recorded pending action; the session stays paused. |
| `CONFIRMATION_EXPIRED` | `confirmation_expired` | A pending confirmation's TTL elapsed before it was resolved. |
| `RECOVERY_ABORTED` | `recovery_aborted` | The host resolved a `RecoveryRequired` run with `RecoveryResolution.Abort`. |

## Target support

| Target | pizca-core | pizca-testing |
| --- | --- | --- |
| JVM | ✅ | ✅ |
| Android | ✅ host tests | ✅ host tests |
| iOS | ✅ simulator tests + device compile | ✅ simulator tests + device compile |
| JS (Node) | ✅ | ✅ |
| Wasm | deferred | deferred |

## CI

CI runs on `macos-latest` (self-hosted) and verifies every target with these exact Gradle tasks:

- `./gradlew jvmTest`
- `./gradlew testAndroidHostTest`
- `./gradlew iosArm64MainKlibrary iosSimulatorArm64Test`
- `./gradlew jsNodeTest`

## Building

```
./gradlew check
```

## License

Apache-2.0. See [LICENSE](LICENSE).
