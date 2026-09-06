package es.wiyarmir.pizca.testing

import app.cash.turbine.test
import es.wiyarmir.pizca.model.FinishReason
import es.wiyarmir.pizca.model.GenerationLimits
import es.wiyarmir.pizca.model.ModelEvent
import es.wiyarmir.pizca.model.ModelException
import es.wiyarmir.pizca.model.ModelRequest
import es.wiyarmir.pizca.model.ModelResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull

private fun request(instructions: String = "instructions") =
    ModelRequest(instructions = instructions, messages = emptyList(), tools = emptyList(), limits = GenerationLimits())

class ScriptedModelAdapterTest {
    @Test
    fun respondWithDeltasEmitsTextDeltasThenComplete() = runTest {
        val response = ModelResponse("hello", finishReason = FinishReason.STOP)
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Respond(response, deltas = listOf("he", "llo"))))

        adapter.generate(request()).test {
            assertEquals(ModelEvent.TextDelta("he"), awaitItem())
            assertEquals(ModelEvent.TextDelta("llo"), awaitItem())
            assertEquals(ModelEvent.Complete(response), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun failEmitsDeltasThenThrows() = runTest {
        val exception = ModelException("boom", "boom happened")
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Fail(exception, afterDeltas = listOf("partial"))))

        adapter.generate(request()).test {
            assertEquals(ModelEvent.TextDelta("partial"), awaitItem())
            val thrown = awaitError()
            assertIs<ModelException>(thrown)
            assertEquals("boom", thrown.code)
        }
    }

    @Test
    fun malformedCompletesWithoutCompleteEvent() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Malformed(deltas = listOf("{\"partial"))))

        adapter.generate(request()).test {
            assertEquals(ModelEvent.TextDelta("{\"partial"), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun hangCancelsCleanlyOnTimeout() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Hang))
        var completedNormally = false

        val result =
            withTimeoutOrNull(100) {
                adapter.generate(request()).collect { }
                completedNormally = true
            }

        assertNull(result)
        assertFalse(completedNormally)
    }

    @Test
    fun dynamicStepSeesTheRequest() = runTest {
        var seen: ModelRequest? = null
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedStep.Dynamic { req ->
                        seen = req
                        ScriptedModelAdapter.text("dynamic response")
                    },
                ),
            )
        val req = request(instructions = "dynamic instructions")

        adapter.generate(req).test {
            assertEquals(ModelEvent.Complete(ModelResponse("dynamic response", finishReason = FinishReason.STOP)), awaitItem())
            awaitComplete()
        }

        assertEquals(req, seen)
    }

    @Test
    fun exhaustingTheScriptThrowsScriptExhausted() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("only step")))

        adapter.generate(request()).test {
            awaitItem()
            awaitComplete()
        }
        assertFalse(adapter.exhausted)

        lateinit var thrown: Throwable
        adapter.generate(request()).test {
            thrown = awaitError()
        }
        val exception = assertIs<ModelException>(thrown)
        assertEquals("script_exhausted", exception.code)
        assertTrue(adapter.exhausted)
    }

    @Test
    fun requestsRecordsAllReceivedRequests() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("a"), ScriptedModelAdapter.text("b")))
        val first = request(instructions = "first")
        val second = request(instructions = "second")

        adapter.generate(first).test { awaitItem(); awaitComplete() }
        adapter.generate(second).test { awaitItem(); awaitComplete() }

        assertEquals(listOf(first, second), adapter.requests)
    }
}
