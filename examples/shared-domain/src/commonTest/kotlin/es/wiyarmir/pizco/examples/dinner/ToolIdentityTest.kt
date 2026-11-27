package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer

@Serializable private data class RecipesOnly(val recipes: List<RecipeSummary>)

@Serializable
@SerialName("elsewhere.SameShape")
private data class SameShapeAsRecipesOnly(val recipes: List<RecipeSummary>)

@Serializable
private data class RecipesWithHints(
  val recipes: List<RecipeSummary>,
  val matchesWithoutQuery: Int? = null,
  val queryMatchedNothing: Boolean? = null,
)

@Serializable private data class NonNullableField(val a: Int = 0)

@Serializable private data class NullableField(val a: Int? = 0)

@Serializable private data class ListOfInt(val a: List<Int>)

@Serializable private data class ListOfNullableInt(val a: List<Int?>)

@Serializable private data class MapOfInt(val a: Map<String, Int>)

@Serializable private data class MapWithNullableKey(val a: Map<String?, Int>)

@Serializable private data class MapWithNullableValue(val a: Map<String, Int?>)

@Serializable private sealed interface Sealed

private class Opaque

@Serializable private data class WithContextual(@Contextual val a: Opaque)

class ToolIdentityTest {
  private val recipesOnly =
    "nn:{recipes(r,nn):[nn:{id(r,nn):STRING,title(r,nn):STRING,prepMinutes(r,nn):INT," +
      "tags(r,nn):[nn:STRING]}]}"

  @Test
  fun outputRenderingIgnoresSerialNamesAndKeepsShape() {
    assertEquals(recipesOnly, ToolIdentity.output(RecipesOnly.serializer().descriptor))
    assertEquals(recipesOnly, ToolIdentity.output(SameShapeAsRecipesOnly.serializer().descriptor))
  }

  @Test
  fun hintFieldsChangeTheOutputRendering() {
    val withHints = ToolIdentity.output(RecipesWithHints.serializer().descriptor)
    assertEquals(
      "nn:{recipes(r,nn):[nn:{id(r,nn):STRING,title(r,nn):STRING,prepMinutes(r,nn):INT," +
        "tags(r,nn):[nn:STRING]}],matchesWithoutQuery(o,n):INT,queryMatchedNothing(o,n):BOOLEAN}",
      withHints,
    )
    assertNotEquals(recipesOnly, withHints)
  }

  @Test
  fun nullabilityAloneChangesTheOutputRendering() {
    val nonNullable = ToolIdentity.output(NonNullableField.serializer().descriptor)
    val nullable = ToolIdentity.output(NullableField.serializer().descriptor)
    assertEquals("nn:{a(o,nn):INT}", nonNullable)
    assertEquals("nn:{a(o,n):INT}", nullable)
    assertNotEquals(nonNullable, nullable)
  }

  @Test
  fun nullabilityAloneChangesTheRenderingOfAListElement() {
    assertEquals("nn:{a(r,nn):[nn:INT]}", ToolIdentity.output(ListOfInt.serializer().descriptor))
    assertEquals(
      "nn:{a(r,nn):[n:INT]}",
      ToolIdentity.output(ListOfNullableInt.serializer().descriptor),
    )
  }

  @Test
  fun nullabilityAloneChangesTheRenderingOfAMapKey() {
    assertEquals(
      "nn:{a(r,nn):{nn:STRING=nn:INT}}",
      ToolIdentity.output(MapOfInt.serializer().descriptor),
    )
    assertEquals(
      "nn:{a(r,nn):{n:STRING=nn:INT}}",
      ToolIdentity.output(MapWithNullableKey.serializer().descriptor),
    )
  }

  @Test
  fun nullabilityAloneChangesTheRenderingOfAMapValue() {
    assertEquals(
      "nn:{a(r,nn):{nn:STRING=nn:INT}}",
      ToolIdentity.output(MapOfInt.serializer().descriptor),
    )
    assertEquals(
      "nn:{a(r,nn):{nn:STRING=n:INT}}",
      ToolIdentity.output(MapWithNullableValue.serializer().descriptor),
    )
  }

  @Test
  fun nullabilityAloneChangesTheRenderingOfTheRoot() {
    assertEquals("nn:INT", ToolIdentity.output(Int.serializer().descriptor))
    assertEquals("n:INT", ToolIdentity.output(Int.serializer().nullable.descriptor))
  }

  @Test
  fun polymorphicAndContextualKindsFailLoudly() {
    assertFailsWith<IllegalArgumentException> {
      ToolIdentity.output(Sealed.serializer().descriptor)
    }
    assertFailsWith<IllegalArgumentException> {
      ToolIdentity.output(WithContextual.serializer().descriptor)
    }
  }

  @Test
  fun inputSchemaRenderingIncludesPropertyDescriptions() {
    fun spec(description: String) =
      ToolSpec("t", 1, "d", Schema.Obj(mapOf("q" to Schema.Str(description = description))))
    assertEquals(
      """{"properties":{"q":{"type":"string","description":"first"}}}""",
      ToolIdentity.inputSchema(spec("first")),
    )
    assertNotEquals(
      ToolIdentity.inputSchema(spec("first")),
      ToolIdentity.inputSchema(spec("second")),
    )
  }
}
