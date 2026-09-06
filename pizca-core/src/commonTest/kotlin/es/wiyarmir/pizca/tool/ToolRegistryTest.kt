package es.wiyarmir.pizca.tool

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import es.wiyarmir.pizca.ActionId
import es.wiyarmir.pizca.ErrorCodes
import es.wiyarmir.pizca.PizcaJson
import es.wiyarmir.pizca.RunId
import es.wiyarmir.pizca.SessionId
import es.wiyarmir.pizca.schema.Schema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

@Serializable
data class AddItem(val id: String, val qty: Int)

@Serializable
data class AddedItem(val id: String, val total: Int)

private val addItemSchema = Schema.Obj(mapOf("id" to Schema.Str(), "qty" to Schema.Int(minimum = 1)))

/** Output serializer whose [serialize] always throws, to exercise encode-failure handling in [RegisteredToolImpl.execute]. */
private object ThrowingAddedItemSerializer : KSerializer<AddedItem> {
    override val descriptor = AddedItem.serializer().descriptor

    override fun serialize(encoder: Encoder, value: AddedItem): Unit = throw SerializationException("encode boom")

    override fun deserialize(decoder: Decoder): AddedItem = AddedItem.serializer().deserialize(decoder)
}

private class FakeAddItemTool(
    override val kind: ToolKind = ToolKind.READ,
    override val outputSerializer: KSerializer<AddedItem> = AddedItem.serializer(),
    private val onExecute: suspend Raise<ToolFailure>.(AddItem) -> AddedItem = { AddedItem(it.id, it.qty) },
) : Tool<AddItem, AddedItem> {
    override val name: String = "add_item"
    override val version: Int = 1
    override val description: String = "Adds an item"
    override val inputSerializer: KSerializer<AddItem> = AddItem.serializer()
    override val inputSchema: Schema.Obj = addItemSchema
    val calls = mutableListOf<AddItem>()

    override fun validate(input: AddItem): ValidationResult =
        if (input.id == "forbidden") ValidationResult.Invalid("id is forbidden") else ValidationResult.Valid

    context(raise: Raise<ToolFailure>)
    override suspend fun execute(input: AddItem, context: ToolContext): AddedItem {
        calls += input
        return raise.onExecute(input)
    }
}

private fun context() =
    ToolContext(
        sessionId = SessionId("s1"),
        runId = RunId("r1"),
        actionId = ActionId("a1"),
        idempotencyKey = "add_item@1:{}",
        budget = BudgetSnapshot(remainingTurns = 1, remainingToolCalls = 1, remainingWall = 30.seconds),
    )

private fun registryOf(tool: Tool<*, *>): ToolRegistry =
    ToolRegistry.build {
        @Suppress("UNCHECKED_CAST")
        add(tool as Tool<Any?, Any?>)
    }

class ToolRegistryTest {
    @Test
    fun schemaInvalidArgumentsProduceViolationsAndDoNotExecute() {
        val tool = FakeAddItemTool()
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")) }

        val violations = registered.validateSchema(args)

        assertTrue(violations.isNotEmpty())
        assertEquals(0, tool.calls.size)
    }

    @Test
    fun serializerDecodesButSchemaRejectsOutOfBoundsValue() {
        val tool = FakeAddItemTool()
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(0)) }

        val violations = registered.validateSchema(args)
        assertTrue(violations.isNotEmpty())

        // Serializer alone would decode this fine - demonstrating it's not sufficient validation.
        val decoded = either { registered.decode(args) }
        assertIs<Either.Right<Any?>>(decoded)
        assertEquals(0, tool.calls.size)
    }

    @Test
    fun toolValidateRejectsForbiddenId() {
        val tool = FakeAddItemTool()
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("forbidden")); put("qty", JsonPrimitive(1)) }

        val decoded = either { registered.decode(args) }

        assertIs<DecodeFailure.Invalid>(decoded.leftOrNull())
        assertEquals(0, tool.calls.size)
    }

    @Test
    fun decodeFailsOnMalformedArguments() {
        val tool = FakeAddItemTool()
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive("not-an-int")) }

        val decoded = either { registered.decode(args) }

        assertIs<DecodeFailure.Malformed>(decoded.leftOrNull())
        assertEquals(0, tool.calls.size)
    }

    @Test
    fun validPathExecutesOnceAndReturnsEncodedSuccess() = runTest {
        val tool = FakeAddItemTool()
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(2)) }

        val decodedInput = either { registered.decode(args) }.getOrNull()
        assertNotNull(decodedInput)

        val result = either { registered.execute(decodedInput, context()) }

        assertEquals(1, tool.calls.size)
        val success = result.getOrNull()
        assertEquals(PizcaJson.encodeToJsonElement(AddedItem.serializer(), AddedItem("x", 2)), success)
    }

    @Test
    fun readToolExceptionBecomesFailureWithToolErrorCode() = runTest {
        val tool = FakeAddItemTool(kind = ToolKind.READ, onExecute = { throw IllegalStateException("boom") })
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(2)) }
        val decodedInput = either { registered.decode(args) }.getOrNull()

        val result = either { registered.execute(decodedInput, context()) }

        assertEquals(1, tool.calls.size)
        val failure = assertIs<ToolFailure.Failure>(result.leftOrNull())
        assertEquals(ErrorCodes.TOOL_ERROR, failure.code)
    }

    @Test
    fun writeToolExceptionBecomesUncertain() = runTest {
        val tool = FakeAddItemTool(kind = ToolKind.WRITE, onExecute = { throw IllegalStateException("boom") })
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(2)) }
        val decodedInput = either { registered.decode(args) }.getOrNull()

        val result = either { registered.execute(decodedInput, context()) }

        assertEquals(1, tool.calls.size)
        assertIs<ToolFailure.Uncertain>(result.leftOrNull())
    }

    @Test
    fun readToolOutputEncodingExceptionBecomesFailureWithToolErrorCode() = runTest {
        val tool = FakeAddItemTool(kind = ToolKind.READ, outputSerializer = ThrowingAddedItemSerializer)
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(2)) }
        val decodedInput = either { registered.decode(args) }.getOrNull()

        val result = either { registered.execute(decodedInput, context()) }

        assertEquals(1, tool.calls.size)
        val failure = assertIs<ToolFailure.Failure>(result.leftOrNull())
        assertEquals(ErrorCodes.TOOL_ERROR, failure.code)
    }

    @Test
    fun writeToolOutputEncodingExceptionBecomesUncertain() = runTest {
        val tool = FakeAddItemTool(kind = ToolKind.WRITE, outputSerializer = ThrowingAddedItemSerializer)
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(2)) }
        val decodedInput = either { registered.decode(args) }.getOrNull()

        val result = either { registered.execute(decodedInput, context()) }

        assertEquals(1, tool.calls.size)
        assertIs<ToolFailure.Uncertain>(result.leftOrNull())
    }

    @Test
    fun cancellationExceptionPropagates() = runTest {
        val tool = FakeAddItemTool(onExecute = { throw CancellationException("cancelled") })
        val registered = registryOf(tool)["add_item"]!!
        val args: JsonObject = buildJsonObject { put("id", JsonPrimitive("x")); put("qty", JsonPrimitive(2)) }
        val decodedInput = either { registered.decode(args) }.getOrNull()

        assertFailsWith<CancellationException> {
            either { registered.execute(decodedInput, context()) }
        }
        assertEquals(1, tool.calls.size)
    }

    @Test
    fun duplicateRegistrationThrows() {
        assertFailsWith<IllegalArgumentException> {
            ToolRegistry.build {
                @Suppress("UNCHECKED_CAST")
                add(FakeAddItemTool() as Tool<Any?, Any?>)
                @Suppress("UNCHECKED_CAST")
                add(FakeAddItemTool() as Tool<Any?, Any?>)
            }
        }
    }

    @Test
    fun specsReturnsInRegistrationOrderSkippingUnknown() {
        val toolA = FakeAddItemTool()
        val registry =
            ToolRegistry.build {
                @Suppress("UNCHECKED_CAST")
                add(toolA as Tool<Any?, Any?>)
            }

        val specs = registry.specs(setOf("unknown", "add_item"))

        assertEquals(1, specs.size)
        assertEquals("add_item", specs[0].name)
    }

    @Test
    fun canonicalStringSortsNestedKeysAndHasNoWhitespace() {
        val element =
            PizcaJson.parseToJsonElement(
                """{"b": {"z": 1, "a": 2}, "a": [3, 2, 1]}""",
            )

        val canonical = element.canonicalString()

        assertEquals("""{"a":[3,2,1],"b":{"a":2,"z":1}}""", canonical)
    }

    @Test
    fun canonicalStringEscapesKeysContainingQuotesAndBackslashes() {
        val element =
            buildJsonObject {
                put("a\"b\\c", JsonPrimitive(1))
            }

        val canonical = element.canonicalString()

        assertEquals("""{"a\"b\\c":1}""", canonical)
    }

    @Test
    fun canonicalStringEscapesStringValuesAndRendersNull() {
        val element =
            buildJsonObject {
                put("s", JsonPrimitive("a\"b\\c"))
                put("n", JsonNull)
            }

        val canonical = element.canonicalString()

        assertEquals("""{"n":null,"s":"a\"b\\c"}""", canonical)
    }
}
