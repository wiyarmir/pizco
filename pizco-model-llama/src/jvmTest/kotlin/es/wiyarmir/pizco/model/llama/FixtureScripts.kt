package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RetryHint
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The scripted inputs behind the committed fixtures. Each case names itself and says what it is
 * evidence of; [FixtureAuthoringTest] pairs each input with the protocol's own output and writes
 * the file, and [FixtureTest] replays the committed files on every target.
 */
object FixtureScripts {

  private val addItem: ToolSpec =
    ToolSpec(
      name = "add_item",
      version = 1,
      description = "Add one item to the shopping list.",
      inputSchema =
        Schema.Obj(
          properties =
            mapOf(
              "name" to Schema.Str(description = "The item to add.", maxLength = 60),
              "quantity" to Schema.Int(description = "How many.", minimum = 1),
              "unit" to Schema.Str(enum = listOf("each", "kg", "l")),
            ),
          required = setOf("name"),
        ),
    )

  private val removeItem: ToolSpec =
    ToolSpec(
      name = "remove_item",
      version = 1,
      description = "Remove one item from the shopping list.",
      inputSchema =
        Schema.Obj(properties = mapOf("name" to Schema.Str()), required = setOf("name")),
    )

  private val callAction =
    ActionRequest(
      ActionId("action-1"),
      "add_item",
      buildJsonObject {
        put("name", JsonPrimitive("apples"))
        put("quantity", JsonPrimitive(2))
      },
    )

  class PrepareCase(
    val name: String,
    val description: String,
    val constrained: Boolean,
    val request: ModelRequest,
  )

  class DecodeCase(
    val name: String,
    val description: String,
    val input: DecodeInput,
  )

  class ExtractCase(val name: String, val description: String, val chunks: List<String>)

  private fun request(
    messages: List<Message>,
    tools: List<ToolSpec> = listOf(addItem, removeItem),
    repairHint: String? = null,
    maxOutputTokens: Int? = 512,
    deadlineMillis: Long? = 30_000,
  ) =
    FixtureRequest(
        instructions = "You keep the user's shopping list.",
        messages = messages,
        tools = tools,
        limits = FixtureLimits(maxOutputTokens, deadlineMillis),
        repairHint = repairHint,
      )
      .toModelRequest()

  val prepare: List<PrepareCase> =
    listOf(
      PrepareCase(
        name = "call-result-respond",
        description =
          "The multi-turn shape of a completed tool call: user, call envelope, tool result " +
            "correlated by call_id, final respond.",
        constrained = true,
        request =
          request(
            listOf(
              Message.User("add two apples"),
              Message.Assistant(text = "", actions = listOf(callAction)),
              Message.ToolResult(
                ActionId("action-1"),
                "add_item",
                ToolOutcome.Success(buildJsonObject { put("added", JsonPrimitive("apples")) }),
              ),
              Message.Assistant("Added two apples."),
            )
          ),
      ),
      PrepareCase(
        name = "tool-failure-adjust-arguments",
        description = "A tool failure the model may retry with different arguments.",
        constrained = true,
        request =
          request(
            listOf(
              Message.User("add apples"),
              Message.Assistant(text = "", actions = listOf(callAction)),
              Message.ToolResult(
                ActionId("action-1"),
                "add_item",
                ToolOutcome.Failure(
                  code = "schema_invalid",
                  message = "quantity must be at least 1",
                  retry = RetryHint.ADJUST_ARGUMENTS,
                ),
              ),
            )
          ),
      ),
      PrepareCase(
        name = "repair-turn",
        description =
          "A repair turn: core's repairHint is appended to the system message for this turn only.",
        constrained = true,
        request =
          request(
            listOf(Message.User("add apples"), Message.Assistant("{\"action\":\"resp")),
            repairHint =
              "Your last reply was not one complete JSON envelope. Reply with exactly one.",
          ),
      ),
      PrepareCase(
        name = "two-consecutive-user-messages",
        description = "Two user messages in a row, as core may supply after an interrupted run.",
        constrained = true,
        request = request(listOf(Message.User("add apples"), Message.User("make it three"))),
      ),
      PrepareCase(
        name = "empty-tool-set",
        description =
          "No tools: the system message forbids the call action and the grammar has no call branch.",
        constrained = true,
        request = request(listOf(Message.User("hello")), tools = emptyList()),
      ),
      PrepareCase(
        name = "unconstrained-mode",
        description =
          "The same request in unconstrained mode: only the grammar differs from its " +
            "constrained twin.",
        constrained = false,
        request = request(listOf(Message.User("add two apples"))),
      ),
    )

  val decode: List<DecodeCase> =
    listOf(
      DecodeCase(
        "respond",
        "A plain reply becomes a STOP response.",
        DecodeInput(output = """{"action":"respond","text":"Added two apples."}"""),
      ),
      DecodeCase(
        "call",
        "A call becomes one ActionRequest with the injected ActionId and TOOL_CALLS.",
        DecodeInput(
          output =
            """{"action":"call","tool":"add_item","arguments":{"name":"apples","quantity":2}}""",
          tools = listOf("add_item", "remove_item"),
          actionIds = listOf("action-1"),
        ),
      ),
      DecodeCase(
        "ask-user",
        "A question becomes an ASK_USER response carrying the question as its text.",
        DecodeInput(output = """{"action":"ask_user","question":"How many do you want?"}"""),
      ),
      DecodeCase(
        "whitespace-and-newlines",
        "Whitespace inside and around the envelope is accepted.",
        DecodeInput(output = "\n  {\n  \"action\" : \"respond\" ,\n  \"text\" : \"hi\"\n}\n  "),
      ),
      DecodeCase(
        "unknown-tool",
        "A call naming a tool outside the request's tool list is repairable, not dispatched.",
        DecodeInput(
          output = """{"action":"call","tool":"delete_everything","arguments":{}}""",
          tools = listOf("add_item"),
        ),
      ),
      DecodeCase(
        "trailing-text",
        "A complete envelope followed by prose is not exactly one envelope.",
        DecodeInput(output = """{"action":"respond","text":"hi"} Hope that helps!"""),
      ),
      DecodeCase(
        "unknown-action",
        "An action outside the three the envelope defines.",
        DecodeInput(output = """{"action":"think","text":"hmm"}"""),
      ),
      DecodeCase(
        "malformed-json",
        "A complete-looking object that does not parse.",
        DecodeInput(output = """{"action":"respond" "text":"hi"}"""),
      ),
      DecodeCase(
        "respond-without-text",
        "The action is known but the envelope's own member is missing.",
        DecodeInput(output = """{"action":"respond"}"""),
      ),
      DecodeCase(
        "unquoted-action",
        "A bare literal where the action string belongs.",
        DecodeInput(output = """{"action": respond, "text": "hi"}"""),
      ),
      DecodeCase(
        "leading-prose",
        "Output that does not begin with a JSON object.",
        DecodeInput(output = """Sure! {"action":"respond","text":"hi"}"""),
      ),
      DecodeCase(
        "truncated-on-length",
        "The engine stopped on maxOutputTokens mid-envelope: LENGTH, not ERROR.",
        DecodeInput(
          output = """{"action":"respond","text":"Added two ap""",
          stoppedOnLength = true,
        ),
      ),
      DecodeCase(
        "incomplete-without-length-stop",
        "An unfinished object that did not stop on the token limit is a malformed output.",
        DecodeInput(output = """{"action":"respond","text":"Added two ap"""),
      ),
    )

  val extract: List<ExtractCase> =
    listOf(
      ExtractCase(
        "respond-split-across-tokens",
        "The prefix and the text arrive in engine-sized pieces; only the text is visible.",
        listOf(
          """{"action":""",
          """"respond",""",
          """"text":"Ad""",
          """ded two ap""",
          """ples."}""",
        ),
      ),
      ExtractCase(
        "whitespace-in-the-prefix",
        "Whitespace between the prefix tokens is tolerated.",
        listOf("""{ "action" : "respond" , "text" : "hi" }"""),
      ),
      ExtractCase(
        "escapes-decoded",
        "JSON escapes, including a split \\uXXXX escape, are decoded into visible text.",
        listOf("""{"action":"respond","text":"line\n""", """caf\u00""", """e9 \"quoted\""}"""),
      ),
      ExtractCase(
        "surrogate-pair-split",
        "A surrogate pair split across chunks is never emitted half-decoded.",
        listOf("""{"action":"respond","text":"a\ud8""", """3d\ude15b"}"""),
      ),
      ExtractCase(
        "call-yields-nothing",
        "A call envelope streams no visible text at all.",
        listOf("""{"action":"call",""", """"tool":"add_item","arguments":{"name":"apples"}}"""),
      ),
      ExtractCase(
        "prefix-stops-matching",
        "Once the prefix stops matching, nothing is ever emitted.",
        listOf("""Sure! {"action":""", """"respond","text":"hi"}"""),
      ),
    )
}
