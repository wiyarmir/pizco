package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.UNCAPPED_LABEL
import es.wiyarmir.pizco.evaluation.live.line
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.SerializationException

/** The five budgets of M4.4 §1.2: "not stated" and "stated uncapped" never collapse. */
class ScenarioBudgetsTest {
  private fun decode(json: String): ScenarioBudgets =
    PizcoJson.decodeFromString(ScenarioBudgets.serializer(), json)

  @Test
  fun statedUncappedAndNotStatedDecodeApart() {
    assertEquals(
      OutputTokenLimit.Uncapped,
      decode("""{"maxOutputTokens":"uncapped"}""").maxOutputTokens,
    )
    assertNull(decode("""{"maxTurns":13}""").maxOutputTokens)
    assertEquals(
      OutputTokenLimit.Capped(256),
      decode("""{"maxOutputTokens":256}""").maxOutputTokens,
    )
  }

  @Test
  fun zeroNegativeOrUnknownOutputLimitIsRefused() {
    for (value in listOf("0", "-1", "\"none\"")) {
      assertFailsWith<SerializationException>(value) { decode("""{"maxOutputTokens":$value}""") }
    }
  }

  @Test
  fun aStatedLimitReencodesInItsFileForm() {
    val stated =
      ScenarioBudgets(13, 12, 90_000, maxRepairs = 1, maxOutputTokens = OutputTokenLimit.Uncapped)
    val json = PizcoJson.encodeToString(ScenarioBudgets.serializer(), stated)
    assertEquals(
      """{"maxTurns":13,"maxToolCalls":12,"wallDeadlineMillis":90000,"maxRepairs":1,"maxOutputTokens":"uncapped"}""",
      json,
    )
    assertEquals(stated, decode(json))
    val capped = stated.copy(maxOutputTokens = OutputTokenLimit.Capped(256))
    assertEquals(capped, decode(PizcoJson.encodeToString(ScenarioBudgets.serializer(), capped)))
  }

  @Test
  fun toBudgetsPassesStatedValuesThrough() {
    val uncapped = ScenarioBudgets(13, 12, 90_000, 1, OutputTokenLimit.Uncapped).toBudgets()
    assertEquals(1, uncapped.maxRepairs)
    assertNull(uncapped.maxOutputTokens)
    assertEquals(90.seconds, uncapped.wallDeadline)
    assertEquals(13, uncapped.maxTurns)
    assertEquals(12, uncapped.maxToolCalls)

    val capped = ScenarioBudgets(13, 12, 90_000, 2, OutputTokenLimit.Capped(256)).toBudgets()
    assertEquals(256, capped.maxOutputTokens)
    assertEquals(2, capped.maxRepairs)
  }

  @Test
  fun notStatedFallsBackToCoreDefaultsAtRunTime() {
    val budgets = ScenarioBudgets(13, 12, 90_000).toBudgets()
    assertEquals(Budgets().maxRepairs, budgets.maxRepairs)
    assertEquals(Budgets().maxOutputTokens, budgets.maxOutputTokens)
  }

  @Test
  fun aLegacyBudgetReencodesByteIdentically() {
    val legacy = """{"maxTurns":13,"maxToolCalls":12,"wallDeadlineMillis":90000}"""
    assertEquals(legacy, PizcoJson.encodeToString(ScenarioBudgets.serializer(), decode(legacy)))
  }

  @Test
  fun notStatedPrintsNotRecordedNeverTheDefault() {
    assertEquals(
      "maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000, maxRepairs not recorded, " +
        "maxOutputTokens not recorded",
      BudgetRecord(13, 12, 90000).line(),
    )
    val stated = BudgetRecord(13, 12, 90000, 1, OutputTokenLimit.Uncapped).line()
    assertTrue(stated.endsWith("maxRepairs 1, maxOutputTokens $UNCAPPED_LABEL"), stated)
    assertEquals(
      "uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)",
      UNCAPPED_LABEL,
      "the label the spec prescribes",
    )
    assertTrue(
      BudgetRecord(13, 12, 90000, 1, OutputTokenLimit.Capped(256))
        .line()
        .endsWith("maxOutputTokens 256")
    )
  }
}
