package es.wiyarmir.pizco.example.device

import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.budget.BudgetLimit
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.model.llama.EffectGrade
import es.wiyarmir.pizco.model.llama.FinalGrade
import es.wiyarmir.pizco.model.llama.ResponseGrade
import es.wiyarmir.pizco.model.llama.RunTerminal
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunFailure
import es.wiyarmir.pizco.runtime.RunResult
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The schema and the Kotlin type are one contract in two languages: `DeviceAttempt.kt` is what the
 * Android suite writes and `device-attempt.schema.json` is what the iOS suite (Task 8) and any
 * reader of `docs/evidence/` go by. This test is what keeps them in step — field by field, required
 * by required, enum value by enum value — so neither can gain, lose or rename anything alone.
 */
class DeviceAttemptSchemaTest {

  private val schemaFile: File = File(scenariosDir(), "device-attempt.schema.json")

  private val schema: JsonObject =
    DeviceAttempt.JSON.parseToJsonElement(schemaFile.readText()).jsonObject

  @Test
  fun theSchemaAndTheKotlinTypeDeclareTheSameFields() {
    assertMatches(DeviceAttempt.serializer().descriptor, schema, "DeviceAttempt")
  }

  @Test
  fun theSchemaDeclaresFormatOne() {
    assertEquals(
      JsonArray(listOf(JsonPrimitive(DeviceAttempt.FORMAT))),
      schema.getValue("properties").jsonObject.getValue("format").jsonObject.getValue("enum"),
    )
  }

  /**
   * The terminal vocabulary the schema prescribes (R-220), pinned here so neither writer can drift
   * back to a language's own spelling: Android wrote `Exhausted`, the Kotlin class's simple name,
   * and iOS wrote `exhausted` with the limit dropped, for the same run.
   */
  @Test
  fun theTerminalVocabularyIsTheOneTheSchemaDescribes() {
    val runId = RunId("r")
    val usage = BudgetUsage()
    assertEquals(null, RunTerminal.label(null))
    assertEquals("completed", RunTerminal.label(RunResult.Completed(runId, "ok", usage)))
    assertEquals("awaiting_input", RunTerminal.label(RunResult.AwaitingInput(runId, "?", usage)))
    assertEquals(
      "exhausted(WALL_DEADLINE)",
      RunTerminal.label(RunResult.Exhausted(runId, BudgetLimit.WALL_DEADLINE, usage)),
    )
    assertEquals(
      "exhausted(REPAIRS)",
      RunTerminal.label(RunResult.Exhausted(runId, BudgetLimit.REPAIRS, usage)),
    )
    assertEquals(
      "failed(model_error)",
      RunTerminal.label(
        RunResult.Failed(runId, RunFailure(FailureCodes.MODEL_ERROR, "boom"), usage)
      ),
    )
    assertEquals("busy", RunTerminal.label(RunResult.Busy(runId)))

    // And the schema says so, in the field the record carries it in.
    val described =
      schema
        .getValue("definitions")
        .jsonObject
        .getValue("finalGrade")
        .jsonObject
        .getValue("properties")
        .jsonObject
        .getValue("terminal")
        .jsonObject
        .getValue("description")
        .jsonPrimitive
        .content
    listOf("completed", "awaiting_confirmation", "exhausted(<limit>)", "failed(<code>)").forEach {
      assertTrue(described.contains(it), "the schema's terminal description must name $it")
    }
  }

  /** A complete record round-trips through the very check the instrumented suite applies. */
  @Test
  fun aWrittenRecordValidatesAgainstTheSchema() {
    val record =
      DeviceAttempt(
        format = DeviceAttempt.FORMAT,
        scenario = "straightforward-add",
        mode = AttemptMode.CONSTRAINED,
        repeat = 1,
        warmUp = true,
        outcome = AttemptOutcome.PASSED,
        grades =
          AttemptGrades(
            responses =
              listOf(
                ResponseGrade(
                  index = 0,
                  envelope = EnvelopeGrade.VALID,
                  arguments = ArgumentGrade.VALID,
                  effect =
                    EffectGrade(
                      policyOutcomes = listOf("add_item: completed(success)"),
                      predicateRefs = listOf("ledgerLength"),
                    ),
                )
              ),
            envelopeCounts = mapOf("VALID" to 1),
            argumentCounts = mapOf("VALID" to 1),
            final = FinalGrade(terminal = "completed", status = "passed"),
          ),
        predicates = listOf(PredicateVerdict("ledgerLength", passed = true, detail = "1")),
        cancellation = null,
        device = DeviceIdentity("Pixel 11 Pro", "Android 16", "cpu", BuildConfiguration.RELEASE),
        thermalState = "THERMAL_STATUS_NONE",
        loadCloseCycles =
          listOf(
            CloseCycle(1, 412_000_000, 430_000_000, "after close, cycle 1 of 3"),
            CloseCycle(2, 414_000_000, 431_000_000, "after close, cycle 2 of 3"),
            CloseCycle(3, null, null, "after close, cycle 3 of 3; PSS unavailable"),
          ),
        measures =
          listOf(
            Measure(MeasureTerm.MODEL_LOAD, 812.0, MeasureUnit.MILLISECONDS, null),
            Measure(
              MeasureTerm.PSS_SAMPLED,
              1.43e9,
              MeasureUnit.BYTES,
              "sampled every 500 ms over load plus generation",
            ),
            Measure(MeasureTerm.DECODE_RATE, 18.4, MeasureUnit.TOKENS_PER_SECOND, null),
            Measure(MeasureTerm.PROMPT_TOKENS, 412.0, MeasureUnit.TOKENS, null),
            Measure(MeasureTerm.CONTEXT_OCCUPANCY, 0.1, MeasureUnit.RATIO, "412 of nCtx 4096"),
            Measure(MeasureTerm.NATIVE_FIRST_TOKEN, null, MeasureUnit.MILLISECONDS, "no token"),
          ),
      )
    val encoded =
      DeviceAttempt.JSON.parseToJsonElement(
        DeviceAttempt.JSON.encodeToString(DeviceAttempt.serializer(), record)
      )
    assertEquals(emptyList(), JsonSchemaCheck.violations(encoded, schema))
  }

  /** The check must refuse, or the assertion above proves nothing. */
  @Test
  fun theCheckRefusesAMissingFieldAnUnknownOneAndAValueOutsideItsVocabulary() {
    val valid =
      DeviceAttempt.JSON.parseToJsonElement(
          DeviceAttempt.JSON.encodeToString(
            DeviceAttempt.serializer(),
            DeviceAttempt(
              format = DeviceAttempt.FORMAT,
              scenario = "s",
              mode = AttemptMode.CONSTRAINED,
              repeat = 1,
              warmUp = false,
              outcome = AttemptOutcome.PASSED,
              grades = AttemptGrades(),
              cancellation = null,
              device = DeviceIdentity("m", "o", "cpu", BuildConfiguration.DEBUG),
              thermalState = null,
              loadCloseCycles = null,
            ),
          )
        )
        .jsonObject

    assertTrue(
      JsonSchemaCheck.violations(JsonObject(valid - "outcome"), schema).single().contains("outcome")
    )
    assertTrue(
      JsonSchemaCheck.violations(JsonObject(valid + ("extra" to JsonPrimitive(1))), schema)
        .single()
        .contains("extra")
    )
    assertTrue(
      JsonSchemaCheck.violations(JsonObject(valid + ("mode" to JsonPrimitive("greedy"))), schema)
        .single()
        .contains("greedy")
    )
  }

  /** Walks a serializer's descriptor against the schema node that describes it. */
  private fun assertMatches(descriptor: SerialDescriptor, node: JsonObject, path: String) {
    val resolved = resolve(node)
    if (descriptor.kind == SerialKind.ENUM) {
      assertEquals(
        (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }.toSet(),
        resolved.getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet(),
        "$path: enum values",
      )
      return
    }
    if (descriptor.kind != StructureKind.CLASS && descriptor.kind != StructureKind.OBJECT) return

    val properties = resolved.getValue("properties").jsonObject
    val names = (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }
    assertEquals(names.toSet(), properties.keys, "$path: properties")

    val mandatory =
      (0 until descriptor.elementsCount)
        .filterNot { descriptor.isElementOptional(it) }
        .map { descriptor.getElementName(it) }
        .toSet()
    assertEquals(
      mandatory,
      resolved["required"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet(),
      "$path: required is exactly the fields with no Kotlin default",
    )
    assertEquals(
      JsonPrimitive(false),
      resolved["additionalProperties"],
      "$path: the record is closed, so the schema must say so",
    )

    names.forEachIndexed { index, name ->
      var element = descriptor.getElementDescriptor(index)
      var child = properties.getValue(name).jsonObject
      // A nullable object is written `anyOf: [ {$ref}, {type: null} ]`; follow the reference.
      child["anyOf"]
        ?.jsonArray
        ?.firstOrNull { "\$ref" in it.jsonObject }
        ?.let { child = it.jsonObject }
      if (element.kind == StructureKind.LIST) {
        element = element.getElementDescriptor(0)
        child = resolve(child)["items"]?.jsonObject ?: return@forEachIndexed
      }
      assertMatches(element, child, "$path.$name")
    }
  }

  private fun resolve(node: JsonObject): JsonObject {
    val reference = node["\$ref"]?.jsonPrimitive?.content ?: return node
    return reference
      .removePrefix("#/")
      .split('/')
      .fold(schema as kotlinx.serialization.json.JsonElement) { current, segment ->
        current.jsonObject.getValue(segment)
      }
      .jsonObject
  }
}

/**
 * The shared scenario directory, handed to the test by `app/build.gradle.kts` so neither the test
 * nor the working directory has to guess where the repository root is.
 */
internal fun scenariosDir(): File {
  val path =
    checkNotNull(System.getProperty("pizco.deviceScenarios")) {
      "the pizco.deviceScenarios system property is not set; app/build.gradle.kts sets it"
    }
  return File(path).also { check(it.isDirectory) { "$it is not a directory" } }
}
