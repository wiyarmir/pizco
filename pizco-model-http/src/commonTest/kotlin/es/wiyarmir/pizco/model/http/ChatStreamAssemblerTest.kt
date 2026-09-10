package es.wiyarmir.pizco.model.http

import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.Usage
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ChatStreamAssemblerTest {

  // ---- table row: finish_reason = stop, no tool calls -----------------------------------------

  @Test
  fun textOnlyStop() {
    val response = complete(contentChunk("Hello "), contentChunk("world"), finishChunk("stop"))
    assertEquals(FinishReason.STOP, response.finishReason)
    assertEquals("Hello world", response.text)
    assertEquals(emptyList(), response.actions)
  }

  @Test
  fun textDeltasEmittedImmediately() {
    val assembler = assembler()
    assertEquals(listOf(ModelEvent.TextDelta("Hello ")), assembler.onData(contentChunk("Hello ")))
    assertEquals(listOf(ModelEvent.TextDelta("world")), assembler.onData(contentChunk("world")))
    assertFalse(assembler.terminated)
  }

  // ---- table row: tool calls, well-formed ------------------------------------------------------

  @Test
  fun singleToolCallFragmentedArguments() {
    val response =
      complete(
        toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = """{"quer"""),
        toolChunk(callIndex = 0, arguments = """y":"ta"""),
        toolChunk(callIndex = 0, arguments = """pas","li"""),
        toolChunk(callIndex = 0, arguments = """mit":"""),
        toolChunk(callIndex = 0, arguments = """3}"""),
        finishChunk("tool_calls"),
      )
    assertEquals(FinishReason.TOOL_CALLS, response.finishReason)
    assertEquals(1, response.actions.size)
    val action = response.actions.single()
    assertEquals("call_1", action.id.value)
    assertEquals("search", action.toolName)
    assertEquals(
      buildJsonObject {
        put("query", "tapas")
        put("limit", 3)
      },
      action.arguments,
    )
  }

  @Test
  fun emptyArgumentsBecomeEmptyObject() {
    val response =
      complete(
        toolChunk(callIndex = 0, id = "call_1", name = "now", arguments = ""),
        finishChunk("tool_calls"),
      )
    assertEquals(FinishReason.TOOL_CALLS, response.finishReason)
    assertEquals(buildJsonObject {}, response.actions.single().arguments)
  }

  @Test
  fun severalDomainCallsAreAllReturned() {
    val response =
      complete(
        toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = "{}"),
        toolChunk(callIndex = 1, id = "call_2", name = "save", arguments = """{"x":1}"""),
        finishChunk("tool_calls"),
      )
    assertEquals(FinishReason.TOOL_CALLS, response.finishReason)
    assertEquals(listOf("call_1", "call_2"), response.actions.map { it.id.value })
    assertEquals(listOf("search", "save"), response.actions.map { it.toolName })
  }

  @Test
  fun stopWithToolCallsReturnsActions() {
    val response =
      complete(
        contentChunk("looking"),
        toolChunk(
          callIndex = 0,
          id = "call_1",
          name = "search",
          arguments = """{"query":"tapas"}""",
        ),
        finishChunk("stop"),
      )
    assertEquals(FinishReason.TOOL_CALLS, response.finishReason)
    val action = response.actions.single()
    assertEquals("call_1", action.id.value)
    assertEquals("search", action.toolName)
    assertEquals(buildJsonObject { put("query", "tapas") }, action.arguments)
  }

  @Test
  fun toolCallsFinishWithNoCallsIsError() {
    val response = complete(contentChunk("about to call"), finishChunk("tool_calls"))
    assertEquals(FinishReason.ERROR, response.finishReason)
    assertEquals(emptyList(), response.actions)
    assertEquals("about to call", response.text)
  }

  @Test
  fun arrayOrScalarArgumentsAreError() {
    for (arguments in listOf("[1,2]", "3")) {
      assertErrorCompletion(
        toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = arguments),
        finishChunk("tool_calls"),
      )
    }
  }

  // ---- table rows: ask_user --------------------------------------------------------------------

  @Test
  fun askUserMapsToAskUser() {
    val response =
      complete(
        contentChunk("ignored prose"),
        toolChunk(
          callIndex = 0,
          id = "call_1",
          name = "ask_user",
          arguments = """{"question":"Which night?"}""",
        ),
        finishChunk("tool_calls"),
      )
    assertEquals(FinishReason.ASK_USER, response.finishReason)
    assertEquals("Which night?", response.text)
    assertEquals(emptyList(), response.actions)
  }

  @Test
  fun askUserMixedWithDomainCallIsError() {
    assertErrorCompletion(
      toolChunk(
        callIndex = 0,
        id = "call_1",
        name = "ask_user",
        arguments = """{"question":"Which night?"}""",
      ),
      toolChunk(callIndex = 1, id = "call_2", name = "search", arguments = "{}"),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun askUserTwiceIsError() {
    assertErrorCompletion(
      toolChunk(
        callIndex = 0,
        id = "call_1",
        name = "ask_user",
        arguments = """{"question":"A?"}""",
      ),
      toolChunk(
        callIndex = 1,
        id = "call_2",
        name = "ask_user",
        arguments = """{"question":"B?"}""",
      ),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun askUserMissingQuestionIsError() {
    assertErrorCompletion(
      toolChunk(callIndex = 0, id = "call_1", name = "ask_user", arguments = "{}"),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun askUserNonStringQuestionIsError() {
    assertErrorCompletion(
      toolChunk(callIndex = 0, id = "call_1", name = "ask_user", arguments = """{"question":7}"""),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun askUserBlankQuestionIsError() {
    assertErrorCompletion(
      toolChunk(
        callIndex = 0,
        id = "call_1",
        name = "ask_user",
        arguments = """{"question":"   \n "}""",
      ),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun askUserExtraPropertyIsError() {
    assertErrorCompletion(
      toolChunk(
        callIndex = 0,
        id = "call_1",
        name = "ask_user",
        arguments = """{"question":"Which night?","urgent":true}""",
      ),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun askUserTooLongIsError() {
    val question = "a".repeat(2001)
    assertErrorCompletion(
      toolChunk(
        callIndex = 0,
        id = "call_1",
        name = "ask_user",
        arguments = """{"question":"$question"}""",
      ),
      finishChunk("tool_calls"),
    )
  }

  // ---- table row: malformed tool calls ---------------------------------------------------------

  @Test
  fun emptyToolIdIsError() {
    assertErrorCompletion(
      toolChunk(callIndex = 0, id = "", name = "search", arguments = "{}"),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun emptyToolNameIsError() {
    assertErrorCompletion(
      toolChunk(callIndex = 0, id = "call_1", name = "", arguments = "{}"),
      finishChunk("tool_calls"),
    )
  }

  @Test
  fun truncatedArgumentsAreError() {
    assertErrorCompletion(
      toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = """{"query":"tap"""),
      finishChunk("tool_calls"),
    )
  }

  // ---- table rows: other finish reasons --------------------------------------------------------

  @Test
  fun lengthDiscardsToolFragments() {
    val response =
      complete(
        contentChunk("half a sen"),
        toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = """{"query":"ta"""),
        finishChunk("length"),
      )
    assertEquals(FinishReason.LENGTH, response.finishReason)
    assertEquals("half a sen", response.text)
    assertEquals(emptyList(), response.actions)
  }

  @Test
  fun contentFilterIsError() {
    val response = complete(contentChunk("oops"), finishChunk("content_filter"))
    assertEquals(FinishReason.ERROR, response.finishReason)
    assertEquals(emptyList(), response.actions)
  }

  @Test
  fun unknownFinishReasonIsError() {
    val response = complete(contentChunk("oops"), finishChunk("moon_phase"))
    assertEquals(FinishReason.ERROR, response.finishReason)
    assertEquals(emptyList(), response.actions)
  }

  // ---- table rows: stream-level failures -------------------------------------------------------

  @Test
  fun doneWithoutFinishIsMalformed() {
    val assembler = assembler()
    assembler.onData(contentChunk("hi"))
    val failure = assertFailure(assembler.onDone())
    assertEquals("stream_malformed", failure.code)
    assertFalse(failure.retryable)
    assertTrue(assembler.terminated)
  }

  @Test
  fun endWithoutFinishIsTruncatedRetryable() {
    val assembler = assembler()
    assembler.onData(contentChunk("hi"))
    val failure = assertFailure(assembler.onEnd())
    assertEquals("stream_truncated", failure.code)
    assertTrue(failure.retryable)
    assertTrue(assembler.terminated)
  }

  @Test
  fun endWithFinishCompletes() {
    val assembler = assembler()
    assembler.onData(contentChunk("hi"))
    assembler.onData(finishChunk("stop"))
    val complete = assertIs<ModelEvent.Complete>(assembler.onEnd().single())
    assertEquals(FinishReason.STOP, complete.response.finishReason)
    assertEquals("hi", complete.response.text)
  }

  @Test
  fun secondFinishReasonIsMalformed() {
    val assembler = assembler()
    assembler.onData(finishChunk("stop"))
    val failure = assertFailure(assembler.onData(finishChunk("length")))
    assertEquals("stream_malformed", failure.code)
    assertFalse(failure.retryable)
    assertEquals(emptyList(), assembler.onDone())
  }

  @Test
  fun duplicateTerminalChunkIsMalformed() {
    val assembler = assembler()
    val terminal = finishChunk("stop")
    assembler.onData(terminal)
    val failure = assertFailure(assembler.onData(terminal))
    assertEquals("stream_malformed", failure.code)
  }

  @Test
  fun deltaAfterFinishIsMalformed() {
    val assembler = assembler()
    assembler.onData(contentChunk("hi"))
    assembler.onData(finishChunk("stop"))
    val failure = assertFailure(assembler.onData(contentChunk(" there")))
    assertEquals("stream_malformed", failure.code)
    assertFalse(failure.retryable)
  }

  @Test
  fun usageOnlyChunkAcceptedOnce() {
    val response =
      complete(contentChunk("hi"), finishChunk("stop"), usageChunk(prompt = 11, completion = 4))
    assertEquals(Usage(inputTokens = 11, outputTokens = 4), response.usage)
    assertEquals(FinishReason.STOP, response.finishReason)
  }

  @Test
  fun secondUsageChunkIsMalformed() {
    val assembler = assembler()
    assembler.onData(finishChunk("stop"))
    assembler.onData(usageChunk(prompt = 11, completion = 4))
    val failure = assertFailure(assembler.onData(usageChunk(prompt = 12, completion = 5)))
    assertEquals("stream_malformed", failure.code)
  }

  @Test
  fun usageNullWhenAbsent() {
    val response = complete(contentChunk("hi"), finishChunk("stop"))
    assertEquals(null, response.usage)
  }

  @Test
  fun choiceIndexNonZeroIsMalformed() {
    val assembler = assembler()
    val failure = assertFailure(assembler.onData(contentChunk("hi", choiceIndex = 1)))
    assertEquals("stream_malformed", failure.code)
    assertFalse(failure.retryable)
  }

  @Test
  fun malformedChunkJsonIsMalformedWithOrdinal() {
    val assembler = assembler()
    assembler.onData(contentChunk("a"))
    assembler.onData(contentChunk("b"))
    val failure = assertFailure(assembler.onData("{not json"))
    assertEquals("stream_malformed", failure.code)
    assertContains(failure.message, "chunk #3")
  }

  @Test
  fun oversizedArgumentsAreTooLarge() {
    val assembler = assembler(maxToolArgumentBytes = 16)
    assembler.onData(
      toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = "{\"q\":\"")
    )
    val failure =
      assertFailure(assembler.onData(toolChunk(callIndex = 0, arguments = "x".repeat(32))))
    assertEquals("stream_too_large", failure.code)
    assertFalse(failure.retryable)
    assertTrue(assembler.terminated)
  }

  @Test
  fun oversizedArgumentsCountUtf8Bytes() {
    val assembler = assembler(maxToolArgumentBytes = 30)
    // 12 characters, 36 UTF-8 bytes: under the bound by chars, over it by bytes.
    val fragment = "€".repeat(12)
    assembler.onData(
      toolChunk(callIndex = 0, id = "call_1", name = "search", arguments = "{\"q\":\"")
    )
    val failure = assertFailure(assembler.onData(toolChunk(callIndex = 0, arguments = fragment)))
    assertEquals("stream_too_large", failure.code)
    assertFalse(failure.retryable)
  }

  @Test
  fun emptyChoiceAfterFinishIsIgnored() {
    val assembler = assembler()
    assembler.onData(contentChunk("hi"))
    assembler.onData(finishChunk("stop"))
    assertEquals(emptyList(), assembler.onData(emptyChoiceChunk()))
    assertFalse(assembler.terminated)
    assertEquals(emptyList(), assembler.onData(usageChunk(prompt = 7, completion = 2)))
    val complete = assertIs<ModelEvent.Complete>(assembler.onDone().single())
    assertEquals(FinishReason.STOP, complete.response.finishReason)
    assertEquals("hi", complete.response.text)
    assertEquals(Usage(inputTokens = 7, outputTokens = 2), complete.response.usage)
  }

  @Test
  fun inputAfterTerminalIsIgnored() {
    val assembler = assembler()
    assembler.onData(finishChunk("stop"))
    assertEquals(1, assembler.onDone().size)
    assertTrue(assembler.terminated)
    assertEquals(emptyList(), assembler.onData(contentChunk("more")))
    assertEquals(emptyList(), assembler.onDone())
    assertEquals(emptyList(), assembler.onEnd())
  }

  @Test
  fun toolCallWithoutIndexAccumulatesAtZero() {
    // Several OpenAI-compatible servers omit `index` entirely when parallel_tool_calls is false;
    // every fragment then belongs to the single call at index 0.
    val response =
      complete(
        """{"choices":[{"index":0,"delta":{"tool_calls":[{"id":"call_1","function":{"name":"search","arguments":"{\"query\":"}}]}}]}""",
        """{"choices":[{"index":0,"delta":{"tool_calls":[{"function":{"arguments":"\"tapas\"}"}}]}}]}""",
        finishChunk("tool_calls"),
      )
    assertEquals(FinishReason.TOOL_CALLS, response.finishReason)
    val action = response.actions.single()
    assertEquals("call_1", action.id.value)
    assertEquals("search", action.toolName)
    assertEquals(buildJsonObject { put("query", "tapas") }, action.arguments)
  }

  // ---- helpers ---------------------------------------------------------------------------------

  private fun assembler(
    askUserToolName: String = "ask_user",
    maxToolArgumentBytes: Int = 262_144,
  ) = ChatStreamAssembler(askUserToolName, maxToolArgumentBytes)

  /** Feeds every payload, then `[DONE]`, and asserts the stream completed. */
  private fun complete(vararg payloads: String): ModelResponse {
    val assembler = assembler()
    payloads.forEach { assembler.onData(it) }
    val event = assembler.onDone().single()
    assertTrue(assembler.terminated)
    return assertIs<ModelEvent.Complete>(event).response
  }

  private fun assertErrorCompletion(vararg payloads: String) {
    val response = complete(*payloads)
    assertEquals(FinishReason.ERROR, response.finishReason)
    assertEquals(emptyList(), response.actions)
  }

  private fun assertFailure(events: List<ModelEvent>) =
    assertIs<ModelEvent.Failed>(events.last()).failure

  private fun contentChunk(text: String, choiceIndex: Int = 0) =
    """{"id":"c","choices":[{"index":$choiceIndex,"delta":{"content":${JsonPrimitive(text)}}}]}"""

  private fun toolChunk(
    callIndex: Int,
    id: String? = null,
    name: String? = null,
    arguments: String? = null,
    choiceIndex: Int = 0,
  ): String {
    val fields = buildList {
      add(""""index":$callIndex""")
      if (id != null) add(""""id":${JsonPrimitive(id)}""")
      val function = buildList {
        if (name != null) add(""""name":${JsonPrimitive(name)}""")
        if (arguments != null) add(""""arguments":${JsonPrimitive(arguments)}""")
      }
      if (function.isNotEmpty()) add(""""function":{${function.joinToString(",")}}""")
    }
    return """{"choices":[{"index":$choiceIndex,"delta":{"tool_calls":[{${fields.joinToString(",")}}]}}]}"""
  }

  private fun finishChunk(reason: String, choiceIndex: Int = 0) =
    """{"choices":[{"index":$choiceIndex,"delta":{},"finish_reason":"$reason"}]}"""

  private fun emptyChoiceChunk() = """{"choices":[{"index":0,"delta":{}}]}"""

  private fun usageChunk(prompt: Int, completion: Int) =
    """{"choices":[],"usage":{"prompt_tokens":$prompt,"completion_tokens":$completion}}"""
}
