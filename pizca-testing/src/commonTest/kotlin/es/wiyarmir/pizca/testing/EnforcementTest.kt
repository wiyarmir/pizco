package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.ActionRequest
import es.wiyarmir.pizca.ErrorCodes
import es.wiyarmir.pizca.Message
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.ToolOutcome
import es.wiyarmir.pizca.model.ModelAdapter
import es.wiyarmir.pizca.model.ModelCapabilities
import es.wiyarmir.pizca.model.ModelEvent
import es.wiyarmir.pizca.model.ModelFailure
import es.wiyarmir.pizca.model.ModelIdentity
import es.wiyarmir.pizca.model.ModelRequest
import es.wiyarmir.pizca.policy.AllowAllPolicy
import es.wiyarmir.pizca.policy.ExecutionPolicy
import es.wiyarmir.pizca.policy.PolicyContext
import es.wiyarmir.pizca.policy.PolicyDecision
import es.wiyarmir.pizca.policy.ValidatedAction
import es.wiyarmir.pizca.runtime.FailureCodes
import es.wiyarmir.pizca.runtime.RunEvent
import es.wiyarmir.pizca.runtime.RunResult
import es.wiyarmir.pizca.runtime.Session
import es.wiyarmir.pizca.runtime.SessionConfig
import es.wiyarmir.pizca.schema.Schema
import es.wiyarmir.pizca.session.InMemorySessionStore
import es.wiyarmir.pizca.tool.ToolKind
import es.wiyarmir.pizca.tool.ToolRegistry
import arrow.core.raise.context.raise
import es.wiyarmir.pizca.tool.ToolFailure
import es.wiyarmir.pizca.tool.ValidationResult
import es.wiyarmir.pizca.budget.BudgetLimit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest

class EnforcementTest {
    private fun session(
        adapter: ModelAdapter,
        tools: ToolRegistry = ToolRegistry.build {},
        policy: ExecutionPolicy = AllowAllPolicy,
    ): Session =
        Session(
            SessionId("session-1"),
            SessionConfig(
                adapter = adapter,
                tools = tools,
                instructions = "be nice",
                policy = policy,
                store = InMemorySessionStore(),
            ),
        )

    private fun rejectionEvent(recorder: EventRecorder): RunEvent.ActionRejected =
        recorder.ofType<RunEvent.ActionRejected>().single()

    private fun toolResultFailureCode(sess: Session): String {
        val outcome = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single().outcome
        return assertIs<ToolOutcome.Failure>(outcome).code
    }

    // ---- unknown tool ---------------------------------------------------------------------

    @Test
    fun unknownToolNameRejectsWithToolNotAvailable() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedModelAdapter.call("ghost", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done")),
            )
        val recorder = EventRecorder()
        val sess = session(adapter, registry)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.TOOL_NOT_AVAILABLE, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.TOOL_NOT_AVAILABLE, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- hidden by allowedTools -------------------------------------------------------------

    @Test
    fun toolHiddenByAllowedToolsRejectsWithToolNotAvailable() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val policy =
            object : ExecutionPolicy {
                override suspend fun allowedTools(context: PolicyContext, registered: Set<String>): Set<String> = emptySet()
            }
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done")),
            )
        val recorder = EventRecorder()
        val sess = session(adapter, registry, policy)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.TOOL_NOT_AVAILABLE, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.TOOL_NOT_AVAILABLE, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertTrue(adapter.requests.first().tools.isEmpty())
        assertIs<RunResult.Completed>(result)
    }

    // ---- schema invalid -----------------------------------------------------------------

    @Test
    fun schemaInvalidWrongTypeRejects() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val badArgs = buildJsonObject { put("text", 5) }
        val adapter =
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", badArgs, id = "a1"), ScriptedModelAdapter.text("done")))
        val recorder = EventRecorder()
        val sess = session(adapter, registry)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.SCHEMA_INVALID, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.SCHEMA_INVALID, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    @Test
    fun schemaInvalidUnknownPropertyRejects() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val badArgs = buildJsonObject { put("text", "x"); put("extra", 1) }
        val adapter =
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", badArgs, id = "a1"), ScriptedModelAdapter.text("done")))
        val recorder = EventRecorder()
        val sess = session(adapter, registry)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.SCHEMA_INVALID, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.SCHEMA_INVALID, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- typed validation failure -----------------------------------------------------------

    @Test
    fun typedValidationFailureRejectsWithInvalidArguments() = runTest {
        val tool =
            RecordingTool(
                name = "echo",
                inputSerializer = EchoInput.serializer(),
                outputSerializer = EchoOutput.serializer(),
                inputSchema = ECHO_SCHEMA,
                validator = { input -> if (input.text == "bad") ValidationResult.Invalid("bad value") else ValidationResult.Valid },
                behaviour = { i, _ -> EchoOutput(i.text) },
            )
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedModelAdapter.call("echo", echoArgs("bad"), id = "a1"), ScriptedModelAdapter.text("done")),
            )
        val recorder = EventRecorder()
        val sess = session(adapter, registry)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.INVALID_ARGUMENTS, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.INVALID_ARGUMENTS, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- decode failure -----------------------------------------------------------------

    @Serializable
    private data class MismatchedInput(val text: Int)

    @Test
    fun decodeFailureRejectsWithDecodeFailed() = runTest {
        val tool =
            RecordingTool(
                name = "mismatch",
                inputSerializer = MismatchedInput.serializer(),
                outputSerializer = EchoOutput.serializer(),
                inputSchema = Schema.Obj(mapOf("text" to Schema.Str())),
                behaviour = { i, _ -> EchoOutput(i.text.toString()) },
            )
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedModelAdapter.call("mismatch", echoArgs("abc"), id = "a1"), ScriptedModelAdapter.text("done")),
            )
        val recorder = EventRecorder()
        val sess = session(adapter, registry)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.DECODE_FAILED, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.DECODE_FAILED, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- policy deny ----------------------------------------------------------------------

    @Test
    fun policyDenyRejectsWithDeniedAndDecideCalledOnce() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        var decideCalls = 0
        val policy =
            object : ExecutionPolicy {
                override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision {
                    decideCalls++
                    return PolicyDecision.Deny("no")
                }
            }
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done")),
            )
        val recorder = EventRecorder()
        val sess = session(adapter, registry, policy)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.DENIED, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.DENIED, toolResultFailureCode(sess))
        assertEquals(1, decideCalls)
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- state changes between generation and execution --------------------------------------

    @Test
    fun stateChangeBetweenGenerationAndExecutionIsCaughtAsDenied() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val policy =
            object : ExecutionPolicy {
                var allowed: Boolean = true

                override suspend fun allowedTools(context: PolicyContext, registered: Set<String>): Set<String> =
                    if (allowed) registered else emptySet()

                override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
                    if (allowed) PolicyDecision.Allow else PolicyDecision.Deny("state changed since generation")
            }
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedStep.Dynamic { _ ->
                        policy.allowed = false
                        ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1")
                    },
                    ScriptedModelAdapter.text("done"),
                ),
            )
        val recorder = EventRecorder()
        val sess = session(adapter, registry, policy)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.DENIED, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.DENIED, toolResultFailureCode(sess))
        assertTrue(adapter.requests.first().tools.isNotEmpty())
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- oversized arguments --------------------------------------------------------------

    @Test
    fun oversizedArgumentsRejectWithArgumentsTooLarge() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val bigArgs = echoArgs("x".repeat(20_000))
        val adapter =
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", bigArgs, id = "a1"), ScriptedModelAdapter.text("done")))
        val recorder = EventRecorder()
        val sess = session(adapter, registry)
        val result = sess.send("hi", recorder)

        assertEquals(ErrorCodes.ARGUMENTS_TOO_LARGE, rejectionEvent(recorder).code)
        assertEquals(ErrorCodes.ARGUMENTS_TOO_LARGE, toolResultFailureCode(sess))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- batch of two actions -------------------------------------------------------------

    @Test
    fun batchOfTwoActionsTriggersRepairThenSucceeds() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedModelAdapter.calls(
                        ActionRequest(ActionId("a1"), "echo", echoArgs("x")),
                        ActionRequest(ActionId("a2"), "echo", echoArgs("y")),
                    ),
                    ScriptedModelAdapter.text("done"),
                ),
            )
        val recorder = EventRecorder()
        val result = session(adapter, registry).send("hi", recorder)

        val repair = recorder.ofType<RunEvent.RepairRequested>().single()
        assertTrue(repair.reason.contains("batch"))
        assertEquals(0, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    @Test
    fun batchTwiceExhaustsRepairs() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        fun batch() =
            ScriptedModelAdapter.calls(
                ActionRequest(ActionId("a1"), "echo", echoArgs("x")),
                ActionRequest(ActionId("a2"), "echo", echoArgs("y")),
            )
        val adapter = ScriptedModelAdapter(listOf(batch(), batch()))
        val result = session(adapter, registry).send("hi")

        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(BudgetLimit.REPAIRS, exhausted.limit)
        assertEquals(2, adapter.requests.size)
        assertEquals(0, tool.invocationCount)
    }

    // ---- truncated (LENGTH) -----------------------------------------------------------------

    @Test
    fun truncatedRepairsThenSucceeds() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.truncated("cut off"), ScriptedModelAdapter.text("done")))
        val recorder = EventRecorder()
        val result = session(adapter).send("hi", recorder)

        val repair = recorder.ofType<RunEvent.RepairRequested>().single()
        assertEquals("truncated", repair.reason)
        assertIs<RunResult.Completed>(result)
    }

    @Test
    fun truncatedTwiceExhaustsRepairs() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.truncated("cut off"), ScriptedModelAdapter.truncated("cut off again")))
        val result = session(adapter, registry).send("hi")

        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(BudgetLimit.REPAIRS, exhausted.limit)
        assertEquals(2, adapter.requests.size)
        assertEquals(0, tool.invocationCount)
    }

    // ---- malformed stream -------------------------------------------------------------------

    @Test
    fun malformedRepairsThenSucceeds() = runTest {
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Malformed(), ScriptedModelAdapter.text("done")))
        val recorder = EventRecorder()
        val result = session(adapter).send("hi", recorder)

        val repair = recorder.ofType<RunEvent.RepairRequested>().single()
        assertEquals("missing completion", repair.reason)
        assertIs<RunResult.Completed>(result)
    }

    @Test
    fun malformedTwiceExhaustsRepairs() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Malformed(), ScriptedStep.Malformed()))
        val result = session(adapter, registry).send("hi")

        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(BudgetLimit.REPAIRS, exhausted.limit)
        assertEquals(2, adapter.requests.size)
        assertEquals(0, tool.invocationCount)
    }

    // ---- duplicate action id across turns ----------------------------------------------------

    @Test
    fun duplicateActionIdAcrossTurnsTriggersRepair() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(
                listOf(
                    ScriptedModelAdapter.call("echo", echoArgs("x"), id = "dup"),
                    ScriptedModelAdapter.call("echo", echoArgs("x"), id = "dup"),
                    ScriptedModelAdapter.text("done"),
                ),
            )
        val recorder = EventRecorder()
        val result = session(adapter, registry).send("hi", recorder)

        val repair = recorder.ofType<RunEvent.RepairRequested>().single()
        assertTrue(repair.reason.contains("duplicate"))
        assertEquals(1, tool.invocationCount)
        assertIs<RunResult.Completed>(result)
    }

    // ---- model exception ------------------------------------------------------------------

    @Test
    fun modelFailureYieldsFailedWithModelError() = runTest {
        val cause = RuntimeException("boom")
        val failure = ModelFailure("boom", "boom", cause = cause)
        val adapter = ScriptedModelAdapter(listOf(ScriptedStep.Fail(failure)))
        val result = session(adapter).send("hi")

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.MODEL_ERROR, failed.failure.code)
        assertTrue(failed.failure.cause === cause)
    }

    // ---- model adapter flow throws (not a ModelEvent.Failed) -------------------------------

    @Test
    fun modelAdapterFlowThrowingYieldsFailedWithModelErrorAndOriginalCause() = runTest {
        val thrown = IllegalStateException("kaboom")
        val throwingAdapter =
            object : ModelAdapter {
                override val identity = ModelIdentity("throwing")
                override val capabilities = ModelCapabilities(structuredActions = true, streaming = true)

                override fun generate(request: ModelRequest): Flow<ModelEvent> = flow { throw thrown }
            }
        val result = session(throwingAdapter).send("hi")

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.MODEL_ERROR, failed.failure.code)
        assertTrue(failed.failure.cause === thrown)
    }

    // ---- adapter unsupported ----------------------------------------------------------------

    @Test
    fun adapterUnsupportedYieldsFailedAndZeroRequests() = runTest {
        val tool = echoTool()
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(
                listOf(ScriptedModelAdapter.text("unused")),
                capabilities = ModelCapabilities(structuredActions = false, streaming = true),
            )
        val result = session(adapter, registry).send("hi")

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.ADAPTER_UNSUPPORTED, failed.failure.code)
        assertTrue(adapter.requests.isEmpty())
        assertEquals(0, tool.invocationCount)
    }

    // ---- oversized result -------------------------------------------------------------------

    @Test
    fun oversizedToolResultFailsWithResultTooLarge() = runTest {
        val tool = echoTool { _, _ -> EchoOutput("y".repeat(20_000)) }
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done")))
        val sess = session(adapter, registry)

        val result = sess.send("hi")

        assertEquals(1, tool.invocationCount)
        val snapshot = sess.snapshots.value!!
        val toolResultMessage = snapshot.state.transcript.filterIsInstance<Message.ToolResult>().single()
        val outcome = assertIs<ToolOutcome.Failure>(toolResultMessage.outcome)
        assertEquals(ErrorCodes.RESULT_TOO_LARGE, outcome.code)
        assertIs<RunResult.Completed>(result)
    }

    // ---- READ tool throwing -----------------------------------------------------------------

    @Test
    fun readToolThrowingResultsInToolErrorAndContinuesToCompleted() = runTest {
        val tool = echoTool(kind = ToolKind.READ) { _, _ -> throw RuntimeException("boom") }
        val registry = ToolRegistry.build { add(tool) }
        val adapter =
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done")))
        val sess = session(adapter, registry)

        val result = sess.send("hi")

        assertEquals(1, tool.invocationCount)
        val snapshot = sess.snapshots.value!!
        val toolResultMessage = snapshot.state.transcript.filterIsInstance<Message.ToolResult>().single()
        val outcome = assertIs<ToolOutcome.Failure>(toolResultMessage.outcome)
        assertEquals(ErrorCodes.TOOL_ERROR, outcome.code)
        assertIs<RunResult.Completed>(result)
    }
}
