package es.wiyarmir.pizco.example.domain

import es.wiyarmir.pizco.schema.toJsonSchema
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class OperationKeyTest {
  private val tool = AddItemTool(ShoppingList())

  @Test
  fun sameRequestIdWithReorderedArgumentsYieldsTheSameKey() {
    // Argument order is a property of the model's JSON; the decoded input is the same operation.
    val a = AddItemInput(name = "milk", quantity = 2, requestId = "r-1")
    val b = AddItemInput(requestId = "r-1", quantity = 2, name = "milk")

    assertEquals(tool.operationKey(a), tool.operationKey(b))
    assertEquals("add_item:r-1", tool.operationKey(a))
  }

  @Test
  fun differentRequestIdsYieldDifferentKeysForTheSameItem() {
    val first = AddItemInput(name = "milk", quantity = 2, requestId = "r-1")
    val second = AddItemInput(name = "milk", quantity = 2, requestId = "r-2")

    assertNotEquals(tool.operationKey(first), tool.operationKey(second))
  }

  @Test
  fun schemaRendersTheThreeRequiredProperties() {
    val json = tool.inputSchema.toJsonSchema()

    val properties = json.getValue("properties").jsonObject
    assertEquals(setOf("name", "quantity", "request_id"), properties.keys)
    val required = json.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet()
    assertEquals(setOf("name", "quantity", "request_id"), required)
    assertEquals(
      1,
      properties.getValue("quantity").jsonObject.getValue("minimum").jsonPrimitive.int,
    )
    assertEquals(
      99,
      properties.getValue("quantity").jsonObject.getValue("maximum").jsonPrimitive.int,
    )
    assertTrue(json.containsKey("additionalProperties"))
  }

  @Test
  fun validateRejectsBlankNamesAndOutOfRangeQuantities() {
    assertIs<es.wiyarmir.pizco.tool.ValidationResult.Invalid>(
      tool.validate(AddItemInput(" ", 1, "r-1"))
    )
    assertIs<es.wiyarmir.pizco.tool.ValidationResult.Invalid>(
      tool.validate(AddItemInput("milk", 0, "r-1"))
    )
    assertIs<es.wiyarmir.pizco.tool.ValidationResult.Invalid>(
      tool.validate(AddItemInput("milk", 100, "r-1"))
    )
    assertEquals(
      es.wiyarmir.pizco.tool.ValidationResult.Valid,
      tool.validate(AddItemInput("milk", 2, "r-1")),
    )
  }
}
