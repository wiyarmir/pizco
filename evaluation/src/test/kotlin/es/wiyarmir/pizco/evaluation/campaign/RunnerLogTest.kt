package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Hardware
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelProbe
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir

/**
 * M4.4 §1.4: the append-only `runner.jsonl` and the stop record `progress.json` derives from it.
 */
class RunnerLogTest {
  @TempDir lateinit var root: Path

  private val log
    get() = root.resolve("runner.jsonl")

  private val time = AtomicLong(100)
  private val served = AtomicInteger()

  private fun task(id: String) =
    Scenario(
      id = id,
      version = 1,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = listOf(ConversationEntry("plan two vegetarian dinners")),
      expected = Expectation(ExpectedOutcome.completed),
      category = TaskCategory.straightforward,
    )

  /** Scripted models; [onServe] runs inside each attempt, before the adapter exists. */
  private fun models(
    steps: List<ScriptedStep> = listOf(ScriptedModelAdapter.text("Ok.")),
    onServe: () -> Unit = {},
  ): Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> =
    ModelRole.entries
      .flatMap { role -> LlamaMode.entries.map { role to it } }
      .associateWith { (role, mode) ->
        ModelUnderTest(
          name = role.name,
          adapterFactory = { _, _ ->
            served.incrementAndGet()
            onServe()
            ScriptedModelAdapter(steps)
          },
          infoProbe = {
            ModelProbe(
              ModelRecord(
                name = role.name,
                digest = "digest-${role.name}",
                servingConfig = """{"mode":"${mode.label}"}""",
              )
            )
          },
        )
      }

  private fun store(): CampaignStore =
    CampaignStore(root).also {
      it.create(
        CampaignManifest(
          evaluationVersion = "eval-test",
          corpusVersion = "test",
          corpusHash = "hash",
          frozenCommit = null,
          headCommit = "head",
          createdAt = 0,
          deadlineEpochMillis = null,
          repeats = 1,
          seedBase = 1,
          cells = ALL_CELLS.map { cell -> "${cell.tools.name}/${cell.grammar.label}" },
          candidate = ModelRecord("candidate", digest = "digest-candidate"),
          reference = ModelRecord("reference", digest = "digest-reference"),
          engineBuild = "test",
          budgets = BudgetRecord(8, 8, 60_000),
          plan = CampaignPlan.build(listOf("a"), 1, seedBase = 1),
        )
      )
    }

  private fun runner(
    store: CampaignStore,
    tasks: Map<String, Scenario> = mapOf("a" to task("a")),
    models: Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> = models(),
  ) =
    CampaignRunner(
      store = store,
      tasks = tasks,
      models = models,
      executor =
        AttemptExecutor(
          clock = TimeSource.Monotonic,
          epochClock = EpochClock { System.currentTimeMillis() },
          hardware = Hardware(),
          ingredients = IngredientMap(emptyMap(), emptyMap()),
          onEvent = {},
        ),
      now = { time.get() },
    )

  private fun lines(): List<String> {
    assertTrue(log.exists(), "the runner writes runner.jsonl")
    return log.readText().lines().filter { it.isNotEmpty() }
  }

  private fun storedProgress(): Progress =
    ReportJson.decodeFromString(Progress.serializer(), root.resolve("progress.json").readText())

  @Test
  fun aCompleteRunAppendsOneStartAndOneCompleteStop() = runBlocking {
    val store = store()

    val progress = runner(store, models = models(onServe = { time.set(200) })).run("run-1")

    assertEquals(
      listOf(
        """{"type":"start","invocation":"run-1","runnerStartedAt":100}""",
        """{"type":"stop","invocation":"run-1","stoppedAt":200,"reason":"complete"}""",
      ),
      lines(),
    )
    val expected = listOf(StopRecord("run-1", 100, 200, StopReason.complete))
    assertEquals(expected, progress.stops)
    assertEquals(expected, storedProgress().stops, "progress.json carries the stop record")
    assertEquals(false, progress.runnerLogTruncated)
    assertEquals(store.attempts().maxOf { it.record.finishedAt }, progress.lastAttemptFinishedAt)
    assertEquals(progress.lastAttemptFinishedAt, progress.finishedAt)
  }

  @Test
  fun aKilledInvocationLeavesAStartWithoutAStopKeptThroughALaterResume() = runBlocking {
    val store = store()
    val killed = """{"type":"start","invocation":"killed","runnerStartedAt":5}""" + "\n"
    log.writeText(killed)

    val progress = runner(store).run("resume")

    assertEquals(
      listOf(
        StopRecord("killed", 5, null, null),
        StopRecord("resume", 100, 100, StopReason.complete),
      ),
      progress.stops,
    )
    assertContentEquals(
      killed.encodeToByteArray(),
      log.readBytes().copyOfRange(0, killed.length),
      "the killed invocation's line is never rewritten",
    )
    assertEquals(3, lines().size)
    assertEquals(progress.stops, storedProgress().stops, "progress.json carries the killed stop")
    val killedOnDisk =
      Json.parseToJsonElement(root.resolve("progress.json").readText())
        .jsonObject
        .getValue("stops")
        .jsonArray[0]
        .jsonObject
    assertEquals(JsonNull, killedOnDisk["stoppedAt"], "written as an explicit null")
    assertEquals(JsonNull, killedOnDisk["reason"], "written as an explicit null")
  }

  @Test
  fun aTruncatedLastLineIsReportedNotRepaired() = runBlocking {
    val store = store()
    runner(store).run("run-1")
    assertEquals(2, lines().size)
    Files.writeString(log, """{"type":"stop","invo""", StandardOpenOption.APPEND)
    val before = log.readBytes()

    store.writeProgress()

    assertEquals(true, storedProgress().runnerLogTruncated)
    assertEquals(
      listOf(StopRecord("run-1", 100, 100, StopReason.complete)),
      storedProgress().stops,
    )
    assertContentEquals(before, log.readBytes(), "the truncated line is not repaired")
  }

  @Test
  fun aResumeAfterATruncatedLineAppendsOnAFreshLineAndLeavesTheFragment() = runBlocking {
    val store = store()
    runner(store).run("run-1")
    assertEquals(2, lines().size)
    Files.writeString(log, """{"type":"stop","invo""", StandardOpenOption.APPEND)
    val before = log.readBytes()

    val progress = runner(store).run("run-2")

    val after = log.readBytes()
    assertContentEquals(before, after.copyOfRange(0, before.size), "no earlier byte changes")
    assertEquals(
      """{"type":"stop","invo""",
      log.readText().lines()[2],
      "the fragment stays its own line",
    )
    assertEquals("", log.readText().lines()[3], "an empty line marks the runner's own separator")
    assertEquals(
      listOf("run-1", "run-2"),
      progress.stops?.map { it.invocation },
      "the resume's own lines decode",
    )
    assertEquals(StopReason.complete, progress.stops?.last()?.reason)
    assertEquals(true, progress.runnerLogTruncated, "the fragment is still reported")
  }

  @Test
  fun anExceptionLeavingRunRecordsAnErrorStopAndIsRethrown() = runBlocking {
    val store = store()

    assertFailsWith<IllegalStateException> { runner(store, tasks = emptyMap()).run("broken") }

    assertTrue(root.resolve("progress.json").exists(), "an error exit rewrites progress.json")
    assertEquals(
      listOf(StopRecord("broken", 100, 100, StopReason.error)),
      storedProgress().stops,
      "progress.json reports the error stop, not a kill",
    )
  }

  @Test
  fun anUndecodableLineMidFileIsRefusedNotCountedAsTruncation() {
    store()
    log.writeText(
      listOf(
          """{"type":"start","invocation":"a","runnerStartedAt":1}""",
          """{"type":"stop"}""",
          """{"type":"start","invocation":"b","runnerStartedAt":2}""",
        )
        .joinToString("\n", postfix = "\n")
    )
    val before = log.readBytes()

    val e = assertFailsWith<IllegalStateException> { CampaignStore(root).progress() }

    assertContains(e.message!!, "harness defect")
    assertContains(e.message!!, "line 2")
    assertContentEquals(before, log.readBytes())
  }

  @Test
  fun aRepeatedInvocationIdIsRefused() = runBlocking {
    val store = store()
    runner(store).run("same")
    val before = log.readBytes()

    assertFailsWith<IllegalArgumentException> { runner(store).run("same") }

    assertContentEquals(before, log.readBytes(), "the refused invocation appends nothing")
    assertEquals(listOf(StopRecord("same", 100, 100, StopReason.complete)), store.progress().stops)

    Files.writeString(
      log,
      """{"type":"start","invocation":"same","runnerStartedAt":7}""" + "\n",
      StandardOpenOption.APPEND,
    )
    val e = assertFailsWith<IllegalStateException> { store.progress() }
    assertContains(e.message!!, "harness defect")
  }

  @Test
  fun cancellationWritesNoStop() = runBlocking {
    val store = store()
    val job = launch { runner(store, models = models(steps = listOf(ScriptedStep.Hang))).run("c") }
    withTimeout(10_000) { while (served.get() == 0) delay(1) }

    job.cancel()
    job.join()

    assertTrue(job.isCancelled)
    assertEquals(listOf(StopRecord("c", 100, null, null)), store.progress().stops)
  }

  @Test
  fun historicalProgressDecodesIdentically() {
    val reportsDir = Paths.get(System.getProperty("reports.dir") ?: "reports")
    val file = reportsDir.resolve("2026-11-25-corpus-v1-eval-1/progress.json")
    val text = file.readText()

    val progress = ReportJson.decodeFromString(Progress.serializer(), text)

    assertEquals(null, progress.stops)
    assertEquals(null, progress.lastAttemptFinishedAt)
    assertEquals(null, progress.runnerLogTruncated)
    assertEquals(text, ReportJson.encodeToString(Progress.serializer(), progress))
  }
}
