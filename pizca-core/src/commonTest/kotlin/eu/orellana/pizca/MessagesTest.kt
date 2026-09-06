package eu.orellana.pizca

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MessagesTest {
    @Test
    fun roundTripsListOfMessagesWithAllVariants() {
        val arguments: JsonObject = buildJsonObject {
            put("path", JsonPrimitive("/tmp/foo"))
            put("nested", buildJsonObject { put("count", JsonPrimitive(3)) })
        }
        val messages: List<Message> = listOf(
            Message.User(text = "hello"),
            Message.Assistant(
                text = "on it",
                actions = listOf(ActionRequest(id = ActionId("a1"), toolName = "read_file", arguments = arguments)),
            ),
            Message.ToolResult(
                actionId = ActionId("a1"),
                toolName = "read_file",
                outcome = ToolOutcome.Success(output = JsonPrimitive("contents")),
            ),
        )

        val encoded = PizcaJson.encodeToString(messages)
        val decoded = PizcaJson.decodeFromString<List<Message>>(encoded)

        assertEquals(messages, decoded)
    }

    @Test
    fun encodedAssistantMessageContainsTypeDiscriminator() {
        val messages: List<Message> = listOf(Message.Assistant(text = "on it"))
        val encoded = PizcaJson.encodeToString(messages)
        assertTrue(encoded.contains("\"type\":\"assistant\""))
    }

    @Test
    fun toolOutcomeFailureRoundTripsWithRetryHintLater() {
        val failure: ToolOutcome = ToolOutcome.Failure(code = "tool_error", message = "boom", retry = RetryHint.LATER)
        val encoded = PizcaJson.encodeToString(failure)
        val decoded = PizcaJson.decodeFromString<ToolOutcome>(encoded)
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
}
