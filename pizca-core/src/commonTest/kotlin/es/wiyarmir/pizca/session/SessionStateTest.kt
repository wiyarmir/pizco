package es.wiyarmir.pizca.session

import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.Message
import es.wiyarmir.pizca.PizcaJson
import es.wiyarmir.pizca.RetryHint
import es.wiyarmir.pizca.RunId
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.ToolOutcome
import es.wiyarmir.pizca.budget.BudgetUsage
import es.wiyarmir.pizca.budget.Budgets
import es.wiyarmir.pizca.tool.ToolKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class SessionStateTest {
    @Test
    fun fullyPopulatedSessionStateRoundTripsThroughPizcaJson() {
        val pendingAction =
            ActionRecord(
                actionId = ActionId("a1"),
                toolName = "send_email",
                toolVersion = 1,
                kind = ToolKind.WRITE,
                arguments = buildJsonObject { put("to", JsonPrimitive("a@b.com")) },
                idempotencyKey = "send_email@1:{}",
                status = ActionStatus.AwaitingConfirmation,
            )
        val completedAction =
            ActionRecord(
                actionId = ActionId("a2"),
                toolName = "write_file",
                toolVersion = 2,
                kind = ToolKind.WRITE,
                arguments = buildJsonObject { put("path", JsonPrimitive("/tmp/x")) },
                idempotencyKey = "write_file@2:{}",
                status =
                    ActionStatus.Completed(
                        ToolOutcome.Failure(code = "tool_error", message = "boom", retry = RetryHint.LATER),
                    ),
            )
        val runState =
            RunState(
                runId = RunId("r1"),
                phase = RunPhase.AWAITING_CONFIRMATION,
                budgets = Budgets(),
                usage = BudgetUsage(turns = 2, toolCalls = 1, repairs = 0, elapsedMillis = 1234),
                turn = 2,
                actions = listOf(pendingAction),
                pendingConfirmation =
                    PendingConfirmation(
                        actionId = ActionId("a1"),
                        toolName = "send_email",
                        toolVersion = 1,
                        arguments = buildJsonObject { put("to", JsonPrimitive("a@b.com")) },
                        prompt = "Send this email?",
                        createdAtMillis = 1000L,
                        expiresAtMillis = 2000L,
                    ),
                recoveryActionId = null,
            )
        val original =
            SessionState(
                sessionId = SessionId("s1"),
                modelId = "gpt-test",
                transcript =
                    listOf(
                        Message.User("hello"),
                        Message.Assistant("sure", actions = emptyList()),
                    ),
                cumulativeUsage = BudgetUsage(turns = 2, toolCalls = 1),
                activeRun = runState,
                completedActions = listOf(completedAction),
            )

        val json = PizcaJson.encodeToString(original)
        val decoded = PizcaJson.decodeFromString<SessionState>(json)

        assertEquals(original, decoded)
    }
}
