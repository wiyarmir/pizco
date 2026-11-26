package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.corpus.CorpusFiles
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelProbe
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskPartition
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.time.Instant
import kotlin.io.path.copyTo
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import org.junit.jupiter.api.io.TempDir

class CampaignCliTest {
  @TempDir lateinit var temp: Path

  private val tasksDir: Path = Paths.get(System.getProperty("tasks.dir") ?: "tasks")
  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val developmentDir: Path =
    Paths.get(System.getProperty("development.dir") ?: "development-v2")

  private val out
    get() = temp.resolve("campaign")

  private class Run(val code: Int, val stdout: String, val stderr: String)

  private fun run(
    vararg argv: String,
    models: (CampaignArgs) -> Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> = {
      fail("a model was loaded")
    },
  ): Run {
    val stdout = ByteArrayOutputStream()
    val stderr = ByteArrayOutputStream()
    val originalOut = System.out
    val originalErr = System.err
    System.setOut(PrintStream(stdout, true))
    System.setErr(PrintStream(stderr, true))
    return try {
      Run(runCampaign(argv.toList(), emptyMap(), models), stdout.toString(), stderr.toString())
    } finally {
      System.setOut(originalOut)
      System.setErr(originalErr)
    }
  }

  private fun common(corpus: Path = tasksDir) =
    arrayOf(
      "--corpus",
      corpus.toString(),
      "--out",
      out.toString(),
      "--candidate",
      "/models/candidate.gguf",
      "--reference",
      "/models/reference.gguf",
    )

  /** `plan <ordinal> <taskId> r<repeat> <stem> <seed>`, one line per planned attempt. */
  private fun planned(stdout: String): List<List<String>> =
    stdout.lines().filter { it.startsWith("plan ") }.map { it.split(" ") }

  private fun fakes(
    steps: (ModelRole, LlamaMode) -> List<ScriptedStep> = { _, _ ->
      listOf(ScriptedModelAdapter.text("Ok."))
    }
  ): Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> =
    ModelRole.entries
      .flatMap { role -> LlamaMode.entries.map { role to it } }
      .associateWith { (role, mode) ->
        ModelUnderTest(
          name = role.name,
          adapterFactory = { _, _ -> ScriptedModelAdapter(steps(role, mode)) },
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

  private fun digestOf(dir: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (file in dir.listDirectoryEntries().sortedBy { it.name }) {
      digest.update(file.name.encodeToByteArray())
      digest.update(file.readBytes())
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  @Test
  fun parsesAllFlags() {
    val parsed =
      parseCampaignArgs(
        listOf(
          "--corpus",
          "evaluation/tasks",
          "--out",
          "out/c",
          "--candidate",
          "/m/c.gguf",
          "--reference",
          "/m/r.gguf",
          "--repeats",
          "2",
          "--seed-base",
          "5",
          "--only",
          "a",
          "--only",
          "b",
          "--cells",
          "all/constrained,state_dependent/unconstrained",
          "--deadline",
          "2026-12-01T00:00:00Z",
          "--partition",
          "development",
          "--dry-run",
          "--evaluation-version",
          "eval-2",
          "--skip-freeze",
          "--budgets",
          "maxTurns=5,maxToolCalls=9,wallDeadlineMillis=30000,maxRepairs=2,maxOutputTokens=256",
        )
      )

    assertEquals(
      CampaignArgs(
        corpus = Paths.get("evaluation/tasks"),
        out = Paths.get("out/c"),
        candidate = Paths.get("/m/c.gguf"),
        reference = Paths.get("/m/r.gguf"),
        repeats = 2,
        seedBase = 5,
        only = setOf("a", "b"),
        cells =
          listOf(
            Cell(Tools.all, LlamaMode.CONSTRAINED),
            Cell(Tools.state_dependent, LlamaMode.UNCONSTRAINED),
          ),
        deadline = Instant.parse("2026-12-01T00:00:00Z"),
        partition = TaskPartition.DEVELOPMENT,
        dryRun = true,
        evaluationVersion = "eval-2",
        skipFreeze = true,
        budgets =
          ScenarioBudgets(
            maxTurns = 5,
            maxToolCalls = 9,
            wallDeadlineMillis = 30_000,
            maxRepairs = 2,
            maxOutputTokens = OutputTokenLimit.Capped(256),
          ),
      ),
      assertIs<CampaignParseResult.Parsed>(parsed).args,
    )
    val defaults =
      parseCampaignArgs(
        listOf("--corpus", "c", "--out", "o", "--candidate", "a", "--reference", "b")
      )
    assertEquals(ALL_CELLS, assertIs<CampaignParseResult.Parsed>(defaults).args.cells)
    assertIs<CampaignParseResult.Invalid>(
      parseCampaignArgs(listOf("--corpus", "c", "--out", "o", "--candidate", "a"))
    )
    assertIs<CampaignParseResult.Invalid>(
      parseCampaignArgs(listOf("--corpus", "c", "--budgets", "maxTurns=5"))
    )
  }

  @Test
  fun deadlineIsOnlyAcceptedOnAFreshStart() {
    val fresh = run(*common(), "--skip-freeze", "--deadline", "2026-12-01T00:00:00Z", "--dry-run")
    assertEquals(0, fresh.code, fresh.stderr)

    val ids = listOf("quick-vegetarian-week")
    CampaignStore(out)
      .create(
        CampaignManifest(
          evaluationVersion = "eval-1",
          corpusVersion = "tasks",
          corpusHash = "hash",
          frozenCommit = null,
          headCommit = "head",
          createdAt = 0,
          deadlineEpochMillis = 1_000,
          repeats = 1,
          seedBase = 1,
          cells = ALL_CELLS.map { "${it.tools.name}/${it.grammar.label}" },
          candidate = ModelRecord("candidate"),
          reference = ModelRecord("reference"),
          engineBuild = "test",
          budgets = BudgetRecord(8, 8, 60_000),
          plan = CampaignPlan.build(ids, 1, 1),
        )
      )
    val before = out.resolve("campaign.json").readText()

    val resumed = run(*common(), "--skip-freeze", "--deadline", "2026-12-01T00:00:00Z")

    assertEquals(2, resumed.code)
    assertContains(resumed.stderr, "--deadline is accepted only on a fresh start")
    assertEquals(before, out.resolve("campaign.json").readText(), "the stored deadline stands")
  }

  @Test
  fun skipFreezeIsRefusedForTheCorpusDirectory() {
    val run = run(*common(corpusDir), "--skip-freeze", "--dry-run")

    assertEquals(2, run.code)
    assertContains(run.stderr, "--skip-freeze is accepted only with --corpus evaluation/tasks")
    assertTrue(planned(run.stdout).isEmpty())
  }

  /**
   * A committed repository whose `evaluation/development-v2` holds corpus-v1's [task] as a
   * corpus-graded development task beside a JSON file that is not a task, and whose
   * `evaluation/corpus-v1/INGREDIENTS.md` is [ingredients] (null: absent).
   */
  private fun developmentCopy(
    task: String = "27-dairy-free-household.json",
    ingredients: String? = corpusDir.resolve("INGREDIENTS.md").readText(),
  ): Path {
    val repo = temp.resolve("repo")
    val copy = Files.createDirectories(repo.resolve("evaluation/development-v2"))
    corpusDir.resolve(task).copyTo(copy.resolve(task))
    // Not a task file name: the corpus loader reads `NN-name.json` files alone.
    copy.resolve("review-log.json").writeText("""{"rows":[]}""")
    if (ingredients != null) {
      Files.createDirectories(repo.resolve("evaluation/corpus-v1"))
        .resolve("INGREDIENTS.md")
        .writeText(ingredients)
    }
    fun git(vararg args: String) =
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
    git("init", "-q")
    git("add", "-A")
    git("commit", "-q", "-m", "development copy")
    return repo
  }

  @Test
  fun skipFreezeIsAcceptedForTheDevelopmentCopy() {
    val repo = developmentCopy()
    val copy = repo.resolve("evaluation/development-v2")

    val run = run(*common(copy), "--skip-freeze", "--repeats", "1", models = { fakes() })

    assertEquals(0, run.code, run.stderr)
    val store = CampaignStore(out)
    val manifest = store.manifest()
    assertEquals("development-v2", manifest.corpusVersion)
    assertEquals(null, manifest.frozenCommit, "the development copy runs without a freeze")
    assertEquals(null, manifest.mode)
    assertEquals(
      corpusHash(CorpusFiles.loadAll(copy)),
      manifest.corpusHash,
      "loaded as a graded corpus",
    )
    val attempts = store.attempts()
    assertEquals(8, attempts.size)
    assertTrue(attempts.all { it.record.graded && it.record.acceptableGrade != null })
    assertTrue(attempts.all { it.entry.taskId == "27-dairy-free-household" })
  }

  @Test
  fun theDevelopmentCopyGradesWithCorpusV1Ingredients() {
    val absent = developmentCopy(ingredients = null)
    val copy = absent.resolve("evaluation/development-v2")
    val missing = run(*common(copy), "--skip-freeze", "--repeats", "1", models = { fakes() })
    assertEquals(2, missing.code)
    assertContains(
      missing.stderr,
      "no ${absent.toRealPath().resolve("evaluation/corpus-v1/INGREDIENTS.md")}",
    )
    assertFalse(out.exists())

    absent.resolve("evaluation/corpus-v1").let(Files::createDirectories)
    absent.resolve("evaluation/corpus-v1/INGREDIENTS.md").writeText("| a | b | c |")
    val unreadable = run(*common(copy), "--skip-freeze", "--repeats", "1", models = { fakes() })
    assertEquals(2, unreadable.code)
    assertContains(
      unreadable.stderr,
      "unreadable ${absent.toRealPath().resolve("evaluation/corpus-v1/INGREDIENTS.md")}",
    )
    assertFalse(out.exists())

    absent
      .resolve("evaluation/corpus-v1/INGREDIENTS.md")
      .writeText(corpusDir.resolve("INGREDIENTS.md").readText())
    val graded = run(*common(copy), "--skip-freeze", "--repeats", "1", models = { fakes() })
    assertEquals(0, graded.code, graded.stderr)
    assertTrue(CampaignStore(out).attempts().all { it.record.acceptableGrade != null })
  }

  @Test
  fun theCorpusRequiresFreezeJson() {
    val corpus = Files.createDirectories(temp.resolve("corpus-v9"))
    tasksDir.resolve("01-quick-vegetarian-week.json").copyTo(corpus.resolve("001-quick.json"))

    val run = run(*common(corpus), "--dry-run")

    assertEquals(2, run.code)
    assertContains(run.stderr, corpus.resolve("FREEZE.json").toString())
    assertTrue(planned(run.stdout).isEmpty())
    assertFalse(out.exists())
  }

  @Test
  fun aCorpusWithoutIngredientsMdIsRefused() {
    val corpus = Files.createDirectories(temp.resolve("corpus-v9"))
    tasksDir.resolve("01-quick-vegetarian-week.json").copyTo(corpus.resolve("001-quick.json"))
    corpus
      .resolve("FREEZE.json")
      .writeText("""{"evaluationVersion":"eval-1","frozenCommit":"a","frozenTree":"t"}""")

    val run = run(*common(corpus), "--dry-run")

    assertEquals(2, run.code)
    assertContains(run.stderr, "no ${corpus.resolve("INGREDIENTS.md")}")
    assertTrue(planned(run.stdout).isEmpty(), "no plan without the map its grading reads")
    assertFalse(out.exists())
  }

  @Test
  fun budgetsOverrideIsRefusedWithoutSkipFreeze() {
    val run =
      run(
        *common(corpusDir),
        "--budgets",
        "maxTurns=5,maxToolCalls=9,wallDeadlineMillis=1,maxRepairs=1,maxOutputTokens=uncapped",
      )

    assertEquals(2, run.code)
    assertContains(run.stderr, "--budgets is accepted only together with --skip-freeze")
    assertFalse(out.exists())
  }

  @Test
  fun budgetsOverrideIsAppliedToEveryTaskAndRecordedInTheManifest() {
    val before = digestOf(tasksDir)

    val run =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--only",
        "vegan-family-four",
        "--repeats",
        "1",
        "--budgets",
        "maxTurns=5,maxToolCalls=9,wallDeadlineMillis=30000,maxRepairs=2,maxOutputTokens=256",
        models = { fakes() },
      )

    assertEquals(0, run.code, run.stderr)
    val expected =
      BudgetRecord(
        maxTurns = 5,
        maxToolCalls = 9,
        wallDeadlineMillis = 30_000,
        maxRepairs = 2,
        maxOutputTokens = OutputTokenLimit.Capped(256),
      )
    val manifest =
      ReportJson.decodeFromString(
        CampaignManifest.serializer(),
        out.resolve("campaign.json").readText(),
      )
    assertEquals(expected, manifest.budgets)
    assertEquals(null, manifest.frozenCommit, "a development benchmark runs without a freeze")
    val attempts = CampaignStore(out).attempts()
    assertEquals(16, attempts.size)
    assertTrue(
      attempts.all { it.record.budgets == expected },
      attempts.map { it.record.budgets }.toString(),
    )
    assertEquals(before, digestOf(tasksDir), "the task files are never rewritten")
  }

  @Test
  fun budgetsOverrideTakesAllFiveFields() {
    val run =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--repeats",
        "1",
        "--budgets",
        "maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000,maxRepairs=1,maxOutputTokens=uncapped",
        models = { fakes() },
      )

    assertEquals(0, run.code, run.stderr)
    val expected = BudgetRecord(13, 12, 90000, 1, OutputTokenLimit.Uncapped)
    val text = out.resolve("campaign.json").readText()
    val manifest = ReportJson.decodeFromString(CampaignManifest.serializer(), text)
    assertEquals(expected, manifest.budgets)
    assertContains(text, "\"maxOutputTokens\": \"uncapped\"", message = text)
    val attempts = CampaignStore(out).attempts()
    assertEquals(8, attempts.size)
    assertTrue(
      attempts.all { it.record.budgets == expected },
      attempts.map { it.record.budgets }.toString(),
    )
  }

  @Test
  fun aThreeFieldBudgetsOverrideIsRefused() {
    val run =
      run(
        *common(),
        "--skip-freeze",
        "--budgets",
        "maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000",
        "--dry-run",
      )

    assertEquals(2, run.code)
    val fiveKeys =
      "maxTurns=<n>,maxToolCalls=<n>,wallDeadlineMillis=<n>,maxRepairs=<n>," +
        "maxOutputTokens=<n|uncapped>"
    assertContains(run.stderr, fiveKeys)
    // The refusal and the usage text below it both name the format, and only the five-key one.
    val named = Regex(Regex.escape("maxTurns=<n>")).findAll(run.stderr).count()
    assertEquals(2, named, run.stderr)
    assertEquals(named, Regex(Regex.escape(fiveKeys)).findAll(run.stderr).count(), run.stderr)
    assertTrue(planned(run.stdout).isEmpty())
    assertFalse(out.exists())
  }

  private fun budgetsArg(budgets: String): CampaignParseResult =
    parseCampaignArgs(
      listOf("--corpus", "c", "--out", "o", "--candidate", "a", "--reference", "b") +
        listOf("--budgets", budgets)
    )

  @Test
  fun maxRepairsZeroIsAcceptedAndNegativeRefused() {
    val zero =
      budgetsArg("maxTurns=1,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=0,maxOutputTokens=1")
    assertEquals(0, assertIs<CampaignParseResult.Parsed>(zero).args.budgets?.maxRepairs)
    assertIs<CampaignParseResult.Invalid>(
      budgetsArg("maxTurns=1,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=-1,maxOutputTokens=1")
    )
    assertIs<CampaignParseResult.Invalid>(
      budgetsArg("maxTurns=0,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=0,maxOutputTokens=1"),
      "the other four stay positive",
    )
    assertIs<CampaignParseResult.Invalid>(
      budgetsArg("maxTurns=1,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=0,maxOutputTokens=0")
    )
  }

  @Test
  fun anIntBudgetBeyondIntRangeIsRefusedNotWrapped() {
    for (budgets in
      listOf(
        "maxTurns=1,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=1,maxOutputTokens=3000000000",
        "maxTurns=3000000000,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=1,maxOutputTokens=1",
        "maxTurns=1,maxToolCalls=3000000000,wallDeadlineMillis=1,maxRepairs=1,maxOutputTokens=1",
        "maxTurns=1,maxToolCalls=1,wallDeadlineMillis=1,maxRepairs=3000000000,maxOutputTokens=1",
      )) {
      assertIs<CampaignParseResult.Invalid>(budgetsArg(budgets), budgets)
    }
    val long =
      budgetsArg(
        "maxTurns=1,maxToolCalls=1,wallDeadlineMillis=3000000000,maxRepairs=1,maxOutputTokens=1"
      )
    assertEquals(
      3_000_000_000L,
      assertIs<CampaignParseResult.Parsed>(long).args.budgets?.wallDeadlineMillis,
      "the deadline is a Long",
    )
  }

  @Test
  fun aScriptedAdapterFailureReachesTheSummaryTable() {
    val failing = fakes { role, mode ->
      if (role == ModelRole.candidate && mode == LlamaMode.CONSTRAINED) {
        listOf(ScriptedStep.Fail(ModelFailure("llama_deadline", "deadline at /tmp/x")))
      } else listOf(ScriptedModelAdapter.text("Ok."))
    }
    val run =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--repeats",
        "1",
        models = { failing },
      )
    assertEquals(0, run.code, run.stderr)
    val codes =
      CampaignStore(out).attempts().associate {
        it.entry.fileStem() to it.record.adapterFailureCode
      }
    assertEquals(
      setOf("A0-candidate-all-constrained", "A0-candidate-state_dependent-constrained"),
      codes.filterValues { it == "llama_deadline" }.keys,
      codes.toString(),
    )

    val report = run("report", "--out", out.toString())

    assertEquals(0, report.code, report.stderr)
    val summary = out.resolve("SUMMARY.md").readText()
    val rows = summary.lines()
    assertTrue("| candidate | all / constrained | llama_deadline | 1 |" in rows, summary)
    assertTrue(
      "| candidate | state_dependent / constrained | llama_deadline | 1 |" in rows,
      summary,
    )
    assertTrue("| candidate | all / unconstrained | none | 0 |" in rows, summary)
    assertFalse("/tmp/x" in summary, "the adapter's message is never reported")
  }

  @Test
  fun dryRunPrintsThePlanAndWritesNothing() {
    val run = run(*common(), "--skip-freeze", "--only", "quick-vegetarian-week", "--dry-run")

    assertEquals(0, run.code, run.stderr)
    val expected =
      CampaignPlan.build(listOf("quick-vegetarian-week"), 3, 1, contracts = listOf("A0"))
    assertEquals(
      expected.map {
        listOf(
          "plan",
          "${it.ordinal}",
          it.taskId,
          "r${it.repeat}",
          it.fileStem(),
          "${it.seed}",
        )
      },
      planned(run.stdout),
    )
    assertFalse(out.exists(), "a dry run creates no directory")
  }

  @Test
  fun contractsAreStoredAsAPlanFactor() {
    val two = arrayOf("--only", "quick-vegetarian-week", "--only", "vegan-family-four")
    val run =
      run(*common(), "--skip-freeze", *two, "--repeats", "1", "--contracts", "A0,B", "--dry-run")

    assertEquals(0, run.code, run.stderr)
    val lines = planned(run.stdout)
    assertEquals(32, lines.size)
    val stems = lines.map { it[4] }
    assertEquals(16, stems.count { it.startsWith("A0-") })
    assertEquals(16, stems.count { it.startsWith("B-") })
    val ids = CorpusFiles.loadAll(tasksDir).map { it.id }.filter { it in two }
    assertEquals(
      CampaignPlan.build(ids, 1, 1, contracts = listOf("A0", "B")).map {
        listOf("plan", "${it.ordinal}", it.taskId, "r${it.repeat}", it.fileStem(), "${it.seed}")
      },
      lines,
    )
    assertFalse(out.exists(), "a dry run creates no directory")
  }

  @Test
  fun anUnknownContractIdIsRefused() {
    for (value in listOf("A0,D", "A0,A0", "", "A0,,B")) {
      val run =
        run(*common(), "--skip-freeze", "--only", "quick-vegetarian-week", "--contracts", value)
      assertEquals(2, run.code, "--contracts '$value': ${run.stdout}")
      assertContains(run.stderr, "--contracts needs a comma list of distinct contract ids")
    }
    val missing = run(*common(), "--skip-freeze", "--contracts")
    assertEquals(2, missing.code)
    assertFalse(out.exists(), "a refused contract list writes nothing")
  }

  @Test
  fun withoutContractsTheShippedDefaultIsRecorded() {
    val run =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--repeats",
        "1",
        models = { fakes() },
      )

    assertEquals(0, run.code, run.stderr)
    val manifest =
      ReportJson.decodeFromString(
        CampaignManifest.serializer(),
        out.resolve("campaign.json").readText(),
      )
    assertEquals(listOf("A0"), manifest.contracts!!.map { it.id })
    assertEquals(SHIPPED_SEARCH_CONTRACT, manifest.contracts!!.single().id)
    assertEquals(listOf(ContractIdentities.of(SearchContracts.A0)), manifest.contracts)
    assertEquals(ContractIdentities.instructionsHash(), manifest.instructionsHash)
    assertTrue(manifest.plan.all { it.contract == "A0" }, "every entry names its contract")
    val attempts = CampaignStore(out).attempts()
    assertEquals(8, attempts.size)
    assertTrue(attempts.all { it.entry.contract == "A0" })
    assertTrue(
      out.resolve("attempts/quick-vegetarian-week/r1/A0-candidate-all-constrained.json").exists()
    )

    // A resume naming the same default contract explicitly is the same experiment.
    val resumed =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--repeats",
        "1",
        "--contracts",
        "A0",
        models = { fakes() },
      )
    assertEquals(0, resumed.code, resumed.stderr)
    val other =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--repeats",
        "1",
        "--contracts",
        "A0,B",
        models = { fakes() },
      )
    assertEquals(2, other.code)
    assertContains(other.stderr, "resume refused: contracts differs")
  }

  @Test
  fun dryRunAppendsNoRunnerLine() {
    val only = arrayOf("--skip-freeze", "--only", "quick-vegetarian-week", "--repeats", "1")
    val fresh = run(*common(), *only, "--dry-run")
    assertEquals(0, fresh.code, fresh.stderr)
    assertFalse(out.resolve("runner.jsonl").exists(), "a fresh dry run appends no runner line")

    val real = run(*common(), *only, models = { fakes() })
    assertEquals(0, real.code, real.stderr)
    val runnerLog = out.resolve("runner.jsonl")
    assertTrue(runnerLog.exists(), "a real run appends to runner.jsonl")
    assertEquals(2, runnerLog.readText().lines().count { it.isNotEmpty() }, "one start, one stop")
    val before = runnerLog.readBytes()

    val resumed = run(*common(), *only, "--dry-run")

    assertEquals(0, resumed.code, resumed.stderr)
    assertContains(resumed.stdout, "resume")
    assertTrue(before.contentEquals(runnerLog.readBytes()), "a resumed dry run appends nothing")
  }

  @Test
  fun onlyFiltersTheTaskList() {
    val run =
      run(
        *common(),
        "--skip-freeze",
        "--only",
        "quick-vegetarian-week",
        "--only",
        "vegan-family-four",
        "--dry-run",
      )

    assertEquals(0, run.code, run.stderr)
    assertEquals(
      setOf("quick-vegetarian-week", "vegan-family-four"),
      planned(run.stdout).map { it[2] }.toSet(),
    )

    val unknown = run(*common(), "--skip-freeze", "--only", "no-such-task", "--dry-run")
    assertEquals(2, unknown.code)
    assertContains(unknown.stderr, "no-such-task")
  }

  @Test
  fun partitionDevelopmentExcludesHeldOutTasks() {
    val run = run(*common(), "--skip-freeze", "--partition", "development", "--dry-run")

    assertEquals(0, run.code, run.stderr)
    val ids = planned(run.stdout).map { it[2] }.toSet()
    assertEquals(14, ids.size)
    val heldOut =
      tasksDir
        .listDirectoryEntries("*.json")
        .filter { "\"heldOut\": true" in it.readText() }
        .map { Regex("\"id\": \"([^\"]+)\"").find(it.readText())!!.groupValues[1] }
        .toSet()
    assertEquals(6, heldOut.size)
    assertTrue(ids.none { it in heldOut }, "no held-out task is planned: ${ids intersect heldOut}")
  }

  @Test
  fun reportWritesSummaryPacketsAndEstimate() {
    // The report finds the tasks as `evaluation/<corpusVersion>` of the repository it runs in,
    // here the development benchmark's, and checks them against the manifest's corpus hash.
    val ids = CorpusFiles.loadAll(tasksDir).map { it.id }.take(2)
    val selected = CorpusFiles.loadAll(tasksDir).filter { it.id in ids }
    val plan = CampaignPlan.build(ids, 1, 1)
    writeCampaign(out, plan, corpusHash = corpusHash(selected), corpusVersion = "tasks") { entry ->
      when (entry.ordinal) {
        0 -> Planned.Done(recordFor(entry, AttemptStatus.HUMAN_REVIEW))
        1 -> Planned.Unfinished
        2 -> Planned.NeverStarted
        else -> Planned.Done(recordFor(entry, AttemptStatus.PASSED))
      }
    }

    val report = run("report", "--out", out.toString(), "--estimate", "tasks=100,repeats=3")

    assertEquals(0, report.code, report.stderr)
    val summary = out.resolve("SUMMARY.md").readText()
    assertContains(summary, "| overall | 0.929 | 13 | 0 | 1 | 14/16 | 0 | 0 | 0 | 2 | 1 | ")
    val estimate = summary.substringAfter("## Estimate")
    assertContains(estimate, "- expected: 0.07 h")
    assertContains(estimate, "| candidate/all/constrained | 300 | 100.0 | 100 | 0.000 |")
    assertEquals(8, estimate.lines().count { it.matches(Regex("""\| \w+/\w+/\w+ \| 300 \|.*""")) })
    val mapping = Packets.mapping(out)
    assertEquals(listOf("case-0001"), mapping.keys.toList())
    assertEquals(Packets.recordPath(plan[0]), mapping.getValue("case-0001").path)
    assertTrue(out.resolve("packets/case-0001.md").exists())
    assertFalse(out.resolve("SECONDARY.md").exists(), "no adjudication yet")

    val adjudication = Files.createDirectories(out.resolve("adjudication"))
    adjudication
      .resolve("case-0001.json")
      .writeText("""{"caseId":"case-0001","decision":"success","reason":"saved as asked"}""")
    assertEquals(0, run("report", "--out", out.toString()).code)
    val secondary = out.resolve("SECONDARY.md").readText()
    assertContains(secondary, "| overall | 14 | 0 | 0 | 0 | 14 | 1.000 |")
    assertFalse("## Estimate" in out.resolve("SUMMARY.md").readText(), "only when asked")

    Files.delete(out.resolve("SUMMARY.md"))
    Files.delete(out.resolve("packets/case-0001.md"))
    assertEquals(0, run("packets", "--out", out.toString()).code)
    assertTrue(out.resolve("packets/case-0001.md").exists())
    assertFalse(out.resolve("SUMMARY.md").exists(), "packets rewrites only the packets")
  }

  @Test
  fun reportRefusesAMissingOrInvalidOut() {
    assertEquals(2, run("report").code)
    assertEquals(2, run("packets").code)
    assertEquals(2, run("report", "--out", temp.resolve("nowhere").toString()).code)
    assertEquals(2, run("report", "--out", temp.toString(), "--estimate", "tasks=100").code)
    val ids = CorpusFiles.loadAll(tasksDir).map { it.id }.take(1)
    writeCampaign(
      out,
      CampaignPlan.build(ids, 1, 1),
      corpusHash = "other",
      corpusVersion = "tasks",
    ) {
      Planned.NeverStarted
    }
    val mismatch = run("report", "--out", out.toString())
    assertEquals(2, mismatch.code)
    assertContains(mismatch.stderr, "corpus hash")
    assertFalse(out.resolve("SUMMARY.md").exists())
  }

  /** Two development tasks of `evaluation/tasks`, which `campaign report` and `select` load. */
  private fun devTasks(): Pair<List<String>, String> {
    val ids = CorpusFiles.loadAll(tasksDir).map { it.id }.take(2)
    return ids to corpusHash(CorpusFiles.loadAll(tasksDir).filter { it.id in ids })
  }

  @Test
  fun reportOnALegacyCampaignWritesNoArmsMd() {
    val (ids, hash) = devTasks()
    writeCampaign(out, CampaignPlan.build(ids, 1, 1), corpusHash = hash, corpusVersion = "tasks") {
      Planned.Done(recordFor(it))
    }
    val legacy = run("report", "--out", out.toString())
    assertEquals(0, legacy.code, legacy.stderr)
    assertTrue(out.resolve("SUMMARY.md").exists())
    assertFalse(out.resolve("ARMS.md").exists(), "a single-contract campaign has no arms")

    val several = temp.resolve("several")
    writeBatch(several, listOf("A0", "A"), ids, 1, hash, "tasks") { _, _, _ -> 1 }
    val report = run("report", "--out", several.toString())
    assertEquals(0, report.code, report.stderr)
    val arms = several.resolve("ARMS.md").readText()
    assertContains(arms, "- contracts: A0, A")
    assertContains(arms, "- complete: yes (resolved 32/32 planned entries)")
  }

  @Test
  fun selectRefusesABatchOutsideTheDevelopmentCorpus() {
    val (ids, hash) = devTasks()
    writeBatch(out, listOf("A0", "A"), ids, 1, hash, "tasks") { _, _, _ -> 1 }
    val file = temp.resolve("SELECTION.md")

    val select = run("select", "--batch", out.toString(), "--out", file.toString())

    assertEquals(2, select.code)
    assertContains(select.stderr, "corpus version tasks is not development-v2")
    assertFalse(file.exists(), "a refusal writes no selection document")
    assertEquals(2, run("select", "--out", file.toString()).code)
    assertEquals(2, run("select", "--batch", out.toString()).code)
    assertEquals(
      2,
      run("select", "--batch", temp.resolve("none").toString(), "--out", "$file").code,
    )
  }

  /**
   * Two tasks of `evaluation/development-v2`, the corpus `campaign select` reads its batches on.
   */
  private fun developmentTasks(): Pair<List<String>, String> {
    val all = CorpusFiles.loadAll(developmentDir)
    val ids = all.map { it.id }.take(2)
    return ids to corpusHash(all.filter { it.id in ids })
  }

  @Test
  fun selectOnACompleteDevelopmentBatchSelectsAndExitsZero() {
    val (ids, hash) = developmentTasks()
    // A0's candidate passes nothing and A's everything; the reference is the same under both.
    writeBatch(out, listOf("A0", "A"), ids, 1, hash) { contract, model, _ ->
      if (model == ModelRole.reference) 1 else if (contract == "A") 2 else 0
    }
    val file = temp.resolve("SELECTION.md")

    val select = run("select", "--batch", out.toString(), "--out", file.toString())

    assertEquals(0, select.code, select.stderr)
    assertContains(select.stdout, "selected: A")
    val doc = file.readText()
    assertContains(doc, "corpus development-v2")
    assertTrue(doc.trimEnd().endsWith("selected: A"), doc)
  }

  @Test
  fun selectOnAnIncompleteDevelopmentBatchSelectsNothingAndExitsThree() {
    val (ids, hash) = developmentTasks()
    val plan = CampaignPlan.build(ids, 1, 1, ALL_CELLS, listOf("A0", "A"))
    val unfinished = plan.last()
    writeCampaign(out, plan, hash, ArmsReport.DEVELOPMENT_CORPUS) { entry ->
      if (entry == unfinished) Planned.Unfinished else Planned.Done(recordFor(entry))
    }
    val file = temp.resolve("SELECTION.md")

    val select = run("select", "--batch", out.toString(), "--out", file.toString())

    assertEquals(3, select.code, select.stderr)
    assertContains(select.stderr, "no selection: batch ")
    val doc = file.readText()
    assertContains(doc, "No selection: partial data is never selected from (spec §3.3).")
    assertFalse(doc.contains("selected: A"), doc)
  }
}
