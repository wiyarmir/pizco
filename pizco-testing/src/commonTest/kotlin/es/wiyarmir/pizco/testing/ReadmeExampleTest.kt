package es.wiyarmir.pizco.testing

import arrow.core.getOrElse
import arrow.core.raise.Raise
import arrow.core.raise.context.ensure
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Compiles and runs the exact usage example published in the project README. Keep this test and the
 * README snippet in sync: if this test changes shape, update README.md to match.
 */
class ReadmeExampleTest {
  @Serializable data class GreetInput(val name: String)

  @Serializable data class GreetOutput(val greeting: String)

  class GreetTool : Tool<GreetInput, GreetOutput> {
    override val name = "greet"
    override val version = 1
    override val description = "Greets a person by name."
    override val inputSerializer = GreetInput.serializer()
    override val outputSerializer = GreetOutput.serializer()
    override val inputSchema = Schema.Obj(properties = mapOf("name" to Schema.Str(maxLength = 100)))

    context(_: Raise<ToolFailure>)
    override suspend fun execute(input: GreetInput, context: ToolContext): GreetOutput {
      ensure(input.name.isNotBlank()) {
        ToolFailure.Failure("empty_name", "name must not be blank")
      }
      return GreetOutput("Hello, ${input.name}!")
    }
  }

  @Test
  fun readmeExampleCompletes() = runTest {
    val tools = ToolRegistry.build { add(GreetTool()) }

    val adapter =
      ScriptedModelAdapter(
        listOf(
          ScriptedModelAdapter.call("greet", buildJsonObject { put("name", "Ada") }),
          ScriptedModelAdapter.text("Done!"),
        )
      )

    val config =
      SessionConfig(
        adapter = adapter,
        tools = tools,
        instructions = "You can greet people by name.",
      )
    val session = Session(SessionId("demo"), config)

    session.open().getOrElse { failure -> error("could not open session: $failure") }

    val result = session.send("Please greet Ada")

    when (result) {
      is RunResult.Completed -> assertEquals("Done!", result.text)
      is RunResult.AwaitingInput -> error("model asked a question: ${result.question}")
      is RunResult.AwaitingConfirmation -> error("run paused for confirmation")
      is RunResult.Exhausted -> error("budget exhausted: ${result.limit}")
      is RunResult.Failed -> error("run failed: ${result.failure}")
      is RunResult.RecoveryRequired -> {
        // Never reached by this scripted example (the tool never leaves an unresolved WRITE) -
        // this mirrors the README's `session.recover(result.action.key, ...)` snippet so that
        // expression is compile-checked against the real Session.recover signature.
        session.recover(result.action.key, RecoveryResolution.DidNotHappen("unreachable"))
        error("recovery required for action ${result.action.actionId}")
      }
      is RunResult.Busy -> error("session was busy")
    }

    assertIs<RunResult.Completed>(result)
  }
}
