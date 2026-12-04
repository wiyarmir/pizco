package es.wiyarmir.pizco

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class MessagesTest {
  @Test
  fun roundTripsListOfMessagesWithAllVariants() {
    val arguments: JsonObject = buildJsonObject {
      put("path", JsonPrimitive("/tmp/foo"))
      put("nested", buildJsonObject { put("count", JsonPrimitive(3)) })
    }
    val messages: List<Message> =
      listOf(
        Message.User(text = "hello"),
        Message.Assistant(
          text = "on it",
          actions =
            listOf(
              ActionRequest(id = ActionId("a1"), toolName = "read_file", arguments = arguments)
            ),
        ),
        Message.ToolResult(
          actionId = ActionId("a1"),
          toolName = "read_file",
          outcome = ToolOutcome.Success(output = JsonPrimitive("contents")),
        ),
      )

    val encoded = PizcoJson.encodeToString(messages)
    val decoded = PizcoJson.decodeFromString<List<Message>>(encoded)

    assertEquals(messages, decoded)
  }

  @Test
  fun encodedAssistantMessageContainsTypeDiscriminator() {
    val messages: List<Message> = listOf(Message.Assistant(text = "on it"))
    val encoded = PizcoJson.encodeToString(messages)
    assertTrue(encoded.contains("\"type\":\"assistant\""))
  }

  @Test
  fun toolOutcomeFailureRoundTripsWithRetryHintLater() {
    val failure: ToolOutcome =
      ToolOutcome.Failure(code = "tool_error", message = "boom", retry = RetryHint.LATER)
    val encoded = PizcoJson.encodeToString(failure)
    val decoded = PizcoJson.decodeFromString<ToolOutcome>(encoded)
    assertEquals(failure, decoded)
  }

  @Test
  fun randomIdGeneratorProducesThirtyTwoLowercaseHexCharsAndDiffers() {
    val generator = RandomIdGenerator(Random(42))
    val first = generator.next()
    val second = generator.next()

    assertEquals(32, first.length)
    assertTrue(first.all { it in "0123456789abcdef" })
    assertNotEquals(first, second)
  }

  @Test
  fun textConstructorIsOneTextPart() {
    assertEquals(Message.User(listOf(UserPart.Text("hi"))), Message.User("hi"))
  }

  @Test
  fun textJoinsTextPartsWithNewlineAndSkipsImages() {
    val ref = ImageRef("i1", "image/png", 3, SHA)
    val mixed = Message.User(listOf(UserPart.Text("a"), UserPart.Image(ref), UserPart.Text("b")))
    assertEquals("a\nb", mixed.text)
    assertEquals("", Message.User(listOf(UserPart.Image(ref))).text)
  }

  @Test
  fun userSerializesAsOrderedContent() {
    val message: Message =
      Message.User(
        listOf(
          UserPart.Text("a"),
          UserPart.Image(ImageRef("i1", "image/png", 3, SHA)),
          UserPart.Text("b"),
        )
      )
    val expected =
      """{"type":"user","content":[{"type":"text","text":"a"},""" +
        """{"type":"image","ref":{"id":"i1","mediaType":"image/png","byteCount":3,""" +
        """"sha256":"$SHA"}},{"type":"text","text":"b"}]}"""

    val encoded = PizcoJson.encodeToString(Message.serializer(), message)

    assertEquals(expected, encoded)
    assertEquals(message, PizcoJson.decodeFromString(Message.serializer(), encoded))
  }

  @Test
  fun legacyUserTextKeyIsRejectedByTheMessageSerializer() {
    assertFailsWith<SerializationException> {
      PizcoJson.decodeFromString(Message.serializer(), """{"type":"user","text":"hi"}""")
    }
  }

  @Test
  fun emptyContentAndBadRefsAreRejected() {
    assertFailsWith<IllegalArgumentException> { Message.User(emptyList()) }
    assertFailsWith<IllegalArgumentException> { ImageRef("", "image/png", 3, SHA) }
    assertFailsWith<IllegalArgumentException> { ImageRef(" ", "image/png", 3, SHA) }
    assertFailsWith<IllegalArgumentException> { ImageRef("i1", "image/png", 0, SHA) }
    assertFailsWith<IllegalArgumentException> { ImageRef("i1", "image/png", 3, SHA.uppercase()) }
    assertFailsWith<IllegalArgumentException> { ImageRef("i1", "image/png", 3, SHA.drop(1)) }
  }

  private companion object {
    const val SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
  }
}
