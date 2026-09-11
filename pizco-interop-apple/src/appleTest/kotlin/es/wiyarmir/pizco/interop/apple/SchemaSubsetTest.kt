package es.wiyarmir.pizco.interop.apple

import arrow.core.Either
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.schema.toJsonSchema
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The declarable schema subset (spec §2.4). Two properties, both asserted here: every core [Schema]
 * round-trips through its own `toJsonSchema()` rendering, and every construct outside the subset is
 * rejected with the path of the construct that caused it.
 */
class SchemaSubsetTest {

  private fun roundTrip(schema: Schema.Obj) {
    val rendered = schema.toJsonSchema().toString()
    val parsed = SchemaSubset.parse(rendered)
    assertEquals(schema, assertIs<Either.Right<Schema.Obj>>(parsed).value, rendered)
  }

  private fun rejects(json: String, path: String) {
    val parsed = SchemaSubset.parse(json)
    val error = assertIs<Either.Left<SchemaError>>(parsed).value
    assertEquals(path, error.path, "message was: ${error.message}")
  }

  /** Wraps one property schema in the object schema the subset requires at the top level. */
  private fun withProperty(schema: String): String =
    """{"type":"object","properties":{"x":$schema},"required":["x"],"additionalProperties":false}"""

  // ---- round trips -------------------------------------------------------------------------

  @Test
  fun everyScalarShapeRoundTrips() {
    roundTrip(
      Schema.Obj(
        properties =
          mapOf(
            "plain" to Schema.Str(),
            "enumerated" to
              Schema.Str(
                description = "one of three",
                enum = listOf("a", "b", "c"),
                minLength = 1,
                maxLength = 8,
              ),
            "flag" to Schema.Bool(description = "a boolean"),
            "ratio" to Schema.Num(description = "a number", minimum = -1.5, maximum = 2.25),
            "count" to Schema.Int(description = "an integer", minimum = 0, maximum = 100),
          )
      )
    )
  }

  @Test
  fun anArrayOfObjectsRoundTrips() {
    roundTrip(
      Schema.Obj(
        properties =
          mapOf(
            "rows" to
              Schema.Arr(
                items =
                  Schema.Obj(
                    properties = mapOf("id" to Schema.Str(), "size" to Schema.Int()),
                    required = setOf("id"),
                  ),
                description = "the rows",
                minItems = 1,
                maxItems = 10,
              )
          )
      )
    )
  }

  @Test
  fun aNestedObjectWithANonDefaultRequiredRoundTrips() {
    roundTrip(
      Schema.Obj(
        properties =
          mapOf(
            "outer" to
              Schema.Obj(
                properties =
                  mapOf(
                    "kept" to Schema.Str(),
                    "optional" to Schema.Bool(),
                    "gone" to Schema.Int(),
                  ),
                required = setOf("kept"),
                description = "nested",
              )
          ),
        required = emptySet(),
        description = "the whole thing",
      )
    )
  }

  @Test
  fun anObjectWhoseRequiredIsTheDefaultRoundTripsToTheSameDefault() {
    // `Schema.Obj.required` defaults to every property key and the rendering always emits the
    // list, so a parser that dropped it would silently make everything optional.
    val schema = Schema.Obj(properties = mapOf("a" to Schema.Str(), "b" to Schema.Int()))
    assertEquals(setOf("a", "b"), schema.required)
    roundTrip(schema)
  }

  @Test
  fun anAbsentRequiredMeansEveryProperty() {
    val parsed =
      SchemaSubset.parse(
        """{"type":"object","properties":{"a":{"type":"string"},"b":{"type":"integer"}}}"""
      )
    assertEquals(
      Schema.Obj(properties = mapOf("a" to Schema.Str(), "b" to Schema.Int())),
      assertIs<Either.Right<Schema.Obj>>(parsed).value,
    )
  }

  @Test
  fun nullableOfEveryShapeRoundTrips() {
    roundTrip(
      Schema.Obj(
        properties =
          mapOf(
            "str" to Schema.Nullable(Schema.Str(enum = listOf("a"))),
            "bool" to Schema.Nullable(Schema.Bool(), description = "maybe"),
            "num" to Schema.Nullable(Schema.Num(minimum = 0.0)),
            "int" to Schema.Nullable(Schema.Int(maximum = 9)),
            "arr" to Schema.Nullable(Schema.Arr(items = Schema.Str())),
            "obj" to Schema.Nullable(Schema.Obj(properties = mapOf("a" to Schema.Bool()))),
            "nested" to Schema.Nullable(Schema.Nullable(Schema.Str())),
          )
      )
    )
  }

  // ---- rejections --------------------------------------------------------------------------

  @Test
  fun aRefIsRejectedAtTheSchemaThatCarriesIt() {
    rejects(withProperty("""{"${'$'}ref":"#/definitions/x"}"""), "/properties/x")
  }

  @Test
  fun oneOfIsRejectedAtTheSchemaThatCarriesIt() {
    rejects(
      withProperty("""{"oneOf":[{"type":"string"},{"type":"integer"}]}"""),
      "/properties/x",
    )
  }

  @Test
  fun allOfIsRejectedAtTheSchemaThatCarriesIt() {
    rejects(withProperty("""{"allOf":[{"type":"string"}]}"""), "/properties/x")
  }

  @Test
  fun patternIsRejectedAtItsKeyword() {
    rejects(withProperty("""{"type":"string","pattern":"^a"}"""), "/properties/x/pattern")
  }

  @Test
  fun formatIsRejectedAtItsKeyword() {
    rejects(withProperty("""{"type":"string","format":"date-time"}"""), "/properties/x/format")
  }

  @Test
  fun constIsRejectedAtItsKeyword() {
    rejects(withProperty("""{"type":"string","const":"a"}"""), "/properties/x/const")
  }

  @Test
  fun aTypeArrayIsRejectedAtTheTypeKeyword() {
    rejects(withProperty("""{"type":["string","null"]}"""), "/properties/x/type")
  }

  @Test
  fun anUnknownTypeIsRejectedAtTheTypeKeyword() {
    rejects(withProperty("""{"type":"tuple"}"""), "/properties/x/type")
  }

  @Test
  fun openAdditionalPropertiesIsRejectedAtItsKeyword() {
    rejects(
      withProperty("""{"type":"object","properties":{},"additionalProperties":true}"""),
      "/properties/x/additionalProperties",
    )
  }

  @Test
  fun aSchemaValuedAdditionalPropertiesIsRejectedAtItsKeyword() {
    rejects(
      withProperty(
        """{"type":"object","properties":{},"additionalProperties":{"type":"string"}}"""
      ),
      "/properties/x/additionalProperties",
    )
  }

  @Test
  fun anAnyOfWithThreeEntriesIsRejectedAtTheAnyOfKeyword() {
    rejects(
      withProperty("""{"anyOf":[{"type":"string"},{"type":"null"},{"type":"integer"}]}"""),
      "/properties/x/anyOf",
    )
  }

  @Test
  fun anAnyOfWhoseSecondEntryIsNotTheNullSchemaIsRejected() {
    rejects(
      withProperty("""{"anyOf":[{"type":"string"},{"type":"integer"}]}"""),
      "/properties/x/anyOf",
    )
  }

  @Test
  fun aNonObjectTopLevelSchemaIsRejectedAtTheRoot() {
    rejects("""{"type":"string"}""", "")
  }

  @Test
  fun aNullableTopLevelSchemaIsRejectedAtTheRoot() {
    rejects("""{"anyOf":[{"type":"object","properties":{}},{"type":"null"}]}""", "")
  }

  @Test
  fun malformedJsonIsRejectedAtTheRoot() {
    rejects("""{"type":""", "")
  }

  @Test
  fun aDeeplyNestedRejectionNamesItsFullPath() {
    rejects(
      """{"type":"object","properties":{"rows":{"type":"array","items":{"type":"object",""" +
        """"properties":{"count":{"type":"integer","minimum":"nope"}}}}}}""",
      "/properties/rows/items/properties/count/minimum",
    )
  }
}
