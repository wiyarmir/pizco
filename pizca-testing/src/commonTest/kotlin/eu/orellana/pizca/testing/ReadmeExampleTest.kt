package eu.orellana.pizca.testing

import eu.orellana.pizca.SessionId
import eu.orellana.pizca.runtime.RunResult
import eu.orellana.pizca.runtime.Session
import eu.orellana.pizca.runtime.SessionConfig
import eu.orellana.pizca.schema.Schema
import eu.orellana.pizca.tool.Tool
import eu.orellana.pizca.tool.ToolContext
import eu.orellana.pizca.tool.ToolRegistry
import eu.orellana.pizca.tool.ToolResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Compiles and runs the exact usage example published in the project README. Keep this test and
 * the README snippet in sync: if this test changes shape, update README.md to match.
 */
class ReadmeExampleTest {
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

    @Test
    fun readmeExampleCompletes() = runTest {
        val tools = ToolRegistry.build { add(GreetTool()) }

        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedModelAdapter.call("greet", buildJsonObject { put("name", "Ada") }),
                    ScriptedModelAdapter.text("Done!"),
                ),
            )

        val config =
            SessionConfig(
                adapter = adapter,
                tools = tools,
                instructions = "You can greet people by name.",
            )
        val session = Session(SessionId("demo"), config)

        val result = session.send("Please greet Ada")

        when (result) {
            is RunResult.Completed -> assertEquals("Done!", result.text)
            is RunResult.AwaitingInput -> error("model asked a question: ${result.question}")
            is RunResult.AwaitingConfirmation -> error("run paused for confirmation")
            is RunResult.Exhausted -> error("budget exhausted: ${result.limit}")
            is RunResult.Failed -> error("run failed: ${result.failure}")
            is RunResult.RecoveryRequired -> error("recovery required for action ${result.action.actionId}")
            is RunResult.Busy -> error("session was busy")
        }

        assertIs<RunResult.Completed>(result)
    }
}
