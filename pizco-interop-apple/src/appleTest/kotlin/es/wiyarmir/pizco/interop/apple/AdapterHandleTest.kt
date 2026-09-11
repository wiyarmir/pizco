package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.Usage
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.toJsonSchema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val NESTED_SCHEMA =
  Schema.Obj(
    properties =
      mapOf(
        "id" to Schema.Str(description = "the row id"),
        "filter" to
          Schema.Nullable(
            Schema.Obj(
              properties =
                mapOf("since" to Schema.Int(minimum = 0), "tags" to Schema.Arr(Schema.Str())),
              required = setOf("since"),
            )
          ),
      ),
    required = setOf("id"),
  )

private val REQUEST =
  ModelRequest(
    instructions = "be nice",
    messages =
      listOf(
        Message.User("find row 7"),
        Message.Assistant(
          "looking",
          listOf(ActionRequest(ActionId("a1"), "rows", JsonObject(emptyMap()))),
        ),
      ),
    tools = listOf(ToolSpec("rows", 3, "reads rows", NESTED_SCHEMA)),
    limits = GenerationLimits(maxOutputTokens = 256, deadline = 30.seconds),
    repairHint = "return valid JSON",
  )

/** The DTOs and handles of spec §2.7, away from the emitter's concurrency. */
class AdapterHandleTest {

  @Test
  fun aRequestRoundTripsThroughTheHostDto() {
    val json = encodeHostRequest(REQUEST)
    val decoded = PizcoJson.decodeFromString(HostModelRequest.serializer(), json)

    assertEquals(HOST_MODEL_FORMAT, decoded.format)
    assertContains(json, "\"format\":1", message = "the versioned contract must be on the wire")
    assertEquals(REQUEST.instructions, decoded.instructions)
    assertEquals(REQUEST.messages, decoded.messages)
    assertEquals(REQUEST.repairHint, decoded.repairHint)
    assertEquals(256, decoded.limits.maxOutputTokens)
    assertEquals(30_000L, decoded.limits.deadlineMillis)
    assertEquals(listOf("rows"), decoded.tools.map { it.name })
    assertEquals(3, decoded.tools.single().version)
    assertEquals("reads rows", decoded.tools.single().description)
  }

  @Test
  fun aToolSpecCarriesJsonSchemaAndNotCoresOwnSchemaEncoding() {
    val decoded =
      PizcoJson.decodeFromString(HostModelRequest.serializer(), encodeHostRequest(REQUEST))

    assertEquals(
      PizcoJson.encodeToString(JsonObject.serializer(), NESTED_SCHEMA.toJsonSchema()),
      decoded.tools.single().inputSchemaJson,
    )
    // The nullable branch is the JSON Schema form, not core's `"type":"nullable"` discriminator.
    assertContains(decoded.tools.single().inputSchemaJson, "\"anyOf\"")
    assertFalse(decoded.tools.single().inputSchemaJson.contains("nullable"))
  }

  @Test
  fun aResponseWithActionsRoundTrips() {
    val response =
      ModelResponse(
        text = "on it",
        actions =
          listOf(
            ActionRequest(
              ActionId("a1"),
              "rows",
              buildJsonObject { put("id", JsonPrimitive("7")) },
            )
          ),
        finishReason = FinishReason.TOOL_CALLS,
        usage = Usage(inputTokens = 11, outputTokens = 3),
      )

    assertEquals(
      response,
      decodeHostResponse(PizcoJson.encodeToString(ModelResponse.serializer(), response)),
    )
  }

  @Test
  fun aMalformedResponseEndsTheGenerationAsAModelFailure() = runTest {
    val handler = ChainHandler(listOf(complete("{\"text\": ")))
    val adapter = HostModelAdapter(handler, "host:test", capabilities(streaming = true))

    val events = adapter.generate(REQUEST).toList()

    val failed = assertIs<ModelEvent.Failed>(events.single())
    assertEquals(HOST_RESPONSE_MALFORMED, failed.failure.code)
    assertFalse(failed.failure.retryable)
    // The emission itself succeeded: the host is told its terminal was delivered.
    assertEquals(listOf("accepted"), handler.outcomes)
  }

  @Test
  fun theHttpHandleBuildsWithoutContactingAnything() {
    val outcome =
      Adapters.http(
        baseUrl = "https://example.invalid/v1",
        model = "gpt-4o-mini",
        apiKey = "sk-do-not-leak-me",
        temperature = 0.2,
        seed = 7,
      )

    assertNull(outcome.error)
    val handle = assertNotNull(outcome.handle)
    assertEquals("openai-chat:gpt-4o-mini@https://example.invalid/v1", handle.identity)
    assertFalse(
      handle.identity.contains("sk-do-not-leak-me"),
      "the key must not be in the identity",
    )
    assertEquals(listOf("ask_user"), handle.reservedToolNames)
    handle.close()
    handle.close()
  }

  @Test
  fun aBlankBaseUrlOrModelIsAnOutcomeAndBuildsNothing() {
    val blankUrl = Adapters.http("", "gpt-4o-mini", null, null, null)
    assertNull(blankUrl.handle)
    assertEquals("baseUrl must not be blank", blankUrl.error)

    val blankModel = Adapters.http("http://127.0.0.1:1", "  ", null, null, null)
    assertNull(blankModel.handle)
    assertEquals("model must not be blank", blankModel.error)
  }

  @Test
  fun theHostHandleExposesItsIdentityCapabilitiesAndReservedNames() {
    val handle =
      Adapters.host(
        handler = ChainHandler(emptyList()),
        identity = "host:on-device",
        structuredActions = false,
        streaming = true,
        reservedToolNames = listOf("ask_user", "think"),
      )

    assertEquals("host:on-device", handle.identity)
    assertEquals(listOf("ask_user", "think"), handle.reservedToolNames)
    assertFalse(handle.core.capabilities.structuredActions)
    assertTrue(handle.core.capabilities.streaming)
    handle.close()
  }

  @Test
  fun aToolResultMessageSurvivesTheRequestDto() {
    val request =
      REQUEST.copy(
        messages =
          listOf(
            Message.ToolResult(
              ActionId("a1"),
              "rows",
              ToolOutcome.Success(JsonPrimitive("ok")),
            )
          )
      )

    assertEquals(
      request.messages,
      PizcoJson.decodeFromString(HostModelRequest.serializer(), encodeHostRequest(request))
        .messages,
    )
  }
}
