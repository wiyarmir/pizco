package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
@SerialName("elsewhere.SameShape")
private data class SameShapeAsRecipesOnly(val recipes: List<RecipeSummary>)

@Serializable private data class NonNullableField(val a: Int = 0)

@Serializable private data class NullableField(val a: Int? = 0)

class ToolIdentityTest {
  private val recipesOnly =
    "{recipes(r,nn):[{id(r,nn):STRING,title(r,nn):STRING,prepMinutes(r,nn):INT," +
      "tags(r,nn):[STRING]}]}"

  @Test
  fun outputRenderingIgnoresSerialNamesAndKeepsShape() {
    assertEquals(recipesOnly, ToolIdentity.output(RecipesOnly.serializer().descriptor))
    assertEquals(recipesOnly, ToolIdentity.output(SameShapeAsRecipesOnly.serializer().descriptor))
  }

  @Test
  fun hintFieldsChangeTheOutputRendering() {
    val withHints = ToolIdentity.output(SearchRecipesOutput.serializer().descriptor)
    assertEquals(
      "{recipes(r,nn):[{id(r,nn):STRING,title(r,nn):STRING,prepMinutes(r,nn):INT," +
        "tags(r,nn):[STRING]}],matchesWithoutQuery(o,n):INT,queryMatchedNothing(o,n):BOOLEAN}",
      withHints,
    )
    assertNotEquals(recipesOnly, withHints)
  }

  @Test
  fun nullabilityAloneChangesTheOutputRendering() {
    val nonNullable = ToolIdentity.output(NonNullableField.serializer().descriptor)
    val nullable = ToolIdentity.output(NullableField.serializer().descriptor)
    assertEquals("{a(o,nn):INT}", nonNullable)
    assertEquals("{a(o,n):INT}", nullable)
    assertNotEquals(nonNullable, nullable)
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
