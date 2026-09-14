package es.wiyarmir.pizco.interop.apple

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A handler that is never invoked: these tests only exercise registration. */
private object InertHandler : ToolHandler {
  override fun validate(inputJson: String): ValidationOutcome = ValidationOutcome(true, null)

  override fun operationKey(inputJson: String): String? = null

  override fun start(
    inputJson: String,
    context: ToolContext,
    completion: ToolCompletion,
  ): HostCancelToken? = null
}

private const val VALID_SCHEMA =
  """{"type":"object","properties":{"a":{"type":"string"}},"required":["a"],""" +
    """"additionalProperties":false}"""

private fun binding(
  name: String,
  version: Int = 1,
  schema: String = VALID_SCHEMA,
  kind: ToolKind = ToolKind.READ,
): ToolBinding =
  ToolBinding(ToolDefinition(name, version, "does $name", kind, schema), InertHandler)

/**
 * Registry validation is generic (spec §2.4): names, versions and the schema subset. Reserved names
 * are deliberately not checked — they belong to the model adapter, so a registry can be reused.
 */
class ToolRegistryHandleTest {

  @Test
  fun aValidSetOfBindingsYieldsARegistryWhoseCoreNamesMatch() {
    val outcome =
      ToolRegistryHandle.build(
        listOf(binding("read_note"), binding("write_note", version = 3, kind = ToolKind.WRITE))
      )

    assertTrue(outcome.errors.isEmpty(), outcome.errors.joinToString { it.message })
    val registry = assertNotNull(outcome.registry)
    assertEquals(setOf("read_note", "write_note"), registry.names)
    assertEquals(setOf("read_note", "write_note"), registry.core.names)
    assertEquals(3, registry.core["write_note"]!!.spec.version)
  }

  @Test
  fun everyRegistrationProblemIsReportedTogetherAndNoRegistryIsBuilt() {
    val outcome =
      ToolRegistryHandle.build(
        listOf(
          binding("duplicate"),
          binding("duplicate"),
          binding(""),
          binding("zero_version", version = 0),
          binding(
            "bad_schema",
            schema = """{"type":"object","properties":{"a":{"pattern":"^x"}}}""",
          ),
        )
      )

    assertNull(outcome.registry)
    assertEquals(
      listOf("duplicate", "", "zero_version", "bad_schema"),
      outcome.errors.map { it.name },
    )
    assertEquals("duplicate tool name", outcome.errors[0].message)
    assertNull(outcome.errors[0].path)
    assertEquals("tool name must not be empty", outcome.errors[1].message)
    assertTrue(outcome.errors[2].message.startsWith("tool version must be at least 1"))
    // The schema error carries the path of the offending construct, not just the tool name: the
    // property has no "type", so the whole property schema is what is unsupported.
    assertEquals("/properties/a", outcome.errors[3].path)
  }

  @Test
  fun aBlankNameCountsAsEmptyRatherThanAsAName() {
    val outcome = ToolRegistryHandle.build(listOf(binding("   ")))

    assertNull(outcome.registry)
    assertEquals("tool name must not be empty", outcome.errors.single().message)
  }

  @Test
  fun aSchemaErrorAloneStillSuppressesTheRegistry() {
    val outcome =
      ToolRegistryHandle.build(
        listOf(binding("ok"), binding("nope", schema = """{"type":"string"}"""))
      )

    assertNull(outcome.registry)
    val error = outcome.errors.single()
    assertEquals("nope", error.name)
    assertEquals("", error.path)
    assertEquals("the top-level schema must be an object schema", error.message)
  }

  @Test
  fun anEmptyRegistryIsValid() {
    val outcome = ToolRegistryHandle.build(emptyList())

    assertTrue(outcome.errors.isEmpty())
    assertEquals(emptySet(), assertNotNull(outcome.registry).names)
  }
}
