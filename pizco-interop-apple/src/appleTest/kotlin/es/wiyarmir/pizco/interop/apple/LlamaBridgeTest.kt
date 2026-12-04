package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ImageRef
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.UserPart
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.ChatMessage
import es.wiyarmir.pizco.model.llama.DecodeResult
import es.wiyarmir.pizco.model.llama.LlamaCodes
import es.wiyarmir.pizco.model.llama.LlamaProtocol
import es.wiyarmir.pizco.model.llama.Unenforced
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.toJsonSchema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The Swift-facing protocol bridge.
 *
 * Every assertion compares the bridge's JSON against `LlamaProtocol` called directly on the
 * equivalent `ModelRequest`. What is under test is the conversion from the facade's
 * `HostModelRequest` — tool schemas as JSON Schema text, a deadline as whole milliseconds — and the
 * envelope the answer is wrapped in; the protocol itself is covered on every target by
 * `pizco-model-llama`'s own fixture suite, which the Swift parity suite replays through this
 * bridge.
 */
class LlamaBridgeTest {

  private val addItem =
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
            ),
          required = setOf("name"),
        ),
    )

  private val request =
    ModelRequest(
      instructions = "You keep the user's shopping list.",
      messages = listOf(Message.User("add two apples")),
      tools = listOf(addItem),
      limits = GenerationLimits(maxOutputTokens = 512, deadline = 30_000.milliseconds),
    )

  private val hostJson = encodeHostRequest(request)

  @Test
  fun preparationMatchesTheProtocolCalledDirectly() {
    listOf(true, false).forEach { constrained ->
      val prepared = answer(LlamaBridge.prepare(hostJson, constrained)).obj("prepared")
      val expected = LlamaProtocol.prepare(request, constrained)

      assertEquals(
        expected.messages,
        PizcoJson.decodeFromJsonElement(
          ListSerializer(ChatMessage.serializer()),
          prepared["messages"]!!,
        ),
        "messages, constrained=$constrained",
      )
      assertEquals(
        expected.grammar,
        prepared["grammar"]?.jsonPrimitive?.content,
        "grammar, constrained=$constrained",
      )
      assertEquals(512, prepared["maxOutputTokens"]!!.jsonPrimitive.content.toInt())
      assertEquals(30_000L, prepared["remainingMillis"]!!.jsonPrimitive.content.toLong())
      assertEquals(
        expected.unenforced,
        PizcoJson.decodeFromJsonElement(
          ListSerializer(Unenforced.serializer()),
          prepared["unenforced"]!!,
        ),
        "unenforced, constrained=$constrained",
      )
    }
  }

  @Test
  fun aRequestWithoutLimitsCarriesNeitherLimit() {
    val prepared =
      answer(
          LlamaBridge.prepare(encodeHostRequest(request.copy(limits = GenerationLimits())), true)
        )
        .obj("prepared")
    assertNull(prepared["maxOutputTokens"])
    assertNull(prepared["remainingMillis"])
  }

  @Test
  fun aRespondEnvelopeDecodesToTheResponseTheProtocolBuilds() {
    val output = """{"action":"respond","text":"Added two apples."}"""
    assertEquals(
      PizcoJson.encodeToJsonElement(HostModelResponse.serializer(), protocolResponse(output)),
      answer(LlamaBridge.decode(output, hostJson, stoppedOnLength = false))["response"],
    )
  }

  @Test
  fun aCallEnvelopeMintsADistinctActionIdEachTime() {
    val output = """{"action":"call","tool":"add_item","arguments":{"name":"apples"}}"""
    val ids =
      (1..3).map {
        val response = answer(LlamaBridge.decode(output, hostJson, false)).obj("response")
        assertEquals("TOOL_CALLS", response["finishReason"]!!.jsonPrimitive.content)
        val action = (response["actions"] as JsonArray).single().jsonObject
        assertEquals("add_item", action["toolName"]!!.jsonPrimitive.content)
        action["id"]!!.jsonPrimitive.content
      }
    assertEquals(3, ids.toSet().size, "each decode mints its own id: $ids")
    assertTrue(ids.all { it.startsWith("act_") }, "$ids")
  }

  @Test
  fun anUnknownToolIsInvalidAndNamesTheReason() {
    val output = """{"action":"call","tool":"delete_everything","arguments":{}}"""
    assertEquals(
      LlamaCodes.UNKNOWN_TOOL,
      answer(LlamaBridge.decode(output, hostJson, false))["invalid"]!!.jsonPrimitive.content,
    )
  }

  @Test
  fun anUnfinishedObjectIsTruncatedOnlyWhenTheEngineStoppedOnLength() {
    val output = """{"action":"respond","text":"half a"""
    assertEquals(
      LlamaCodes.INCOMPLETE_ENVELOPE,
      answer(LlamaBridge.decode(output, hostJson, true))["truncated"]!!.jsonPrimitive.content,
    )
    assertEquals(
      LlamaCodes.MALFORMED_JSON,
      answer(LlamaBridge.decode(output, hostJson, false))["invalid"]!!.jsonPrimitive.content,
    )
  }

  @Test
  fun anUnreadableHostRequestIsAnInvalidAnswerAndNotAThrow() {
    listOf(
        "not json at all",
        """{"format":1,"instructions":"x","messages":[],"tools":[],""" + """"limits":{}}""",
        """{"format":3,"instructions":"x","messages":[],"tools":[],""" + """"limits":{}}""",
        """{"instructions":"x","messages":[],"tools":[],""" + """"limits":{}}""",
      )
      .forEach { bad ->
        assertTrue(
          answer(LlamaBridge.prepare(bad, true))["invalid"]!!
            .jsonPrimitive
            .content
            .startsWith("the host request is not readable"),
          bad,
        )
        assertTrue(answer(LlamaBridge.decode("{}", bad, false)).containsKey("invalid"), bad)
      }
  }

  @Test
  fun aRequestCarryingImagesIsRefused() {
    val bytes = ByteArray(16) { it.toByte() }
    val ref = ImageRef("img-1", "image/png", bytes.size.toLong(), "b".repeat(64))
    val withImagePart =
      request.copy(
        messages = listOf(Message.User(listOf(UserPart.Text("what is this?"), UserPart.Image(ref))))
      )
    val withImages = request.copy(images = mapOf(ref to bytes))
    val imagePartOnly = encodeHostRequest(withImagePart)
    assertTrue("\"images\"" !in imagePartOnly, "an image part with an empty images array")

    listOf(
        "images present" to encodeHostRequest(withImages),
        "image part, no images" to imagePartOnly,
        "image part, explicit empty images" to
          imagePartOnly.replace("\"format\":2,", "\"format\":2,\"images\":[],"),
        "both" to encodeHostRequest(withImagePart.copy(images = mapOf(ref to bytes))),
      )
      .forEach { (case, json) ->
        val prepared = answer(LlamaBridge.prepare(json, true))["invalid"]?.jsonPrimitive?.content
        assertNotNull(prepared, case)
        assertContains(prepared, "image input", message = case)
        val decoded = answer(LlamaBridge.decode("""{"action":"respond","text":"x"}""", json, false))
        assertContains(decoded["invalid"]!!.jsonPrimitive.content, "image input", message = case)
      }
  }

  @Test
  fun aToolSchemaOutsideTheSubsetIsAnInvalidAnswer() {
    val schemaJson =
      PizcoJson.encodeToString(JsonObject.serializer(), addItem.inputSchema.toJsonSchema())
    val outside = schemaJson.dropLast(1) + ""","oneOf":[]}"""
    val bad = hostJson.replace(escapedInJson(schemaJson), escapedInJson(outside))
    assertTrue(bad != hostJson, "the schema text was not found in the host request")
    assertTrue(
      answer(LlamaBridge.prepare(bad, true))["invalid"]!!
        .jsonPrimitive
        .content
        .startsWith("tool add_item: inputSchemaJson is outside the schema subset"),
      LlamaBridge.prepare(bad, true),
    )
  }

  @Test
  fun theExtractorStreamsRespondTextAndWithholdsASplitSurrogatePair() {
    val extractor = LlamaExtractor()
    assertEquals("a", extractor.feed("{\"action\":\"respond\",\"text\":\"a\\ud8"))
    assertEquals("😕b", extractor.feed("3d\\ude15b\"}"))
    assertNull(extractor.finish())
  }

  @Test
  fun theExtractorYieldsNothingForAnyOtherEnvelope() {
    val extractor = LlamaExtractor()
    assertNull(extractor.feed("""{"action":"call","tool":"add_item"""))
    assertNull(extractor.finish())
  }

  private fun answer(json: String): JsonObject = PizcoJson.parseToJsonElement(json).jsonObject

  private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

  private fun protocolResponse(output: String) =
    when (val decoded = LlamaProtocol.decode(output, request, false) { ActionId("unused") }) {
      is DecodeResult.Response -> decoded.response
      else -> throw IllegalStateException("$output did not decode: $decoded")
    }

  /** A JSON string member holds the schema text escaped; that is what the host request carries. */
  private fun escapedInJson(text: String): String =
    JsonPrimitive(text).toString().removeSurrounding("\"")
}
