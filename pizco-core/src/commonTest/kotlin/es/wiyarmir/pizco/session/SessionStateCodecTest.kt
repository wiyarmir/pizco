package es.wiyarmir.pizco.session

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.tool.ToolKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A format-1 record as the v0.1.x encoder wrote it: no `formatVersion` key, user messages as
 * `{"type":"user","text":…}`. The tool arguments and the ledger-bearing tool output deliberately
 * hold objects that look like legacy user messages: migration must leave payloads untouched.
 */
internal val V1_STATE: String =
  """
  {"sessionId":"s1","modelId":"m1",
   "transcript":[
    {"type":"user","text":"add apples"},
    {"type":"assistant","text":"","actions":[{"id":"a1","toolName":"add_item","arguments":{"type":"user","text":"not a message"}}]},
    {"type":"tool_result","actionId":"a1","toolName":"add_item","outcome":{"type":"success","output":{"ledger":[{"type":"user","text":"entry"}],"count":1}}},
    {"type":"user","text":"and pears"}],
   "cumulativeUsage":{"turns":3,"toolCalls":1},
   "activeRun":{"runId":"r2","phase":"GENERATING","budgets":{},"usage":{"turns":1},"turn":1},
   "completedActions":[
    {"actionId":"a1","key":"k1","toolName":"add_item","toolVersion":1,"kind":"WRITE","arguments":{"type":"user","text":"not a message"},"idempotencyKey":"add_item@1:x","status":{"type":"completed","outcome":{"type":"success","output":{"ledger":[{"type":"user","text":"entry"}],"count":1}}},"committed":true},
    {"actionId":"a0","key":"k0","toolName":"list_items","toolVersion":2,"kind":"READ","arguments":{},"idempotencyKey":"list_items@2:{}","status":{"type":"completed","outcome":{"type":"failure","code":"tool_error","message":"boom","retry":"LATER"}}}],
   "lastRun":{"runId":"r1","outcome":"COMPLETED","usage":{"turns":2,"toolCalls":1},"finishedAtMillis":1000},
   "droppedMessages":2}
  """
    .trimIndent()

class SessionStateCodecTest {
  private val lookalike = buildJsonObject {
    put("type", "user")
    put("text", "not a message")
  }
  private val ledgerOutput = buildJsonObject {
    put(
      "ledger",
      buildJsonArray {
        add(
          buildJsonObject {
            put("type", "user")
            put("text", "entry")
          }
        )
      },
    )
    put("count", 1)
  }

  private val expectedTranscript: List<Message> =
    listOf(
      Message.User(listOf(UserPart.Text("add apples"))),
      Message.Assistant(
        text = "",
        actions = listOf(ActionRequest(ActionId("a1"), "add_item", lookalike)),
      ),
      Message.ToolResult(ActionId("a1"), "add_item", ToolOutcome.Success(ledgerOutput)),
      Message.User(listOf(UserPart.Text("and pears"))),
    )

  private val expectedCompletedActions: List<ActionRecord> =
    listOf(
      ActionRecord(
        actionId = ActionId("a1"),
        key = ActionKey("k1"),
        toolName = "add_item",
        toolVersion = 1,
        kind = ToolKind.WRITE,
        arguments = lookalike,
        idempotencyKey = "add_item@1:x",
        status = ActionStatus.Completed(ToolOutcome.Success(ledgerOutput)),
        committed = true,
      ),
      ActionRecord(
        actionId = ActionId("a0"),
        key = ActionKey("k0"),
        toolName = "list_items",
        toolVersion = 2,
        kind = ToolKind.READ,
        arguments = JsonObject(emptyMap()),
        idempotencyKey = "list_items@2:{}",
        status = ActionStatus.Completed(ToolOutcome.Failure("tool_error", "boom", RetryHint.LATER)),
      ),
    )

  private fun assertMigrated(decoded: SessionState) {
    assertEquals(SESSION_FORMAT_VERSION, decoded.formatVersion)
    assertEquals(2, decoded.formatVersion)
    assertEquals(SessionId("s1"), decoded.sessionId)
    assertEquals("m1", decoded.modelId)
    assertEquals(expectedTranscript, decoded.transcript)
    assertEquals(BudgetUsage(turns = 3, toolCalls = 1), decoded.cumulativeUsage)
    assertEquals(
      RunState(
        runId = RunId("r2"),
        phase = RunPhase.GENERATING,
        budgets = Budgets(),
        usage = BudgetUsage(turns = 1),
        turn = 1,
      ),
      decoded.activeRun,
    )
    assertEquals(expectedCompletedActions, decoded.completedActions)
    assertEquals(
      listOf(ActionKey("k1"), ActionKey("k0")),
      decoded.completedActions.map { it.key },
    )
    assertEquals(
      RunSummary(
        runId = RunId("r1"),
        outcome = RunOutcome.COMPLETED,
        usage = BudgetUsage(turns = 2, toolCalls = 1),
        finishedAtMillis = 1000,
      ),
      decoded.lastRun,
    )
    assertEquals(2, decoded.droppedMessages)
  }

  @Test
  fun v2WriteCarriesFormatVersionExplicitly() {
    val state = SessionState(sessionId = SessionId("s1"), modelId = "m1")

    assertTrue(SessionStateCodec.encodeToString(state).contains("\"formatVersion\":2"))
    assertEquals(JsonPrimitive(2), SessionStateCodec.encode(state)["formatVersion"])
  }

  @Test
  fun missingVersionMeansOneAndMigrates() {
    val decoded = either { SessionStateCodec.decodeFromString(V1_STATE) }

    assertMigrated(decoded.getOrNull() ?: error("decode failed: ${decoded.leftOrNull()}"))
  }

  @Test
  fun explicitVersionOneMigrates() {
    val explicit = "{\"formatVersion\":1," + V1_STATE.trimStart().drop(1)

    val decoded = either { SessionStateCodec.decodeFromString(explicit) }

    assertMigrated(decoded.getOrNull() ?: error("decode failed: ${decoded.leftOrNull()}"))
  }

  @Test
  fun legacyUserTextMigratesVerbatim() {
    val texts = listOf("a\nb", "q\"uote", "ñ🍕", "")
    val v1 = buildJsonObject {
      put("sessionId", "s1")
      put("modelId", "m1")
      put(
        "transcript",
        JsonArray(
          texts.map {
            buildJsonObject {
              put("type", "user")
              put("text", it)
            }
          }
        ),
      )
    }

    val decoded = either { SessionStateCodec.decode(v1) }.getOrNull()

    assertEquals(texts.map { Message.User(listOf(UserPart.Text(it))) }, decoded?.transcript)
    assertEquals(texts, decoded?.transcript?.map { (it as Message.User).text })
  }

  @Test
  fun unknownVersionIsIncompatible() {
    val three = either { SessionStateCodec.decodeFromString("""{"formatVersion":3}""") }
    val zero = either { SessionStateCodec.decodeFromString("""{"formatVersion":0}""") }

    assertEquals(StoreFailure.IncompatibleFormat(3, 2), three.leftOrNull())
    assertEquals(StoreFailure.IncompatibleFormat(0, 2), zero.leftOrNull())
  }

  @Test
  fun corruptStateIsIo() {
    val notJson = either { SessionStateCodec.decodeFromString("{") }
    val badShape = either { SessionStateCodec.decodeFromString("""{"formatVersion":2}""") }

    assertEquals("corrupt session state", (notJson.leftOrNull() as? StoreFailure.Io)?.message)
    assertEquals("corrupt session state", (badShape.leftOrNull() as? StoreFailure.Io)?.message)
  }

  @Test
  fun aNonIntegerOrNullFormatVersionIsIo() {
    val text = either { SessionStateCodec.decodeFromString("""{"formatVersion":"x"}""") }
    val nul = either { SessionStateCodec.decodeFromString("""{"formatVersion":null}""") }

    assertEquals("corrupt session state", (text.leftOrNull() as? StoreFailure.Io)?.message)
    assertEquals("corrupt session state", (nul.leftOrNull() as? StoreFailure.Io)?.message)
  }

  @Test
  fun aV1RecordWithoutATranscriptMigratesToAnEmptyTranscript() {
    val decoded = either {
      SessionStateCodec.decodeFromString("""{"sessionId":"s1","modelId":"m1"}""")
    }

    assertEquals(
      SessionState(formatVersion = 2, sessionId = SessionId("s1"), modelId = "m1"),
      decoded.getOrNull(),
    )
  }

  @Test
  fun aV1RecordWhoseTranscriptIsNotAnArrayIsIo() {
    val decoded = either {
      SessionStateCodec.decodeFromString(
        """{"sessionId":"s1","modelId":"m1","transcript":{"type":"user","text":"hi"}}"""
      )
    }

    assertEquals("corrupt session state", (decoded.leftOrNull() as? StoreFailure.Io)?.message)
  }

  /** The v0.1.x readers' rule, copied inline: anything but a missing or explicit 1 is refused. */
  context(_: Raise<StoreFailure>)
  private fun legacyRead(element: JsonObject) {
    val found = element["formatVersion"]?.jsonPrimitive?.intOrNull ?: 1
    if (found != 1) raise(StoreFailure.IncompatibleFormat(found, 1))
  }

  @Test
  fun legacyReaderRejectsAV2Record() {
    val state = SessionState(sessionId = SessionId("s1"), modelId = "m1")

    val result = either { legacyRead(SessionStateCodec.encode(state)) }

    assertEquals(StoreFailure.IncompatibleFormat(2, 1), result.leftOrNull())
    assertEquals(
      SessionStateCodec.encode(state),
      PizcoJson.parseToJsonElement(SessionStateCodec.encodeToString(state)).jsonObject,
    )
  }
}
