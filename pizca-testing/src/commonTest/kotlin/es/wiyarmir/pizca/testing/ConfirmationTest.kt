package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.ErrorCodes
import es.wiyarmir.pizca.Message
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.ToolOutcome
import es.wiyarmir.pizca.budget.Budgets
import es.wiyarmir.pizca.model.ModelAdapter
import es.wiyarmir.pizca.policy.ExecutionPolicy
import es.wiyarmir.pizca.policy.PolicyContext
import es.wiyarmir.pizca.policy.PolicyDecision
import es.wiyarmir.pizca.policy.ValidatedAction
import es.wiyarmir.pizca.runtime.ConfirmationDecision
import es.wiyarmir.pizca.runtime.FailureCodes
import es.wiyarmir.pizca.runtime.RunEvent
import es.wiyarmir.pizca.runtime.RunResult
import es.wiyarmir.pizca.runtime.Session
import es.wiyarmir.pizca.runtime.SessionConfig
import es.wiyarmir.pizca.session.ActionStatus
import es.wiyarmir.pizca.session.InMemorySessionStore
import es.wiyarmir.pizca.session.RunPhase
import es.wiyarmir.pizca.session.SessionStore
import es.wiyarmir.pizca.tool.ToolRegistry
import arrow.core.raise.either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

class ConfirmationTest {
    private fun policyRequiringConfirmation(
        prompt: String = "confirm?",
        ttl: kotlin.time.Duration? = null,
    ): ExecutionPolicy =
        object : ExecutionPolicy {
            override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
                PolicyDecision.RequireConfirmation(prompt, ttl)
        }

    private fun session(
        adapter: ModelAdapter,
        policy: ExecutionPolicy,
        store: SessionStore = InMemorySessionStore(),
        budgets: Budgets = Budgets(),
        epochClock: es.wiyarmir.pizca.budget.EpochClock = FakeEpochClock(),
        tool: RecordingTool<EchoInput, EchoOutput> = echoTool(),
    ): Pair<Session, RecordingTool<EchoInput, EchoOutput>> {
        val registry = ToolRegistry.build { add(tool) }
        val sess =
            Session(
                SessionId("session-1"),
                SessionConfig(
                    adapter = adapter,
                    tools = registry,
                    instructions = "be nice",
                    policy = policy,
                    store = store,
                    budgets = budgets,
                    epochClock = epochClock,
                ),
            )
        return sess to tool
    }

    // ---- send pauses with AwaitingConfirmation ---------------------------------------------

    @Test
    fun requireConfirmationPausesRunWithPendingMatchingModelArguments() = runTest {
        val (sess, tool) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done"))),
                policyRequiringConfirmation(),
            )

        val result = sess.send("hi")

        val awaiting = assertIs<RunResult.AwaitingConfirmation>(result)
        assertEquals(echoArgs("x"), awaiting.pending.arguments)
        assertEquals(0, tool.invocationCount)
        assertEquals(RunPhase.AWAITING_CONFIRMATION, sess.snapshots.value!!.state.activeRun!!.phase)
    }

    @Test
    fun pendingConfirmationVisibleInSnapshotsWithNoSubscribersRegistered() = runTest {
        val (sess, _) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done"))),
                policyRequiringConfirmation("please confirm"),
            )

        sess.send("hi")

        val pending = sess.snapshots.value!!.state.activeRun!!.pendingConfirmation
        assertEquals("please confirm", pending!!.prompt)
    }

    // ---- resume(Approve) --------------------------------------------------------------------

    @Test
    fun resumeApproveExecutesToolThenCompletes() = runTest {
        var decideCalls = 0
        val policy =
            object : ExecutionPolicy {
                override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision {
                    decideCalls++
                    return PolicyDecision.RequireConfirmation("confirm?")
                }
            }
        val (sess, tool) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done"))),
                policy,
            )

        sess.send("hi")
        val result = sess.resume(ConfirmationDecision.Approve)

        assertIs<RunResult.Completed>(result)
        assertEquals(1, tool.invocationCount)
        assertEquals(2, decideCalls)
    }

    // ---- resume(Reject) ---------------------------------------------------------------------

    @Test
    fun resumeRejectRecordsDeniedByUserAndModelSeesIt() = runTest {
        val (sess, tool) =
            session(
                ScriptedModelAdapter(
                    listOf(
                        ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
                        ScriptedModelAdapter.text("ok, skipping"),
                    ),
                ),
                policyRequiringConfirmation(),
            )

        sess.send("hi")
        val result = sess.resume(ConfirmationDecision.Reject("nope"))

        assertIs<RunResult.Completed>(result)
        assertEquals(0, tool.invocationCount)
        val toolResult = sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single()
        val outcome = assertIs<ToolOutcome.Failure>(toolResult.outcome)
        assertEquals(ErrorCodes.DENIED_BY_USER, outcome.code)
        assertEquals("nope", outcome.message)
    }

    // ---- expiry -------------------------------------------------------------------------

    @Test
    fun expiredConfirmationRejectsWithoutInvokingTool() = runTest {
        val clock = FakeEpochClock()
        val (sess, tool) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done"))),
                policyRequiringConfirmation(ttl = 5.minutes),
                epochClock = clock,
            )

        sess.send("hi")
        clock.advance(6.minutes)
        val result = sess.resume(ConfirmationDecision.Approve)

        assertIs<RunResult.Completed>(result)
        assertEquals(0, tool.invocationCount)
        val record =
            sess.snapshots.value!!.state.completedActions.single { it.actionId.value == "a1" }
        val status = assertIs<ActionStatus.Rejected>(record.status)
        assertEquals(FailureCodes.CONFIRMATION_EXPIRED, status.code)
    }

    // ---- tampering ------------------------------------------------------------------------

    @Test
    fun tamperedPendingArgumentsFailInvalidResume() = runTest {
        val store = InMemorySessionStore()
        val (sess, tool) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done"))),
                policyRequiringConfirmation(),
                store = store,
            )

        sess.send("hi")

        val loaded = either { store.load(SessionId("session-1")) }.getOrNull()!!
        val run = loaded.value.activeRun!!
        val tamperedPending = run.pendingConfirmation!!.copy(arguments = echoArgs("tampered"))
        val tamperedState = loaded.value.copy(activeRun = run.copy(pendingConfirmation = tamperedPending))
        val casResult = either { store.compareAndSet(SessionId("session-1"), loaded.revision, tamperedState) }
        assertTrue(casResult.isRight())

        val freshSession =
            Session(
                SessionId("session-1"),
                SessionConfig(
                    adapter = ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("unused"))),
                    tools = ToolRegistry.build { add(tool) },
                    instructions = "be nice",
                    policy = policyRequiringConfirmation(),
                    store = store,
                ),
            )
        val result = freshSession.resume(ConfirmationDecision.Approve)

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
        assertEquals(0, tool.invocationCount)
    }

    // ---- policy flips to Deny between send and resume ----------------------------------------

    @Test
    fun policyFlipsToDenyBetweenSendAndResume() = runTest {
        val policy =
            object : ExecutionPolicy {
                var requireConfirmation = true

                override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
                    if (requireConfirmation) PolicyDecision.RequireConfirmation("confirm?") else PolicyDecision.Deny("changed my mind")
            }
        val (sess, tool) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("ok"))),
                policy,
            )

        sess.send("hi")
        policy.requireConfirmation = false
        val result = sess.resume(ConfirmationDecision.Approve)

        assertIs<RunResult.Completed>(result)
        assertEquals(0, tool.invocationCount)
        val outcome =
            assertIs<ToolOutcome.Failure>(
                sess.snapshots.value!!.state.transcript.filterIsInstance<Message.ToolResult>().single().outcome,
            )
        assertEquals(ErrorCodes.DENIED, outcome.code)
    }

    // ---- resume with no pending -------------------------------------------------------------

    @Test
    fun resumeWithNoPendingConfirmationFails() = runTest {
        val (sess, _) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("hi"))),
                policyRequiringConfirmation(),
            )

        sess.send("hi")
        val result = sess.resume(ConfirmationDecision.Approve)

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    }

    // ---- budgets survive resume ---------------------------------------------------------------

    @Test
    fun budgetsSurviveResumeAndExhaustOnNextToolCall() = runTest {
        val (sess, tool) =
            session(
                ScriptedModelAdapter(
                    listOf(
                        ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"),
                        ScriptedModelAdapter.call("echo", echoArgs("y"), id = "a2"),
                    ),
                ),
                policyRequiringConfirmation(),
                budgets = Budgets(maxToolCalls = 1),
            )

        sess.send("hi")
        val result = sess.resume(ConfirmationDecision.Approve)

        assertEquals(1, tool.invocationCount)
        val exhausted = assertIs<RunResult.Exhausted>(result)
        assertEquals(es.wiyarmir.pizca.budget.BudgetLimit.TOOL_CALLS, exhausted.limit)
        assertEquals(1, exhausted.usage.toolCalls)
    }

    // ---- send while awaiting confirmation ------------------------------------------------

    @Test
    fun sendWhileAwaitingConfirmationFailsInvalidResume() = runTest {
        val (sess, _) =
            session(
                ScriptedModelAdapter(listOf(ScriptedModelAdapter.call("echo", echoArgs("x"), id = "a1"), ScriptedModelAdapter.text("done"))),
                policyRequiringConfirmation(),
            )

        sess.send("hi")
        val result = sess.send("again")

        val failed = assertIs<RunResult.Failed>(result)
        assertEquals(FailureCodes.INVALID_RESUME, failed.failure.code)
    }
}
