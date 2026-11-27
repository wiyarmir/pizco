package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.corpus.CorpusFiles
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir

/**
 * The mechanism measures and `ARMS.md` over the committed M4.4 smoke run 1 (Task 8 Minor 4, Task
 * 13): real B, C and A+B records must not break `campaign report` on batch 1. The store is a copy,
 * so nothing is written into the committed directory. Nothing here is a model outcome.
 */
class SmokeRecordsTest {
  private val runDir: Path = Paths.get(System.getProperty("smoke.run.dir") ?: "smoke-run-1")
  private val smokeDir: Path = Paths.get(System.getProperty("smoke.dir") ?: "smoke-v1")

  @TempDir lateinit var temp: Path

  private fun store(): CampaignStore {
    val copy = temp.resolve("run-1")
    runDir.toFile().copyRecursively(copy.toFile())
    return CampaignStore(copy)
  }

  private val v2 = setOf("B", "C", "A+B")

  @Test
  fun mechanismMeasuresEveryCommittedSmokeRecord() {
    val attempts = store().attempts()
    assertEquals(160, attempts.size)
    assertEquals(
      mapOf("A0" to 32, "A" to 32, "B" to 32, "C" to 32, "A+B" to 32),
      attempts.groupingBy { it.entry.contractId }.eachCount(),
    )
    val hinted =
      attempts
        .groupBy { it.entry.contractId }
        .mapValues { (_, group) -> group.sumOf { Mechanism.of(it.record).hintedSearches } }
    assertTrue(hinted.getValue("B") > 0, "B: $hinted")
    assertTrue(hinted.getValue("A+B") > 0, "A+B: $hinted")
    assertEquals(0, hinted.getValue("A0") + hinted.getValue("A") + hinted.getValue("C"), "$hinted")
  }

  @Test
  fun armsReportIsWrittenOverTheCommittedSmokeRun() {
    val store = store()
    val tasks = CorpusFiles.loadAll(smokeDir, graded = false).associateBy { it.id }
    val arms =
      ArmsReport.markdown(
        store.manifest(),
        store.attempts(),
        CampaignStats.observations(store, tasks),
        store.progress(),
      )
    val mechanism = arms.substringAfter("## Mechanism")
    assertTrue(arms.contains("## Mechanism"))
    for (arm in listOf("A0", "A", "B", "C", "A+B")) {
      for (model in listOf("candidate", "reference")) {
        assertTrue(mechanism.contains("\n| $arm | $model | 16 |"), "no Mechanism row $arm $model")
      }
    }
  }

  @Test
  fun cMatchesTheTagThatBReportsAsAnEmptyQuery() {
    val attempts = store().attempts()
    fun quickSearches(contract: String) =
      attempts
        .filter { it.entry.contractId == contract }
        .flatMap { checkNotNull(Mechanism.searchResults(it.record)) }
        .filter { (search, _) ->
          search.arguments?.let {
            it["query"]?.jsonPrimitive?.content == "quick" && it["tags"].toString() == "[\"quick\"]"
          } == true
        }
    val c = quickSearches("C")
    assertTrue(c.isNotEmpty())
    assertTrue(c.all { (_, output) -> output!!.startsWith("{\"recipes\":[{") }, "$c")
    val b = quickSearches("B") + quickSearches("A+B")
    assertTrue(b.isNotEmpty())
    assertTrue(
      b.all { (_, output) ->
        output!!.startsWith(Mechanism.EMPTY_SEARCH_OUTPUT) &&
          output.contains("\"queryMatchedNothing\":true")
      },
      "$b",
    )
  }

  @Test
  fun aConstrainedSaveExecutedUnderEveryVersionTwoContract() {
    val saved =
      store()
        .attempts()
        .filter { it.entry.cell.grammar == LlamaMode.CONSTRAINED && it.entry.contractId in v2 }
        .filter { attempt ->
          attempt.record.trace.any {
            it.toolName == DinnerToolNames.SAVE_PLAN && it.dispatched && it.outcomeCode == null
          } && attempt.record.finalState?.plans?.isNotEmpty() == true
        }
    assertEquals(v2, saved.map { it.entry.contractId }.toSet())
  }
}
