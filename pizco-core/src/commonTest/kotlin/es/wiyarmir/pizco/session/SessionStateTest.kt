package es.wiyarmir.pizco.session

import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.tool.ToolKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class SessionStateTest {
  @Test
  fun fullyPopulatedSessionStateRoundTripsThroughPizcoJson() {
    val pendingAction =
      ActionRecord(
        actionId = ActionId("a1"),
        key = ActionKey("key-a1"),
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
        key = ActionKey("key-a2"),
        toolName = "write_file",
        toolVersion = 2,
        kind = ToolKind.WRITE,
        arguments = buildJsonObject { put("path", JsonPrimitive("/tmp/x")) },
        idempotencyKey = "write_file@2:{}",
        status =
          ActionStatus.Completed(
            ToolOutcome.Failure(code = "tool_error", message = "boom", retry = RetryHint.LATER)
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
            actionKey = ActionKey("key-a1"),
            toolName = "send_email",
            toolVersion = 1,
            arguments = buildJsonObject { put("to", JsonPrimitive("a@b.com")) },
            prompt = "Send this email?",
            createdAtMillis = 1000L,
            expiresAtMillis = 2000L,
          ),
        recoveryActionKey = null,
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

    val json = PizcoJson.encodeToString(original)
    val decoded = PizcoJson.decodeFromString<SessionState>(json)

    assertEquals(original, decoded)
  }

  @Test
  fun decodesWithoutDroppedMessages() {
    val state =
      """
      {"sessionId":"s1","modelId":"gpt-test",
       "transcript":[{"type":"user","content":[{"type":"text","text":"hello"}]}]}
      """
        .trimIndent()

    val decoded = PizcoJson.decodeFromString<SessionState>(state)

    assertEquals(0, decoded.droppedMessages)
    assertEquals(listOf(Message.User("hello")), decoded.transcript)
    // encodeDefaults = false: a zero counter is omitted, so old readers are unaffected.
    assertEquals(false, PizcoJson.encodeToString(decoded).contains("droppedMessages"))
    assertEquals(
      true,
      PizcoJson.encodeToString(decoded.copy(droppedMessages = 3)).contains("droppedMessages"),
    )
  }

  @Test
  fun decodesLegacyFormatOneWithoutDroppedMessages() {
    val formatOne =
      """
      {"sessionId":"s1","modelId":"gpt-test",
       "transcript":[{"type":"user","text":"hello"}]}
      """
        .trimIndent()

    val decoded =
      assertNotNull(either { SessionStateCodec.decodeFromString(formatOne) }.getOrNull())

    assertEquals(0, decoded.droppedMessages)
    assertEquals(SESSION_FORMAT_VERSION, decoded.formatVersion)
    assertEquals(listOf(Message.User("hello")), decoded.transcript)
  }
}
