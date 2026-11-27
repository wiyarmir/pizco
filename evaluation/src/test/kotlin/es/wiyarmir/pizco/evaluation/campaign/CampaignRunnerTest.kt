package es.wiyarmir.pizco.evaluation.campaign

import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.drivers.saveArgs
import es.wiyarmir.pizco.evaluation.drivers.searchArgs
import es.wiyarmir.pizco.evaluation.live.AttemptSpec
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.Hardware
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelProbe
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import es.wiyarmir.pizco.tool.BudgetSnapshot
import es.wiyarmir.pizco.tool.DecodeFailure
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.io.TempDir

/**
 * The campaign runner over scripted models, one per (role, grammar), each recording the attempts it
 * served. `runBlocking`, not `runTest`: the store's file I/O runs on `Dispatchers.IO`, and the
 * sessions' wall deadlines must see the same clock the I/O does.
 */
class CampaignRunnerTest {
  @TempDir lateinit var root: Path

  private data class Served(val role: ModelRole, val mode: LlamaMode, val spec: AttemptSpec)

  private val served = CopyOnWriteArrayList<Served>()

  private val vegQuick =
    RecipeCatalogues.V1.recipes
      .filter { it.available && RecipeTags.VEGETARIAN in it.tags && it.prepMinutes < 30 }
      .take(2)
      .map { it.id.value }

  private fun task(id: String) =
    Scenario(
      id = id,
      version = 1,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = listOf(ConversationEntry("plan two vegetarian dinners")),
      expected = Expectation(ExpectedOutcome.completed),
      category = TaskCategory.straightforward,
    )

  private fun steps() =
    listOf(
      ScriptedModelAdapter.call(
        DinnerToolNames.SEARCH,
        searchArgs(listOf(RecipeTags.VEGETARIAN), maxPrepMinutes = 29),
      ),
      ScriptedModelAdapter.call(
        DinnerToolNames.SAVE_PLAN,
        saveArgs("week-1", base = 0, servings = 2, ids = vegQuick),
      ),
      ScriptedModelAdapter.text("Done."),
    )

  /** What the scripted model makes of one execution: the disposition its record gets. */
  private enum class Outcome {
    MODEL,
    INFRASTRUCTURE,
    HARNESS_DEFECT,
  }

  /**
   * Four scripted models; [onServe] runs inside the attempt, before the adapter exists. [outcome]
   * picks each execution's outcome by its 0-based index in [served].
   */
  private fun models(
    onServe: () -> Unit = {},
    outcome: (Int) -> Outcome = { Outcome.MODEL },
  ): Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> =
    ModelRole.entries
      .flatMap { role -> LlamaMode.entries.map { role to it } }
      .associateWith { (role, mode) ->
        ModelUnderTest(
          name = role.name,
          adapterFactory = { spec, _ ->
            served += Served(role, mode, spec)
            onServe()
            when (outcome(served.size - 1)) {
              Outcome.MODEL -> ScriptedModelAdapter(steps())
              Outcome.INFRASTRUCTURE ->
                ScriptedModelAdapter(
                  listOf(ScriptedStep.Fail(ModelFailure("transport", "connection reset")))
                )
              Outcome.HARNESS_DEFECT -> error("no connection")
            }
          },
          infoProbe = {
            ModelProbe(
              ModelRecord(
                name = role.name,
                digest = "digest-${role.name}",
                servingConfig = """{"engine":"llama.cpp","mode":"${mode.label}"}""",
              )
            )
          },
        )
      }

  private fun store(
    taskIds: List<String>,
    repeats: Int = 1,
    deadline: Long? = null,
    contracts: List<String?> = listOf(null),
  ): CampaignStore {
    val plan = CampaignPlan.build(taskIds, repeats, seedBase = 1, contracts = contracts)
    return CampaignStore(root).also {
      it.create(
        CampaignManifest(
          evaluationVersion = "eval-test",
          corpusVersion = "test",
          corpusHash = "hash",
          frozenCommit = null,
          headCommit = "head",
          createdAt = 0,
          deadlineEpochMillis = deadline,
          repeats = repeats,
          seedBase = 1,
          cells = ALL_CELLS.map { cell -> "${cell.tools.name}/${cell.grammar.label}" },
          candidate = ModelRecord("candidate", digest = "digest-candidate"),
          reference = ModelRecord("reference", digest = "digest-reference"),
          engineBuild = "test",
          budgets = BudgetRecord(8, 8, 60_000),
          plan = plan,
        )
      )
    }
  }

  private fun runner(
    store: CampaignStore,
    taskIds: List<String>,
    models: Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> = models(),
    now: () -> Long = { 0 },
    epochClock: EpochClock = EpochClock { System.currentTimeMillis() },
  ) =
    CampaignRunner(
      store = store,
      tasks = taskIds.associateWith { task(it) },
      models = models,
      executor =
        AttemptExecutor(
          clock = TimeSource.Monotonic,
          epochClock = epochClock,
          hardware = Hardware(),
          ingredients = IngredientMap(emptyMap(), emptyMap()),
          onEvent = {},
        ),
      now = now,
    )

  /** A query no available recipe matches. */
  private val emptyingSearch = buildJsonObject {
    put("query", "no-such-dish")
    putJsonArray("tags") { add(JsonPrimitive(RecipeTags.VEGETARIAN)) }
  }

  /** The `search_recipes` spec and output for [arguments] that the shipped registry gives. */
  private suspend fun advertised(arguments: JsonObject) =
    DinnerTools.registry(
        DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository()),
        EpochClock { 0L },
      )
      .get(DinnerToolNames.SEARCH)!!
      .let { tool ->
        val decoded = either<DecodeFailure, Any?> { tool.decode(arguments) }.getOrNull()
        val context =
          ToolContext(
            SessionId("s"),
            RunId("r"),
            ActionId("a"),
            "k",
            BudgetSnapshot(remainingTurns = 8, remainingToolCalls = 8, remainingWall = 60.seconds),
          )
        tool.spec to either<ToolFailure, JsonElement> { tool.execute(decoded, context) }.getOrNull()
      }

  /** Four models whose every adapter makes [first] and then [steps], kept in [adapters]. */
  private fun recordingModels(
    adapters: MutableList<ScriptedModelAdapter>,
    first: List<ScriptedStep> = emptyList(),
  ) =
    ModelRole.entries
      .flatMap { role -> LlamaMode.entries.map { role to it } }
      .associateWith { (role, _) ->
        ModelUnderTest(
          name = role.name,
          adapterFactory = { _, _ ->
            ScriptedModelAdapter(first + steps()).also { adapters += it }
          },
          infoProbe = { ModelProbe(ModelRecord(name = role.name, digest = "digest")) },
        )
      }

  @Test
  fun everyAttemptRunsTheShippedRegistryAndRecordsItsId() = runBlocking {
    val ids = listOf("a")
    val store = store(ids, contracts = listOf(SHIPPED_SEARCH_CONTRACT))
    val plan = store.manifest().plan
    val adapters = CopyOnWriteArrayList<ScriptedModelAdapter>()
    val models =
      recordingModels(
        adapters,
        first = listOf(ScriptedModelAdapter.call(DinnerToolNames.SEARCH, emptyingSearch)),
      )

    runner(store, ids, models).run()

    assertEquals(8, plan.size)
    assertEquals(plan.size, adapters.size, "one adapter per entry, in plan order")
    val (spec, output) = advertised(emptyingSearch)
    assertEquals(JsonObject(mapOf("recipes" to JsonArray(emptyList()))), output)
    for ((entry, adapter) in plan.zip(adapters)) {
      val shown =
        adapter.requests
          .flatMap { it.tools }
          .filter { it.name == DinnerToolNames.SEARCH }
          .distinct()
      assertEquals(listOf(spec), shown, "${entry.fileStem()}: name, version, description, schema")
      val received =
        adapter.requests
          .flatMap { it.messages }
          .filterIsInstance<Message.ToolResult>()
          .first { it.toolName == DinnerToolNames.SEARCH }
          .outcome
      assertEquals(ToolOutcome.Success(output!!), received, "${entry.fileStem()}: output")
    }
    val records = store.attempts()
    assertEquals(plan, records.map { it.entry }, "each record names its entry")
    assertTrue(records.all { it.entry.contract == SHIPPED_SEARCH_CONTRACT })
  }

  @Test
  fun aLegacyEntryWithoutAContractRunsA0() = runBlocking {
    val ids = listOf("a")
    val store = store(ids)
    val adapters = CopyOnWriteArrayList<ScriptedModelAdapter>()

    runner(store, ids, recordingModels(adapters)).run()

    assertEquals(
      setOf("Finds recipes by tags, maximum preparation minutes and a text query."),
      adapters
        .flatMap { it.requests }
        .flatMap { it.tools }
        .filter { it.name == DinnerToolNames.SEARCH }
        .map { it.description }
        .toSet(),
    )
  }

  @Test
  fun anEntryNamingAnotherContractIsRefusedBeforeItRuns() = runBlocking {
    val ids = listOf("a")
    val store = store(ids, contracts = listOf("B"))
    val adapters = CopyOnWriteArrayList<ScriptedModelAdapter>()

    val refused =
      assertFailsWith<IllegalStateException> { runner(store, ids, recordingModels(adapters)).run() }

    assertContains(refused.message!!, "no search contract B")
    assertEquals(emptyList(), adapters.toList(), "no attempt started")
    assertEquals(emptyList(), store.attempts())
    assertEquals(StopReason.error, assertNotNull(store.progress().stops).single().reason)
  }

  /** Every file name in [entry]'s attempt directory, sorted. */
  private fun filesOf(entry: PlanEntry): List<String> =
    Files.list(entry.dir(root))
      .use { paths -> paths.map { it.fileName.toString() }.toList() }
      .sorted()

  @Test
  fun anInterruptedEntryNamingAnotherContractIsRefusedBeforeItIsQuarantined() = runBlocking {
    val ids = listOf("a")
    val store = store(ids, contracts = listOf("B"))
    val entry = store.manifest().plan.first()
    store.begin(entry, 0).use { it.event("""{"type":"RunStarted"}""") }
    val before = filesOf(entry)

    val refused = assertFailsWith<IllegalStateException> { runner(store, ids).run() }

    assertContains(refused.message!!, "no search contract B")
    assertEquals(before, filesOf(entry), "the interruption is left where it was")
    assertEquals(emptyList(), store.priorInterruptions(entry))
    assertIs<EntryState.Interrupted>(store.stateOf(entry))
    assertEquals(emptyList(), served.toList(), "no attempt started")
  }

  @Test
  fun aFailedEntryNamingAnotherContractIsRefusedBeforeItIsRetired() = runBlocking {
    val ids = listOf("a")
    val store = store(ids, contracts = listOf("B"))
    val entry = store.manifest().plan.first()
    store
      .begin(entry, 0)
      .complete(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
    val before = filesOf(entry)

    val refused = assertFailsWith<IllegalStateException> { runner(store, ids).run() }

    assertContains(refused.message!!, "no search contract B")
    assertEquals(before, filesOf(entry), "the final record is not retired")
    assertEquals(emptyList(), store.priorRetries(entry))
    assertEquals(
      Disposition.INFRASTRUCTURE_FAILURE,
      assertIs<EntryState.Completed>(store.stateOf(entry)).attempt.record.disposition,
    )
    assertEquals(emptyList(), served.toList(), "no attempt started")
  }

  @Test
  fun runsEveryEntryInPlanOrderAndWritesOneRecordEach() = runBlocking {
    val ids = listOf("a", "b")
    val store = store(ids)
    val plan = store.manifest().plan

    val progress = runner(store, ids).run()

    assertEquals(
      plan.map {
        Served(it.model, it.cell.grammar, AttemptSpec(it.taskId, it.repeat - 1, it.seed))
      },
      served.toList(),
      "every entry, in plan order, with its own seed",
    )
    val attempts = store.attempts()
    assertEquals(plan, attempts.map { it.entry })
    for (attempt in attempts) {
      assertEquals(attempt.entry.taskId, attempt.record.taskId)
      assertEquals(attempt.entry.repeat - 1, attempt.record.attemptIndex)
      assertEquals(attempt.entry.seed, attempt.record.sampling.requested.seed)
      assertEquals(emptyList(), attempt.replaces)
      val stem = attempt.entry.fileStem()
      val dir = attempt.entry.dir(root)
      assertTrue(dir.resolve("$stem.started.json").exists(), "the started record is kept")
      val events = dir.resolve("$stem.events.jsonl").readText().lines().filter { it.isNotBlank() }
      assertTrue(events.isNotEmpty(), "the events log holds the attempt's events")
      events.forEach { Json.parseToJsonElement(it) }
    }
    assertEquals(plan.size, progress.completed.values.sum())
    assertEquals(0, progress.unrun.values.sum())
    assertTrue(progress.finishedAt != null, "a complete campaign records when it finished")
    assertEquals(0, campaignExitCode(progress))
  }

  @Test
  fun everyCombinationUsesTheModelOfItsRoleAndGrammarAndTheVariantOfItsTools() = runBlocking {
    val store = store(listOf("a"))

    runner(store, listOf("a")).run()

    assertEquals(
      ModelRole.entries.flatMap { role -> LlamaMode.entries.map { role to it } }.toSet(),
      served.map { it.role to it.mode }.toSet(),
    )
    for ((key, count) in served.groupingBy { it.role to it.mode }.eachCount()) {
      assertEquals(2, count, "$key serves one attempt per tools value")
    }
    val attempts = store.attempts()
    assertEquals(8, attempts.size)
    for (attempt in attempts) {
      val cell = attempt.entry.cell
      assertEquals(cell.tools.variant(), attempt.record.variant)
      assertEquals(attempt.entry.model.name, attempt.record.model.name)
      val mode =
        Json.parseToJsonElement(attempt.record.model.servingConfig)
          .jsonObject
          .getValue("mode")
          .jsonPrimitive
          .content
      assertEquals(cell.grammar.label, mode, "the record names the grammar its cell ran under")
      assertTrue("constrainedGeneration: ${cell.grammar.label}" in attempt.record.labels)
    }
  }

  @Test
  fun resumeSkipsCompletedEntries() = runBlocking {
    val store = store(listOf("a"))
    runner(store, listOf("a")).run()
    val first = store.attempts()
    served.clear()

    val progress = runner(CampaignStore(root), listOf("a")).run()

    assertEquals(emptyList(), served.toList(), "a resumed complete campaign executes nothing")
    assertEquals(first, CampaignStore(root).attempts())
    assertEquals(8, progress.completed.values.sum())
  }

  @Test
  fun resumeReexecutesAnInterruptedEntryWithReplaces() = runBlocking {
    val store = store(listOf("a"))
    val interrupted = store.manifest().plan.first()
    store.begin(interrupted, 0).use { it.event("""{"type":"RunStarted"}""") }

    runner(CampaignStore(root), listOf("a")).run()

    val stem = interrupted.fileStem()
    val dir = interrupted.dir(root)
    val attempts = store.attempts()
    val replacement = attempts.single { it.entry == interrupted }
    assertEquals(listOf("$stem.interrupted-1"), replacement.replaces)
    assertEquals(interrupted.seed, replacement.record.sampling.requested.seed, "the same seed")
    assertTrue(dir.resolve("$stem.interrupted-1.started.json").exists())
    assertEquals(
      """{"type":"RunStarted"}""",
      dir.resolve("$stem.interrupted-1.events.jsonl").readText().trim(),
      "the interrupted execution's events are retained",
    )
    assertTrue(attempts.filter { it.entry != interrupted }.all { it.replaces.isEmpty() })
    assertEquals(8, served.size)
  }

  @Test
  fun resumeAfterAStopBetweenQuarantineAndReexecutionRecordsAllPriorInterruptions() = runBlocking {
    val store = store(listOf("a"))
    val entry = store.manifest().plan.first()
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    Files.createDirectories(dir)
    for (n in 1..2) {
      dir
        .resolve("$stem.interrupted-$n.started.json")
        .writeText(
          ReportJson.encodeToString(StartedRecord.serializer(), StartedRecord(entry, 0, n - 1))
        )
      dir.resolve("$stem.interrupted-$n.events.jsonl").writeText("")
    }
    assertEquals(EntryState.NeverStarted, store.stateOf(entry), "no in-flight files remain")

    runner(CampaignStore(root), listOf("a")).run()

    val replacement = store.attempts().single { it.entry == entry }
    assertEquals(listOf("$stem.interrupted-1", "$stem.interrupted-2"), replacement.replaces)
  }

  @Test
  fun noEntryStartsAtOrAfterTheDeadline() = runBlocking {
    val store = store(listOf("a", "b"), deadline = 1_000)
    val plan = store.manifest().plan

    val progress =
      runner(store, listOf("a", "b"), now = { if (served.size >= 2) 1_000 else 999 }).run()

    assertEquals(2, served.size, "the clock reached the deadline after two attempts")
    assertEquals(plan.take(2), store.attempts().map { it.entry })
    assertEquals(plan.size - 2, progress.unrun.values.sum())
    assertEquals(0, progress.interrupted.values.sum())
    assertEquals(null, progress.finishedAt)
    assertEquals(3, campaignExitCode(progress), "a campaign stopped at its deadline exits 3")
    assertTrue(plan.drop(2).none { it.dir(root).resolve("${it.fileStem()}.started.json").exists() })
  }

  @Test
  fun aDeadlineStopMidCampaignRecordsDeadlineAndItsInstant() = runBlocking {
    val store = store(listOf("a", "b"), deadline = 1_000)

    val progress =
      runner(store, listOf("a", "b"), now = { if (served.size >= 2) 1_500 else 999 }).run("first")

    val attempts = store.attempts()
    assertEquals(2, attempts.size)
    assertEquals(
      listOf(StopRecord("first", 999, 1_500, StopReason.deadline)),
      progress.stops,
      "the stop is the runner's clock at the deadline check, not an attempt's time",
    )
    assertEquals(attempts[1].record.finishedAt, progress.lastAttemptFinishedAt)
    assertEquals(null, progress.finishedAt)
    assertEquals(
      progress.stops,
      ReportJson.decodeFromString(Progress.serializer(), root.resolve("progress.json").readText())
        .stops,
    )
  }

  @Test
  fun aResumeStartedAfterTheDeadlineRecordsADeadlineStopAndNoNewFinalRecord() = runBlocking {
    val ids = listOf("a", "b")
    val store = store(ids, deadline = 1_000)
    runner(store, ids, now = { if (served.size >= 2) 1_500 else 999 }).run("first")
    val finals = {
      store.manifest().plan.count { it.dir(root).resolve("${it.fileStem()}.json").exists() }
    }
    assertEquals(2, finals())
    served.clear()

    val progress = runner(CampaignStore(root), ids, now = { 5_000 }).run("late")

    assertEquals(emptyList(), served.toList(), "a resume after the deadline runs nothing")
    assertEquals(2, finals(), "no new final record")
    assertEquals(
      listOf(
        StopRecord("first", 999, 1_500, StopReason.deadline),
        StopRecord("late", 5_000, 5_000, StopReason.deadline),
      ),
      progress.stops,
    )
    assertEquals(store.attempts()[1].record.finishedAt, progress.lastAttemptFinishedAt)
    assertEquals(4, root.resolve("runner.jsonl").readText().lines().count { it.isNotEmpty() })
  }

  @Test
  fun anInFlightAttemptFinishesPastTheDeadline() = runBlocking {
    val store = store(listOf("a"), deadline = 1_000)
    val time = AtomicLong(999)

    val progress =
      runner(
          store,
          listOf("a"),
          // The deadline passes while the first attempt is running.
          models = models(onServe = { time.set(2_000) }),
          now = { time.get() },
          epochClock = EpochClock { time.get() },
        )
        .run()

    val finished = store.attempts().single()
    assertEquals("completed", finished.record.terminal, "the running attempt is not cut short")
    assertEquals(2_000, finished.record.finishedAt)
    assertEquals(1, served.size, "nothing starts after it")
    assertEquals(7, progress.unrun.values.sum())
  }

  @Test
  fun cancellingAnAttemptStillWritesEveryQueuedEvent() = runBlocking {
    val store = store(listOf("a"))
    val entry = store.manifest().plan.first()
    val log = entry.dir(root).resolve("${entry.fileStem()}.events.jsonl")
    fun written() = log.readText().lines().filter { it.isNotBlank() }
    val n = 200
    lateinit var attempt: Job
    attempt = launch {
      runner(store, listOf("a")).execute(entry, 0, emptyList()) { onEvent ->
        onEvent("""{"i":0}""")
        // The writer has caught up and is waiting for the next line when the cancellation lands.
        while (written().isEmpty()) delay(1)
        delay(50)
        attempt.cancel()
        // Emitted by the cancelled attempt before it reaches its next suspension point.
        for (i in 1 until n) onEvent("""{"i":$i}""")
        awaitCancellation()
      }
    }
    attempt.join()

    assertEquals(
      (0 until n).toList(),
      written().map {
        Json.parseToJsonElement(it).jsonObject.getValue("i").jsonPrimitive.content.toInt()
      },
      "every queued event is on disk, in order",
    )
    assertTrue(attempt.isCancelled)
    val dir = entry.dir(root)
    assertTrue(!dir.resolve("${entry.fileStem()}.json").exists(), "no final record")
    assertEquals(0, assertIs<EntryState.Interrupted>(store.stateOf(entry)).started.executionOrdinal)
  }

  @Test
  fun progressIsWrittenAfterEveryAttempt() = runBlocking {
    val store = store(listOf("a"))
    val seen = mutableListOf<Int?>()
    val progressFile = root.resolve("progress.json")
    fun completedOnDisk(): Int? =
      if (!progressFile.exists()) null
      else
        ReportJson.decodeFromString(Progress.serializer(), progressFile.readText())
          .completed
          .values
          .sum()

    runner(store, listOf("a"), models = models(onServe = { seen += completedOnDisk() })).run()

    assertEquals(listOf(null, 1, 2, 3, 4, 5, 6, 7), seen, "each attempt sees its predecessors")
    assertEquals(8, completedOnDisk())
  }

  private fun key(e: PlanEntry) = "${e.model.name}/${e.cell.tools.name}/${e.cell.grammar.label}"

  private fun file(e: PlanEntry, suffix: String): Path =
    e.dir(root).resolve("${e.fileStem()}$suffix")

  private fun attemptAt(path: Path): CampaignAttempt =
    ReportJson.decodeFromString(CampaignAttempt.serializer(), path.readText())

  private fun ordinalAt(path: Path): Int =
    ReportJson.decodeFromString(StartedRecord.serializer(), path.readText()).executionOrdinal

  private fun servedBy(e: PlanEntry, times: Int): List<Served> =
    List(times) { Served(e.model, e.cell.grammar, AttemptSpec(e.taskId, e.repeat - 1, e.seed)) }

  private fun storedProgress(): Progress =
    ReportJson.decodeFromString(Progress.serializer(), root.resolve("progress.json").readText())

  @Test
  fun anInfrastructureFailureIsRetriedTwiceWithTheSameSeedAndKept() = runBlocking {
    val store = store(listOf("a"))
    val entry = store.manifest().plan.first()
    val stem = entry.fileStem()

    val progress =
      runner(
          store,
          listOf("a"),
          models = models(outcome = { if (it < 3) Outcome.INFRASTRUCTURE else Outcome.MODEL }),
        )
        .run()

    assertEquals(servedBy(entry, 3), served.take(3), "three executions, each with the entry's seed")
    assertEquals(3 + 7, served.size, "every other entry runs once")
    for (suffix in listOf(".retry-1.json", ".retry-2.json", ".json")) {
      val attempt = attemptAt(file(entry, suffix))
      assertEquals(Disposition.INFRASTRUCTURE_FAILURE, attempt.record.disposition, suffix)
      assertEquals(entry.seed, attempt.record.sampling.requested.seed, suffix)
    }
    assertTrue(!file(entry, ".retry-3.json").exists(), "two retries at most")
    assertEquals(
      listOf(0, 1, 2),
      listOf(".retry-1", ".retry-2", "").map { ordinalAt(file(entry, "$it.started.json")) },
      "every execution has its own ordinal",
    )
    assertEquals(
      listOf("$stem.retry-1", "$stem.retry-2"),
      attemptAt(file(entry, ".json")).replaces,
    )
    assertEquals(
      1,
      assertNotNull(progress.unresolved).getValue(key(entry))[Unresolved.infrastructure_failure],
    )
    assertEquals(0, assertNotNull(progress.resolved).getValue(key(entry)))
    assertEquals(2, assertNotNull(progress.retries).getValue(key(entry)))
    assertEquals(false, progress.complete)
    assertEquals(progress, storedProgress())
    assertEquals(8, progress.completed.values.sum(), "completed keeps its meaning")
    assertEquals(0, campaignExitCode(progress), "the exit code is unchanged")
  }

  @Test
  fun aRetryThatSucceedsResolvesTheEntryAndRecordsReplaces() = runBlocking {
    val store = store(listOf("a"))
    val entry = store.manifest().plan.first()

    val progress =
      runner(
          store,
          listOf("a"),
          models = models(outcome = { if (it == 0) Outcome.INFRASTRUCTURE else Outcome.MODEL }),
        )
        .run()

    assertEquals(servedBy(entry, 2), served.take(2))
    assertEquals(2 + 7, served.size)
    val replacement = attemptAt(file(entry, ".json"))
    assertEquals(Disposition.MODEL_OUTCOME, replacement.record.disposition)
    assertEquals(listOf("${entry.fileStem()}.retry-1"), replacement.replaces)
    assertEquals(
      Disposition.INFRASTRUCTURE_FAILURE,
      attemptAt(file(entry, ".retry-1.json")).record.disposition,
      "the infrastructure failure is kept",
    )
    assertEquals(1, assertNotNull(progress.resolved).getValue(key(entry)))
    assertEquals(0, assertNotNull(progress.unresolved).getValue(key(entry)).values.sum())
    assertEquals(1, assertNotNull(progress.retries).getValue(key(entry)))
    assertEquals(true, progress.complete)
    assertEquals(true, storedProgress().complete)
  }

  @Test
  fun aHarnessDefectIsNeverRetried() = runBlocking {
    val store = store(listOf("a"))
    val entry = store.manifest().plan.first()

    val progress =
      runner(
          store,
          listOf("a"),
          models = models(outcome = { if (it == 0) Outcome.HARNESS_DEFECT else Outcome.MODEL }),
        )
        .run()

    assertEquals(servedBy(entry, 1), served.take(1))
    assertEquals(8, served.size, "one execution per entry")
    assertEquals(
      Disposition.HARNESS_DEFECT,
      attemptAt(file(entry, ".json")).record.disposition,
    )
    assertEquals(emptyList(), store.priorRetries(entry))
    assertEquals(
      1,
      assertNotNull(progress.unresolved).getValue(key(entry))[Unresolved.harness_defect],
    )
    assertEquals(0, assertNotNull(progress.retries).getValue(key(entry)))
    assertEquals(false, progress.complete)
  }

  @Test
  fun aRetryBlockedByTheDeadlineLeavesTheEntryUnresolved() = runBlocking {
    val store = store(listOf("a"), deadline = 1_000)
    val entry = store.manifest().plan.first()
    val time = AtomicLong(999)

    val progress =
      runner(
          store,
          listOf("a"),
          // The infrastructure failure finishes at the deadline.
          models = models(onServe = { time.set(1_000) }, outcome = { Outcome.INFRASTRUCTURE }),
          now = { time.get() },
          epochClock = EpochClock { time.get() },
        )
        .run()

    assertEquals(1, served.size, "no retry starts at or after the deadline")
    assertEquals(emptyList(), store.priorRetries(entry), "the record is not retired")
    assertTrue(!file(entry, ".retry-1.json").exists())
    assertEquals(
      Disposition.INFRASTRUCTURE_FAILURE,
      attemptAt(file(entry, ".json")).record.disposition,
    )
    assertEquals(
      1,
      assertNotNull(progress.unresolved).getValue(key(entry))[Unresolved.infrastructure_failure],
    )
    assertEquals(StopReason.deadline, assertNotNull(progress.stops).single().reason)
    assertEquals(false, progress.complete)
  }

  @Test
  fun aResumeContinuesRetriesUpToTheBound() = runBlocking {
    val ids = listOf("a")
    val store = store(ids, deadline = 1_000)
    val entry = store.manifest().plan.first()
    val stem = entry.fileStem()
    val time = AtomicLong(999)
    runner(
        store,
        ids,
        models = models(onServe = { time.set(1_000) }, outcome = { Outcome.INFRASTRUCTURE }),
        now = { time.get() },
        epochClock = EpochClock { time.get() },
      )
      .run("first")
    assertEquals(1, served.size, "stopped after the first infrastructure result")
    served.clear()

    // The resume's runner clock reads before the deadline.
    val progress =
      runner(
          CampaignStore(root),
          ids,
          models = models(outcome = { if (it < 2) Outcome.INFRASTRUCTURE else Outcome.MODEL }),
        )
        .run("resume")

    assertEquals(servedBy(entry, 2), served.take(2), "exactly two more executions of the entry")
    assertEquals(2 + 7, served.size)
    assertEquals(
      listOf("$stem.retry-1", "$stem.retry-2"),
      attemptAt(file(entry, ".json")).replaces,
    )
    assertTrue(!file(entry, ".retry-3.json").exists())
    assertEquals(
      listOf(0, 1, 2),
      listOf(".retry-1", ".retry-2", "").map { ordinalAt(file(entry, "$it.started.json")) },
      "the resume continues the execution count",
    )
    assertEquals(
      1,
      assertNotNull(progress.unresolved).getValue(key(entry))[Unresolved.infrastructure_failure],
    )
    assertEquals(2, assertNotNull(progress.retries).getValue(key(entry)))
  }

  @Test
  fun anInterruptedRetryIsQuarantinedAndTheNextResumeCountsBothRetryAndInterruption() =
    runBlocking {
      val ids = listOf("a")
      val store = store(ids)
      val entry = store.manifest().plan.first()
      val stem = entry.fileStem()
      // What a kill during the first retry leaves: the infrastructure record retired as retry-1,
      // and the retry's started record and events with no final record.
      store
        .begin(entry, 0)
        .complete(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
      assertEquals("$stem.retry-1", store.retireForRetry(entry))
      store.begin(entry, 1).use { it.event("""{"type":"RunStarted"}""") }

      val progress =
        runner(
            CampaignStore(root),
            ids,
            models = models(outcome = { if (it < 2) Outcome.INFRASTRUCTURE else Outcome.MODEL }),
          )
          .run()

      assertTrue(
        file(entry, ".interrupted-1.events.jsonl").exists(),
        "the live retry is quarantined",
      )
      assertEquals(
        """{"type":"RunStarted"}""",
        file(entry, ".interrupted-1.events.jsonl").readText().trim(),
        "the live retry is quarantined, its events retained",
      )
      assertEquals(1, ordinalAt(file(entry, ".interrupted-1.started.json")))
      assertTrue(file(entry, ".retry-2.json").exists(), "the re-execution is retired as retry-2")
      assertEquals(
        listOf("$stem.interrupted-1", "$stem.retry-1"),
        attemptAt(file(entry, ".retry-2.json")).replaces,
        "the execution after the interruption replaces both",
      )
      assertEquals(
        listOf("$stem.interrupted-1", "$stem.retry-1", "$stem.retry-2"),
        attemptAt(file(entry, ".json")).replaces,
      )
      assertEquals(servedBy(entry, 2), served.take(2), "the bound counts retries only")
      assertEquals(2 + 7, served.size)
      assertTrue(!file(entry, ".retry-3.json").exists())
      assertEquals(
        1,
        assertNotNull(progress.unresolved).getValue(key(entry))[Unresolved.infrastructure_failure],
      )
      assertEquals(2, assertNotNull(progress.retries).getValue(key(entry)))
    }

  @Test
  fun aRetirementCutShortIsFinishedAndItsExecutionCountedOnce() = runBlocking {
    val ids = listOf("a")
    val store = store(ids)
    val entry = store.manifest().plan.first()
    val stem = entry.fileStem()
    store
      .begin(entry, 0)
      .complete(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
    // The events log and the started record moved to retry-1; the stop came before the final one.
    for (suffix in listOf(".events.jsonl", ".started.json")) {
      Files.move(file(entry, suffix), file(entry, ".retry-1$suffix"))
    }

    runner(CampaignStore(root), ids).run()

    assertEquals(servedBy(entry, 1), served.take(1), "the cut-short retirement is the one retry")
    assertEquals(1 + 7, served.size)
    assertTrue(file(entry, ".retry-1.json").exists())
    assertEquals(listOf("$stem.retry-1"), attemptAt(file(entry, ".json")).replaces)
    assertEquals(
      1,
      ordinalAt(file(entry, ".started.json")),
      "the retired execution is counted once",
    )
  }
}
