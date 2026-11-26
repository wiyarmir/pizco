package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.Hardware
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelProbe
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.LlamaCodes
import es.wiyarmir.pizco.model.llama.LlamaProtocol
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.io.TempDir

/**
 * The smoke mode of M4.4 §1.10: an unfrozen, ungraded run of `evaluation/smoke-v1` under a shared
 * execution bound and a shared deadline, reported as the five integration checks alone. The runner
 * cases drive [CampaignRunner] with an injected clock and scripted models; the command cases run
 * `campaign --smoke` and `campaign report` against a temporary repository holding the smoke set.
 */
class SmokeModeTest {
  @TempDir lateinit var temp: Path

  /** The parent of the run directories, where `bounds.json` lives. */
  private val smokeRoot
    get() = temp.resolve("smoke")

  private val firstRequest = "Two quick dinners for two, please."

  private fun taskJson(id: String, request: String) =
    """
    {
      "id": "$id",
      "version": 1,
      "catalogue": "recipes-v1",
      "category": "straightforward",
      "family": "fam-$id",
      "conversation": [{ "user": "$request" }],
      "policy": { "save": "allow" },
      "budgets": {
        "maxTurns": 13,
        "maxToolCalls": 12,
        "wallDeadlineMillis": 90000,
        "maxRepairs": 1,
        "maxOutputTokens": "uncapped"
      }
    }
    """
      .trimIndent()

  private fun git(repo: Path, vararg args: String): String =
    runGit(
      listOf(
        "-C",
        repo.toString(),
        "-c",
        "user.name=test",
        "-c",
        "user.email=test@example.invalid",
        "-c",
        "commit.gpgsign=false",
      ) + args
    )

  /**
   * A repository whose `evaluation/<corpus>` holds one ungraded task and a `FREEZE.json` that does
   * not decode: a smoke that read it would be refused.
   */
  private fun smokeRepo(corpus: String = "smoke-v1"): Path {
    val repo = temp.resolve("repo")
    val dir = repo.resolve("evaluation").resolve(corpus)
    Files.createDirectories(dir)
    dir.resolve("01-quick-pair.json").writeText(taskJson("quick-pair", firstRequest))
    dir.resolve("FREEZE.json").writeText("not a freeze record")
    git(repo, "init", "-q")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "smoke set")
    return repo
  }

  private class Run(val code: Int, val stdout: String, val stderr: String)

  private fun cli(
    vararg argv: String,
    models: Map<Pair<ModelRole, LlamaMode>, ModelUnderTest>? = null,
    repository: Path? = null,
  ): Run {
    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()
    val originalOut = System.out
    val originalErr = System.err
    System.setOut(PrintStream(stdout, true))
    System.setErr(PrintStream(stderr, true))
    return try {
      val code =
        runCampaign(
          argv.toList(),
          emptyMap(),
          { models ?: error("a model was loaded") },
          repository,
        )
      Run(code, stdout.toString(), stderr.toString())
    } finally {
      System.setOut(originalOut)
      System.setErr(originalErr)
    }
  }

  /** The five contracts in spec order: the smoke coverage is fixed (R-352). */
  private val allContracts = SearchContracts.ALL.joinToString(",") { it.id }

  private fun smokeArgs(repo: Path, run: String, corpus: String = "smoke-v1") =
    arrayOf(
      "--smoke",
      "--corpus",
      repo.resolve("evaluation").resolve(corpus).toString(),
      "--contracts",
      allContracts,
      "--repeats",
      "1",
      "--seed-base",
      "1",
      "--evaluation-version",
      "smoke-1",
      "--candidate",
      "/models/candidate.gguf",
      "--reference",
      "/models/reference.gguf",
      "--out",
      smokeRoot.resolve(run).toString(),
    )

  /** The prompt the llama protocol builds, rendered by a template that prints each message. */
  private fun protocolPrompt(request: ModelRequest, constrained: Boolean): String =
    LlamaProtocol.prepare(request, constrained).messages.joinToString("\n") {
      "${it.role}: ${it.content}"
    }

  private val noSuchDish = buildJsonObject { put("query", "no-such-dish") }

  private fun searchThenAnswer(arguments: kotlinx.serialization.json.JsonObject = noSuchDish) =
    listOf(
      ScriptedModelAdapter.call(DinnerToolNames.SEARCH, arguments),
      ScriptedModelAdapter.text("Done."),
    )

  private fun fakes(
    steps: () -> List<ScriptedStep> = ::searchThenAnswer,
    renderer: (ModelRequest, Boolean) -> String = ::protocolPrompt,
    onServe: () -> Unit = {},
  ): Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> =
    ModelRole.entries
      .flatMap { role -> LlamaMode.entries.map { role to it } }
      .associateWith { (role, mode) ->
        ModelUnderTest(
          name = role.name,
          adapterFactory = { _, _ ->
            onServe()
            ScriptedModelAdapter(steps())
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
          promptRenderer = renderer,
        )
      }

  /** The smoke plan into `<smokeRoot>/run-1`, which must exit 0. */
  private fun smokeRun(
    repo: Path,
    models: Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> = fakes(),
  ): CampaignStore {
    val run = cli(*smokeArgs(repo, "run-1"), models = models)
    assertEquals(0, run.code, run.stderr)
    return CampaignStore(smokeRoot.resolve("run-1"))
  }

  private fun prompts(out: Path): List<PromptCheck> =
    PizcoJson.decodeFromString(
      ListSerializer(PromptCheck.serializer()),
      out.resolve("prompts/checks.json").readText(),
    )

  private fun checks(store: CampaignStore, attempts: List<CampaignAttempt> = store.attempts()) =
    SmokeChecks.markdown(store.manifest(), attempts, prompts(store.root))

  /** The verdict line `- <key>: <verdict> — …` of one check. */
  private fun verdict(markdown: String, key: String): String {
    val line = markdown.lines().single { it.startsWith("- $key: ") }
    return line.removePrefix("- $key: ").substringBefore(" — ")
  }

  /** The ` - <item>` lines under one check. */
  private fun offending(markdown: String, key: String): List<String> =
    markdown
      .lines()
      .dropWhile { !it.startsWith("- $key: ") }
      .drop(1)
      .takeWhile { it.startsWith("  - ") }
      .map { it.removePrefix("  - ") }

  private fun where(attempt: CampaignAttempt) =
    "${attempt.entry.taskId}/r${attempt.entry.repeat}/${attempt.entry.fileStem()}"

  // ---- the command and the report

  @Test
  fun smokeModeGradesNothingAndPrintsNoRate() {
    val repo = smokeRepo()
    val store = smokeRun(repo)
    val out = store.root

    val manifest = store.manifest()
    assertEquals(CampaignMode.smoke, manifest.mode)
    assertNull(manifest.frozenCommit, "a smoke runs without a freeze")
    assertNull(manifest.deadlineEpochMillis, "its deadline is the shared bounds.json")
    val attempts = store.attempts()
    assertEquals(SearchContracts.ALL.size * 2 * ALL_CELLS.size, attempts.size)
    for (attempt in attempts) {
      val record = attempt.record
      assertEquals(Disposition.MODEL_OUTCOME, record.disposition, where(attempt))
      assertFalse(record.graded, where(attempt))
      assertNull(record.status, where(attempt))
      assertFalse(record.measures.taskSuccess, where(attempt))
      assertEquals(emptyList(), record.predicates, where(attempt))
      assertNull(record.acceptableGrade, where(attempt))
      assertTrue(record.trace.any { it.toolName == DinnerToolNames.SEARCH }, where(attempt))
    }
    for (contract in SearchContracts.ALL.map { it.id }) {
      for (role in ModelRole.entries) {
        for (mode in LlamaMode.entries) {
          val prompt = out.resolve("prompts/$contract-${role.name}-${mode.label}.txt")
          assertContains(prompt.readText(), firstRequest)
        }
      }
    }
    assertEquals(SearchContracts.ALL.size * 4, prompts(out).size)
    val bounds =
      PizcoJson.decodeFromString(
        SmokeBoundsRecord.serializer(),
        smokeRoot.resolve("bounds.json").readText(),
      )
    assertEquals(bounds.firstExecutionStartedAt + SMOKE_WINDOW_MILLIS, bounds.deadlineEpochMillis)
    assertEquals(SMOKE_MAX_EXECUTIONS, bounds.maxExecutions)
    assertEquals(SMOKE_MAX_RUNS, bounds.maxPlanRuns)

    val report = cli("report", "--out", out.toString(), repository = repo)

    assertEquals(0, report.code, report.stderr)
    val markdown = out.resolve("CHECKS.md").readText()
    assertNull(
      Regex("(?i)\\b(passed|failed|completion|rate|success)\\b").find(markdown),
      markdown,
    )
    for (key in listOf("records", "prompts", "hints", "grammar", "harness")) {
      assertEquals("verified", verdict(markdown, key), markdown)
    }
    assertFalse(out.resolve("SUMMARY.md").exists())
    assertFalse(out.resolve("ARMS.md").exists(), "five contracts, still no ARMS.md")
    assertFalse(out.resolve("packets").exists())
    assertEquals(2, cli("packets", "--out", out.toString(), repository = repo).code)
    assertFalse(out.resolve("packets").exists())
  }

  @Test
  fun aFourthRunIsRefused() {
    val repo = smokeRepo()
    for (run in listOf("run-4", "run-0", "smoke-1")) {
      val refused = cli(*smokeArgs(repo, run), models = fakes())
      assertEquals(2, refused.code, run)
      assertContains(refused.stderr, "run-1, run-2 or run-3")
      assertFalse(smokeRoot.resolve(run).exists(), run)
    }
    val deadline =
      cli(*smokeArgs(repo, "run-1"), "--deadline", "2026-12-01T00:00:00Z", models = fakes())
    assertEquals(2, deadline.code)
    assertContains(deadline.stderr, "--deadline")
    assertFalse(smokeRoot.resolve("run-1").exists())
  }

  @Test
  fun smokeIsRefusedForAnyOtherCorpus() {
    val repo = smokeRepo(corpus = "smoke-v2")
    val refused = cli(*smokeArgs(repo, "run-1", corpus = "smoke-v2"), models = fakes())

    assertEquals(2, refused.code)
    assertContains(refused.stderr, "evaluation/smoke-v1")
    assertFalse(smokeRoot.resolve("run-1").exists())
  }

  @Test
  fun anyNarrowingOrChangeOfTheFixedCoverageIsRefused() {
    val repo = smokeRepo()
    val cases =
      listOf(
        listOf("--repeats", "2"),
        listOf("--only", "quick-pair"),
        listOf("--partition", "development"),
        listOf("--cells", "all/constrained"),
        listOf("--contracts", "A0,B"),
        listOf("--contracts", "A+B,A,A0,B,C"),
        listOf("--seed-base", "2"),
      )
    for (case in cases) {
      // The later value of a repeated option wins, so each case overrides the fixed plan.
      val refused = cli(*smokeArgs(repo, "run-1"), *case.toTypedArray(), models = fakes())
      assertEquals(2, refused.code, "$case")
      assertContains(refused.stderr, case.first(), message = "$case")
      assertContains(refused.stderr, "the smoke coverage is fixed", message = "$case")
      assertFalse(smokeRoot.resolve("run-1").exists(), "$case")
    }
  }

  @Test
  fun checksPrintThePlanCoverage() {
    val repo = smokeRepo()
    val store = smokeRun(repo)

    assertEquals(0, cli("report", "--out", store.root.toString(), repository = repo).code)
    val markdown = store.root.resolve("CHECKS.md").readText()
    val coverage =
      markdown.lines().dropWhile { it != "## Plan coverage" }.drop(2).takeWhile { it.isNotEmpty() }
    assertEquals(
      listOf(
        "- tasks (1): quick-pair",
        "- models: candidate, reference",
        "- cells: all/constrained, all/unconstrained, state_dependent/constrained, " +
          "state_dependent/unconstrained",
        "- contracts: A0, A, B, C, A+B",
        "- repeats: 1",
        "- planned entries: 40",
      ),
      coverage,
    )
  }

  @Test
  fun aSmokeRunIsNeverSelectedOrEstimated() {
    val repo = smokeRepo()
    val out = smokeRun(repo).root
    val selection = temp.resolve("selection.md")

    val select = cli("select", "--batch", out.toString(), "--out", selection.toString())
    assertEquals(2, select.code)
    assertContains(select.stderr, "is a smoke run, which is never scored")
    assertFalse(selection.exists())

    val estimate =
      cli("report", "--out", out.toString(), "--estimate", "tasks=4,repeats=1", repository = repo)
    assertEquals(2, estimate.code)
    assertContains(estimate.stderr, "a smoke run reports CHECKS.md alone")
    assertFalse(out.resolve("CHECKS.md").exists())
    assertFalse(out.resolve("SUMMARY.md").exists())
  }

  @Test
  fun promptCheckNamesAMissingDescription() {
    val repo = smokeRepo()
    val omitted =
      PizcoJson.encodeToString(String.serializer(), SearchContracts.C.descriptions.query)
    val store =
      smokeRun(
        repo,
        models =
          fakes(
            renderer = { request, constrained ->
              protocolPrompt(request, constrained).replace(omitted.removeSurrounding("\""), "")
            }
          ),
      )
    val out = store.root

    val checks = prompts(out)
    assertEquals(
      List(4) { listOf("C/search_recipes.query") },
      checks.filter { it.contract == "C" }.map { it.missing },
    )
    assertTrue(checks.filter { it.contract != "C" }.all { it.missing.isEmpty() }, "$checks")
    assertFalse(
      out
        .resolve("prompts/C-candidate-constrained.txt")
        .readText()
        .contains(SearchContracts.C.descriptions.query)
    )
    assertContains(
      out.resolve("prompts/A0-reference-unconstrained.txt").readText(),
      SearchContracts.A0.descriptions.query,
    )

    assertEquals(0, cli("report", "--out", out.toString(), repository = repo).code)
    val markdown = out.resolve("CHECKS.md").readText()
    assertEquals("not verified", verdict(markdown, "prompts"), markdown)
    assertEquals(
      ModelRole.entries.flatMap { role ->
        LlamaMode.entries.map { "C/search_recipes.query (${role.name}, ${it.label})" }
      },
      offending(markdown, "prompts"),
    )
  }

  @Test
  fun hintCheckReadsTheSerializedFieldsFromTheTranscript() {
    val store = smokeRun(smokeRepo())
    val attempts = store.attempts()
    assertEquals("verified", verdict(checks(store, attempts), "hints"))
    val b = attempts.first { it.entry.contract == "B" }
    val hint = b.record.redactedTranscript.single { it.role == "tool" }
    assertContains(hint.text, "\"queryMatchedNothing\":true")
    assertContains(hint.text, "\"matchesWithoutQuery\":")

    // The same B search, its transcript entry lacking one of the two fields.
    val cut =
      b.copy(
        record =
          b.record.copy(
            redactedTranscript =
              b.record.redactedTranscript.map {
                if (it === hint)
                  it.copy(text = it.text.replace(",\"queryMatchedNothing\":true", ""))
                else it
              }
          )
      )
    val markdown = checks(store, attempts.map { if (it === b) cut else it })

    assertEquals("not verified", verdict(markdown, "hints"), markdown)
    assertEquals(listOf(where(b)), offending(markdown, "hints"))
  }

  @Test
  fun aConstrainedV2EnvelopeDecodeReasonFailsTheGrammarCheck() {
    val store = smokeRun(smokeRepo())
    val attempts = store.attempts()
    fun malformed(attempt: CampaignAttempt): CampaignAttempt {
      val grades = assertNotNull(attempt.record.grades)
      val responses =
        grades.responses.mapIndexed { i, grade ->
          if (i == 0) grade.copy(decodeReason = LlamaCodes.MALFORMED_ENVELOPE) else grade
        }
      return attempt.copy(record = attempt.record.copy(grades = grades.copy(responses = responses)))
    }
    fun pick(contract: String, grammar: LlamaMode) = attempts.first {
      it.entry.contract == contract &&
        it.entry.model == ModelRole.candidate &&
        it.entry.cell == Cell(Tools.all, grammar)
    }
    fun markdownWith(vararg tampered: CampaignAttempt): String {
      val set = tampered.toSet()
      return checks(store, attempts.map { if (it in set) malformed(it) else it })
    }

    val constrainedB = pick("B", LlamaMode.CONSTRAINED)
    val markdown = markdownWith(constrainedB)
    assertEquals("not verified", verdict(markdown, "grammar"), markdown)
    assertEquals(
      listOf("${where(constrainedB)}: ${LlamaCodes.MALFORMED_ENVELOPE}"),
      offending(markdown, "grammar"),
    )
    // The same reason off the constrained path, or under a version-1 contract, is not this check's.
    val elsewhere =
      markdownWith(pick("B", LlamaMode.UNCONSTRAINED), pick("A0", LlamaMode.CONSTRAINED))
    assertEquals("verified", verdict(elsewhere, "grammar"), elsewhere)
  }

  @Test
  fun aGrammarValidOutOfBoundsProposalDoesNotFailTheGrammarCheck() {
    val repo = smokeRepo()
    val outOfBounds = buildJsonObject {
      put("query", "pasta")
      put("limit", 50)
    }
    val store = smokeRun(repo, models = fakes(steps = { searchThenAnswer(outOfBounds) }))

    for (attempt in store.attempts()) {
      val search = attempt.record.trace.single { it.toolName == DinnerToolNames.SEARCH }
      assertFalse(search.dispatched, "schema validation rejected the call")
      assertNotNull(search.outcomeCode)
      assertEquals(1, attempt.record.measures.invalidProposals.values.sum(), where(attempt))
    }
    assertEquals(0, cli("report", "--out", store.root.toString(), repository = repo).code)
    val markdown = store.root.resolve("CHECKS.md").readText()
    assertEquals("verified", verdict(markdown, "grammar"), markdown)
  }

  @Test
  fun noConstrainedV2CallLeavesTheGrammarCheckNotVerified() {
    val store =
      smokeRun(
        smokeRepo(),
        models = fakes(steps = { listOf(ScriptedModelAdapter.text("Nothing to search.")) }),
      )
    val noCall = checks(store)
    assertEquals("not verified", verdict(noCall, "grammar"), noCall)

    // Calls made only off the constrained path, or only under version 1, do not verify it either.
    val attempts =
      store.attempts().map { attempt ->
        val unconstrainedB =
          attempt.entry.contract == "B" && attempt.entry.cell.grammar == LlamaMode.UNCONSTRAINED
        val constrainedA0 =
          attempt.entry.contract == "A0" && attempt.entry.cell.grammar == LlamaMode.CONSTRAINED
        if (!unconstrainedB && !constrainedA0) attempt
        else
          attempt.copy(
            record =
              attempt.record.copy(
                trace =
                  listOf(
                    es.wiyarmir.pizco.evaluation.TraceEntry(
                      "run",
                      "a1",
                      "k1",
                      DinnerToolNames.SEARCH,
                      noSuchDish,
                      dispatched = true,
                      deduplicated = false,
                      outcomeCode = null,
                    )
                  )
              )
          )
      }
    val markdown = SmokeChecks.markdown(store.manifest(), attempts, prompts(store.root))
    assertEquals("not verified", verdict(markdown, "grammar"), markdown)
  }

  @Test
  fun aHarnessDefectOrAnUnstatedBudgetFailsItsCheck() {
    val store = smokeRun(smokeRepo())
    val attempts = store.attempts()
    val defect = attempts[0]
    val unstated = attempts[1]
    val markdown =
      checks(
        store,
        attempts.map {
          when (it) {
            defect -> it.copy(record = it.record.copy(disposition = Disposition.HARNESS_DEFECT))
            unstated ->
              it.copy(record = it.record.copy(budgets = it.record.budgets.copy(maxRepairs = null)))
            else -> it
          }
        },
      )

    assertEquals("not verified", verdict(markdown, "harness"), markdown)
    assertEquals(listOf(where(defect)), offending(markdown, "harness"))
    assertEquals("not verified", verdict(markdown, "records"), markdown)
    assertEquals(listOf("${where(unstated)}: budgets"), offending(markdown, "records"))
  }

  // ---- the bounds, on the runner

  private val served = CopyOnWriteArrayList<String>()

  private fun countingModels(onServe: () -> Unit = {}) =
    fakes(
      steps = { listOf(ScriptedModelAdapter.text("Done.")) },
      onServe = {
        served += "x"
        onServe()
      },
    )

  private fun smokeTask(id: String) =
    Scenario(
      id = id,
      version = 1,
      catalogue = RecipeCatalogues.V1_ID,
      conversation = listOf(ConversationEntry(firstRequest)),
      category = TaskCategory.straightforward,
    )

  /** A run directory under [smokeRoot] holding a manifest of one task over [cells]. */
  private fun runStore(run: String, cells: List<Cell> = ALL_CELLS): CampaignStore {
    val plan = CampaignPlan.build(listOf("a"), 1, 1, cells, listOf("B"))
    return CampaignStore(smokeRoot.resolve(run)).also {
      it.create(syntheticManifest(plan).copy(mode = CampaignMode.smoke))
    }
  }

  private fun smokeRunner(
    store: CampaignStore,
    now: () -> Long,
    models: Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> = countingModels(),
  ) =
    CampaignRunner(
      store = store,
      tasks = mapOf("a" to smokeTask("a")),
      models = models,
      executor =
        AttemptExecutor(
          clock = TimeSource.Monotonic,
          epochClock = EpochClock { now() },
          hardware = Hardware(),
          ingredients = IngredientMap(emptyMap(), emptyMap()),
          onEvent = {},
          grade = false,
        ),
      now = now,
      startGuard = SmokeBounds(smokeRoot, now)::beforeExecution,
    )

  private fun startedIn(store: CampaignStore): List<Path> =
    if (!store.root.resolve("attempts").exists()) emptyList()
    else
      Files.walk(store.root.resolve("attempts")).use { files ->
        files.filter { it.name.endsWith(".started.json") }.toList()
      }

  private fun seedStarted(run: String, count: Int) {
    val dir = smokeRoot.resolve(run).resolve("attempts/seeded/r1")
    Files.createDirectories(dir)
    repeat(count) { dir.resolve("s$it.started.json").writeText("{}") }
  }

  private val t0 = 1_800_000_000_000L

  private fun seedBounds(first: Long = t0) {
    Files.createDirectories(smokeRoot)
    smokeRoot
      .resolve("bounds.json")
      .writeText(
        PizcoJson.encodeToString(
          SmokeBoundsRecord.serializer(),
          SmokeBoundsRecord(
            first,
            first + SMOKE_WINDOW_MILLIS,
            SMOKE_MAX_EXECUTIONS,
            SMOKE_MAX_RUNS,
          ),
        )
      )
  }

  @Test
  fun noExecutionStartsAtSixHundredStartedRecords() = runBlocking {
    seedStarted("run-1", 300)
    seedStarted("run-2", 300)
    val store = runStore("run-3")

    val progress = smokeRunner(store, now = { t0 }).run()

    assertEquals(emptyList(), served.toList())
    assertEquals(emptyList(), startedIn(store))
    assertEquals(StopReason.bound, assertNotNull(progress.stops).single().reason)
    assertEquals(3, campaignExitCode(progress))
    assertEquals(SMOKE_MAX_EXECUTIONS, SmokeBounds(smokeRoot) { t0 }.startedRecords())
  }

  @Test
  fun theSixHundredthExecutionIsTheLast() = runBlocking {
    seedStarted("run-1", 300)
    seedStarted("run-2", 299)
    val store = runStore("run-3")

    val progress = smokeRunner(store, now = { t0 }).run()

    assertEquals(1, served.size)
    assertEquals(1, startedIn(store).size)
    assertEquals(StopReason.bound, assertNotNull(progress.stops).single().reason)
    assertEquals(SMOKE_MAX_EXECUTIONS, SmokeBounds(smokeRoot) { t0 }.startedRecords())
  }

  @Test
  fun noExecutionStartsAtOrAfterTheSharedSmokeDeadline() = runBlocking {
    seedBounds()
    val before = smokeRoot.resolve("bounds.json").readBytes()
    val store = runStore("run-1")

    val progress = smokeRunner(store, now = { t0 + SMOKE_WINDOW_MILLIS }).run()

    assertEquals(emptyList(), served.toList())
    assertEquals(emptyList(), startedIn(store))
    assertEquals(StopReason.deadline, assertNotNull(progress.stops).single().reason)
    assertContentEquals(before, smokeRoot.resolve("bounds.json").readBytes())
  }

  @Test
  fun theBoundedDrainFinishesAnExecutionSpanningTheDeadline() = runBlocking {
    seedBounds()
    val deadline = t0 + SMOKE_WINDOW_MILLIS
    val time = AtomicLong(deadline - 1)
    val store = runStore("run-1")
    val plan = store.manifest().plan

    // The execution starts 1 ms before the deadline and runs for its whole 90 s wall budget.
    val progress =
      smokeRunner(store, now = { time.get() }, models = countingModels { time.addAndGet(90_000) })
        .run()

    assertEquals(1, served.size, "nothing starts after it")
    val kept = store.attempts().single()
    assertEquals(plan.first(), kept.entry, "its final record is kept")
    assertEquals(deadline - 1, kept.record.startedAt)
    assertEquals(deadline - 1 + 90_000, kept.record.finishedAt)
    assertTrue(kept.record.finishedAt - t0 <= SMOKE_WINDOW_MILLIS + 90_000)
    assertEquals(
      listOf(kept.entry),
      startedIn(store).map { path ->
        ReportJson.decodeFromString(StartedRecord.serializer(), path.readText()).entry
      },
    )
    assertEquals(StopReason.deadline, assertNotNull(progress.stops).single().reason)
  }

  @Test
  fun everyRunSharesTheFirstExecutionsDeadline() = runBlocking {
    val time = AtomicLong(t0)
    val cells = listOf(Cell(Tools.all, LlamaMode.CONSTRAINED))
    smokeRunner(runStore("run-1", cells), now = { time.get() }).run()
    assertEquals(2, served.size, "one cell for each model")
    val bounds = smokeRoot.resolve("bounds.json")
    assertTrue(bounds.exists(), "the first execution writes bounds.json")
    val written = bounds.readBytes()
    assertEquals(
      SmokeBoundsRecord(t0, t0 + SMOKE_WINDOW_MILLIS, SMOKE_MAX_EXECUTIONS, SMOKE_MAX_RUNS),
      PizcoJson.decodeFromString(SmokeBoundsRecord.serializer(), bounds.readText()),
    )

    time.set(t0 + 3_600_000)
    val second = runStore("run-2", cells)
    val progress = smokeRunner(second, now = { time.get() }).run()
    assertEquals(StopReason.complete, assertNotNull(progress.stops).single().reason)
    assertEquals(4, served.size)
    assertContentEquals(written, bounds.readBytes(), "run-2 reads run-1's bounds")

    time.set(t0 + SMOKE_WINDOW_MILLIS)
    val third = runStore("run-3", cells)
    val late = smokeRunner(third, now = { time.get() }).run()
    assertEquals(StopReason.deadline, assertNotNull(late.stops).single().reason)
    assertEquals(4, served.size, "nothing starts at the deadline run-1 set")
    assertContentEquals(written, bounds.readBytes())
  }

  @Test
  fun startedRecordsCountRetriesAndInterruptionsAcrossRuns() {
    fun write(relative: String) {
      val file = smokeRoot.resolve(relative)
      Files.createDirectories(file.parent)
      file.writeText("{}")
    }
    val first = "run-1/attempts/t/r1"
    write("$first/s.started.json")
    write("$first/s.interrupted-1.started.json")
    write("$first/s.retry-1.started.json")
    write("run-2/attempts/t/r1/s.started.json")
    // None of these is a started record of a smoke run.
    write("$first/s.json")
    write("$first/s.events.jsonl")
    write("$first/s.started.json.tmp")
    write("elsewhere/attempts/t/r1/s.started.json")

    assertEquals(4, SmokeBounds(smokeRoot) { t0 }.startedRecords())
  }
}
