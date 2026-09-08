# Getting started

This example uses `pizco-core` and `pizco-testing` from this repository. It defines a greeting
tool and runs a session with predefined model responses. The session calls are suspending; run
them from a coroutine owned by your application. For complete imports and an executable version,
see [ReadmeExampleTest](../pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/ReadmeExampleTest.kt).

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

`ScriptedModelAdapter` ships in `pizco-testing` and needs no model service or API key.
The example above is exercised by
[`ReadmeExampleTest`](../pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/ReadmeExampleTest.kt).

See [`docs/decisions/0002-core-execution-contract.md`](decisions/0002-core-execution-contract.md)
for the execution contract (one action per turn, the three validation checks, READ/WRITE tool
kinds, idempotency and dedupe, confirmation, cancellation, and reopen normalisation) and
[`docs/schema-subset.md`](schema-subset.md) for the argument schema subset.

