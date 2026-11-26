package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelProbe
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.copyTo
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * The exploratory mode of M4.4 §4: a labelled, unfrozen replay of `evaluation/corpus-v1` over a
 * fixed plan under a replay version, on a tree clean except its own `--out`.
 *
 * The run-side cases run `campaign --exploratory` against a temporary repository holding one
 * corpus-v1 task, its `INGREDIENTS.md` and a `FREEZE.json` that does not decode; they go when the
 * run path does (Task 19). The report-side cases build their directory through [writeCampaign] with
 * an exploratory manifest and stay, so a committed replay directory keeps its report.
 */
class ExploratoryModeTest {
  @TempDir lateinit var temp: Path

  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")

  private val taskFile = "01-quick-trio-for-two.json"

  private val notAFreeze = "{ this is not a freeze record"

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

  /** A committed repository whose `evaluation/<corpus>` holds one corpus-v1 task. */
  private fun repo(corpus: String = "evaluation/corpus-v1", name: String = "repo"): Path {
    val repo = temp.resolve(name)
    val dir = Files.createDirectories(repo.resolve(corpus))
    corpusDir.resolve(taskFile).copyTo(dir.resolve(taskFile))
    corpusDir.resolve("INGREDIENTS.md").copyTo(dir.resolve("INGREDIENTS.md"))
    dir.resolve("FREEZE.json").writeText(notAFreeze)
    git(repo, "init", "-q")
    git(repo, "add", "-A")
    git(repo, "commit", "-q", "-m", "corpus")
    return repo
  }

  /** Inside the repository and untracked, as a replay directory is until it is committed. */
  private fun outOf(repo: Path): Path = repo.resolve("evaluation/reports/replay")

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

  private val ceiling: String =
    Instant.now().plus(Duration.ofHours(48)).truncatedTo(ChronoUnit.SECONDS).toString()

  /**
   * Task 18's command, every fixed value stated (`--seed-base 1`, `--cells all`, `--partition all`
   * restate the defaults). [overrides] replaces an option's value, or drops it when null; [extra]
   * is appended.
   */
  private fun replayArgs(
    repo: Path,
    overrides: Map<String, String?> = emptyMap(),
    extra: List<String> = emptyList(),
  ): Array<String> {
    val options =
      linkedMapOf<String, String?>(
        "--corpus" to repo.resolve("evaluation/corpus-v1").toString(),
        "--contracts" to "A0,A",
        "--repeats" to "3",
        "--seed-base" to "1",
        "--cells" to "all",
        "--partition" to "all",
        "--evaluation-version" to "replay-1",
        "--budgets" to REPLAY_BUDGETS,
        "--deadline" to ceiling,
        "--candidate" to "/models/candidate.gguf",
        "--reference" to "/models/reference.gguf",
        "--out" to outOf(repo).toString(),
      )
    options.putAll(overrides)
    return (listOf("--exploratory") +
        options.entries.flatMap { (flag, value) ->
          if (value == null) emptyList() else listOf(flag, value)
        } +
        extra)
      .toTypedArray()
  }

  private fun fakes(): Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> =
    ModelRole.entries
      .flatMap { role -> LlamaMode.entries.map { role to it } }
      .associateWith { (role, mode) ->
        ModelUnderTest(
          name = role.name,
          adapterFactory = { _, _ ->
            ScriptedModelAdapter(listOf(ScriptedModelAdapter.text("Ok.")))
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

  // ---- the run path (removed with `--exploratory` in Task 19)

  @Test
  fun theLabelIsWrittenVerbatimToTheManifest() {
    val repo = repo()
    val out = outOf(repo)

    val run = cli(*replayArgs(repo), models = fakes())

    assertEquals(0, run.code, run.stderr)
    val manifest = CampaignStore(out).manifest()
    assertEquals(CampaignMode.exploratory, manifest.mode)
    assertEquals(EXPLORATORY_LABEL, manifest.label)
    assertEquals("replay-1", manifest.evaluationVersion)
    assertNull(manifest.frozenCommit, "an exploratory replay runs at no freeze")
    assertEquals(git(repo, "rev-parse", "HEAD").trim(), manifest.headCommit)
    assertEquals(Instant.parse(ceiling).toEpochMilli(), manifest.deadlineEpochMillis)
    assertEquals(listOf("A0", "A"), manifest.contracts?.map { it.id })
    // One task × 3 repeats × 2 contracts × 2 models × 4 cells.
    assertEquals(48, CampaignStore(out).attempts().size)
    assertTrue(CampaignStore(out).progress().complete == true)

    // A resume into the same untracked --out, without --deadline: the tree is clean except the
    // campaign's own output, and the stored ceiling applies.
    val resumed = cli(*replayArgs(repo, mapOf("--deadline" to null)), models = fakes())
    assertEquals(0, resumed.code, resumed.stderr)
    assertEquals(48, CampaignStore(out).attempts().size)
  }

  @Test
  fun anEvalVersionLabelIsRefused() {
    val repo = repo()
    // null: the default version, eval-1.
    for (version in listOf("eval-3", null)) {
      val run = cli(*replayArgs(repo, mapOf("--evaluation-version" to version)), models = fakes())

      assertEquals(2, run.code, "$version")
      assertContains(run.stderr, "--exploratory refuses --evaluation-version eval-")
      assertFalse(outOf(repo).exists(), "$version")
    }
  }

  @Test
  fun aDirtyTreeIsRefused() {
    val repo = repo()
    repo.resolve("notes.txt").writeText("uncommitted")

    val untracked = cli(*replayArgs(repo), models = fakes())

    assertEquals(2, untracked.code)
    assertContains(untracked.stderr, "not clean outside the campaign directory")
    assertContains(untracked.stderr, "- notes.txt")
    assertFalse(outOf(repo).exists())

    // The freeze record is never read, but it is a tracked file like any other.
    Files.delete(repo.resolve("notes.txt"))
    repo.resolve("evaluation/corpus-v1/FREEZE.json").writeText("edited")
    val modified = cli(*replayArgs(repo), models = fakes())
    assertEquals(2, modified.code)
    assertContains(modified.stderr, "- evaluation/corpus-v1/FREEZE.json")
    assertFalse(outOf(repo).exists())

    // An --out that holds a tracked file would hide it from the cleanliness check.
    git(repo, "checkout", "-q", "--", ".")
    val tracked =
      cli(
        *replayArgs(repo, mapOf("--out" to repo.resolve("evaluation").toString())),
        models = fakes(),
      )
    assertEquals(2, tracked.code)
    assertContains(tracked.stderr, "out directory overlaps tracked files")
    assertFalse(repo.resolve("evaluation/campaign.json").exists())
  }

  @Test
  fun exploratoryModeRequiresTheFiveFieldBudgets() {
    val repo = repo()

    val none = cli(*replayArgs(repo, mapOf("--budgets" to null)), models = fakes())

    assertEquals(2, none.code)
    assertContains(none.stderr, "--exploratory needs --budgets $REPLAY_BUDGETS")
    assertFalse(outOf(repo).exists())

    val three =
      cli(
        *replayArgs(
          repo,
          mapOf("--budgets" to "maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000"),
        ),
        models = fakes(),
      )
    assertEquals(2, three.code)
    assertContains(three.stderr, "--budgets needs $BUDGETS_FORMAT")
    assertFalse(outOf(repo).exists())
  }

  /** R-353: every option that narrows or changes the §4 plan is refused, naming the option. */
  @Test
  fun exploratoryCoverageIsFixed() {
    val repo = repo()
    val cases =
      listOf(
        "--repeats" to replayArgs(repo, mapOf("--repeats" to "1")),
        "--seed-base" to replayArgs(repo, mapOf("--seed-base" to "2")),
        "--only" to replayArgs(repo, extra = listOf("--only", "01-quick-trio-for-two")),
        "--partition" to replayArgs(repo, mapOf("--partition" to "held-out")),
        "--cells" to replayArgs(repo, mapOf("--cells" to "all/constrained")),
        "--contracts" to replayArgs(repo, mapOf("--contracts" to "A0")),
        "--contracts" to replayArgs(repo, mapOf("--contracts" to "A,A0")),
        "--contracts" to replayArgs(repo, mapOf("--contracts" to "A0,A,B")),
        "--contracts" to replayArgs(repo, mapOf("--contracts" to null)),
        "--budgets" to
          replayArgs(
            repo,
            mapOf("--budgets" to REPLAY_BUDGETS.replace("maxTurns=13", "maxTurns=12")),
          ),
        "--deadline" to replayArgs(repo, mapOf("--deadline" to null)),
      )
    for ((option, argv) in cases) {
      val run = cli(*argv, models = fakes())

      assertEquals(2, run.code, "$option: ${argv.toList()}")
      assertContains(run.stderr, "$option ", message = argv.toList().toString())
      assertContains(run.stderr, "--exploratory", message = argv.toList().toString())
      assertFalse(outOf(repo).exists(), option)
    }

    // The fixed values stated are accepted, and every other arm pairs with A0.
    for (arm in listOf("A", "B", "C", "A+B")) {
      val dry =
        cli(*replayArgs(repo, mapOf("--contracts" to "A0,$arm"), extra = listOf("--dry-run")))
      assertEquals(0, dry.code, dry.stderr)
      assertEquals(48, dry.stdout.lines().count { it.startsWith("plan ") }, arm)
      assertFalse(outOf(repo).exists(), "a dry run writes nothing")
    }
  }

  @Test
  fun exploratoryModeNeverReadsOrWritesFreezeJson() {
    val repo = repo()
    val freeze = repo.resolve("evaluation/corpus-v1/FREEZE.json")
    val before = freeze.readBytes()

    val run = cli(*replayArgs(repo), models = fakes())

    assertEquals(0, run.code, run.stderr)
    assertContentEquals(before, freeze.readBytes())
    assertEquals(notAFreeze, freeze.readText())
    assertEquals(0, cli("report", "--out", outOf(repo).toString(), repository = repo).code)
    assertContentEquals(before, freeze.readBytes())
  }

  @Test
  fun exploratoryIsRefusedForAnotherCorpus() {
    for ((index, corpus) in listOf("evaluation/corpus-v2", "copy/corpus-v1").withIndex()) {
      val repo = repo(corpus, name = "repo-$index")

      val run =
        cli(
          *replayArgs(repo, mapOf("--corpus" to repo.resolve(corpus).toString())),
          models = fakes(),
        )

      assertEquals(2, run.code, corpus)
      assertContains(run.stderr, "--exploratory runs --corpus evaluation/corpus-v1 alone")
      assertFalse(outOf(repo).exists(), corpus)
    }
  }

  // ---- the report side (stays after Task 19)

  private val reportRoot
    get() = temp.resolve("replay")

  private val tasks = mapOf("a" to scenario("a"), "b" to scenario("b"))

  /** Two tasks, A0 and A, one repeat: 32 entries. */
  private val replayPlan = CampaignPlan.build(listOf("a", "b"), 1, 1, ALL_CELLS, listOf("A0", "A"))

  private fun replayManifest(mode: CampaignMode? = CampaignMode.exploratory) =
    syntheticManifest(replayPlan)
      .copy(
        evaluationVersion = "replay-1",
        mode = mode,
        label = if (mode == CampaignMode.exploratory) EXPLORATORY_LABEL else null,
      )

  /**
   * Of task `b`'s candidate constrained entries, A0's two are infrastructure failures, A's
   * all/constrained never started and its state_dependent/constrained is unfinished: 28 of 32
   * resolved. Every other entry passed.
   */
  private fun incompleteOutcome(entry: PlanEntry): Planned {
    val constrained = entry.cell.grammar == LlamaMode.CONSTRAINED
    if (entry.taskId != "b" || entry.model != ModelRole.candidate || !constrained) {
      return Planned.Done(recordFor(entry, AttemptStatus.PASSED))
    }
    return when {
      entry.contractId == "A0" ->
        Planned.Done(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
      entry.cell.tools == Tools.all -> Planned.NeverStarted
      else -> Planned.Unfinished
    }
  }

  private fun reports(store: CampaignStore): Pair<String, String> {
    val obs = CampaignStats.observations(store, tasks)
    val manifest = store.manifest()
    return CampaignReport.summaryMarkdown(manifest, store.attempts(), obs, store.progress()) to
      ArmsReport.markdown(manifest, store.attempts(), obs, store.progress())
  }

  /** The body rows of every table whose header row starts with [header], in order. */
  private fun rowsOf(markdown: String, header: String): List<String> {
    val rows = mutableListOf<String>()
    var inside = false
    for (line in markdown.lines()) {
      when {
        line.startsWith(header) -> inside = true
        inside && line.startsWith("|---") -> Unit
        inside && line.startsWith("| ") -> rows += line
        else -> inside = false
      }
    }
    return rows
  }

  private val rateTables =
    listOf(
      "| scope | completion rate |",
      "| model | grammar | comparison |",
      "| model | tools | comparison |",
      "| cell | comparison |",
      "| model | complete blocks |",
    )

  private val armTables =
    listOf("| arm | model | cell | completion |", "| arm | model | cell | pairs |")

  private val mechanismTable = "| arm | model | executed | resolved/planned | first search"

  @Test
  fun theLabelIsTheFirstHeadingOfSummaryAndArms() {
    assertEquals(
      "Exploratory diagnostic replay on previously exposed corpus-v1; not held-out evidence; " +
        "not an eval-1 reproduction.",
      EXPLORATORY_LABEL,
    )
    val store =
      writeCampaign(reportRoot, replayPlan, manifest = replayManifest()) {
        Planned.Done(recordFor(it, AttemptStatus.PASSED))
      }
    assertTrue(store.progress().complete == true)

    val (summary, arms) = reports(store)

    for ((file, text) in listOf("SUMMARY.md" to summary, "ARMS.md" to arms)) {
      val lines = text.lines()
      assertEquals("# $EXPLORATORY_LABEL", lines.first(), file)
      assertEquals(
        "Its A0 contract is eval-1's. It differs from eval-1 in the selected arm and in the " +
          "harness instrumentation and the reporting: the adapter failure code, the five " +
          "recorded budgets, the three identities, the stop record, the infrastructure-failure " +
          "policy, selected-plan exclusion grading and `ARMS.md`.",
        lines.drop(1).first { it.isNotBlank() },
        file,
      )
      assertFalse("Incomplete:" in text, "a complete replay is not labelled incomplete: $file")
      assertFalse("(incomplete)" in text, file)
    }
    assertContains(summary, "- frozen commit: none (exploratory replay)")
  }

  @Test
  fun anIncompleteReplayIsLabelledIncompleteWithItsResolvedFraction() {
    val store =
      writeCampaign(
        reportRoot,
        replayPlan,
        manifest = replayManifest(),
        outcome = ::incompleteOutcome,
      )
    assertEquals(false, store.progress().complete)

    val (summary, arms) = reports(store)

    val incomplete =
      "Incomplete: 28 / 32 entries resolved; unresolved: infrastructure_failure 2, interrupted 1, " +
        "unrun 1; no comparative rate for the full corpus is claimed."
    for ((file, text) in listOf("SUMMARY.md" to summary, "ARMS.md" to arms)) {
      val lines = text.lines()
      assertEquals("# $EXPLORATORY_LABEL", lines[0], file)
      assertEquals(incomplete, lines.drop(1).first { it.isNotBlank() }, file)
    }
    // Every rate, delta and interaction row of both contracts' sections (R-354).
    for (header in rateTables) {
      val rows = rowsOf(summary, header)
      assertTrue(rows.size >= 4, "$header: $rows")
      for (row in rows) assertContains(row, "(incomplete)")
    }
    val completion = rowsOf(arms, armTables[0])
    val deltas = rowsOf(arms, armTables[1])
    assertEquals(2 * 8, completion.size, completion.joinToString("\n"))
    assertEquals(8, deltas.size, deltas.joinToString("\n"))
    for (row in completion + deltas) assertContains(row, "(incomplete)")
    // The four shares of each arm × model mechanism row.
    val mechanism = rowsOf(arms, mechanismTable)
    assertEquals(2 * 2, mechanism.size, mechanism.joinToString("\n"))
    for (row in mechanism) assertEquals(4, row.split("(incomplete)").size - 1, row)
  }

  @Test
  fun anOrdinaryIncompleteCampaignCarriesNoReplayLabelOrMark() {
    val store =
      writeCampaign(
        reportRoot,
        replayPlan,
        manifest = replayManifest(mode = null),
        outcome = ::incompleteOutcome,
      )

    val (summary, arms) = reports(store)

    assertEquals("# Campaign summary", summary.lines().first())
    assertEquals("# Arms", arms.lines().first())
    for (text in listOf(summary, arms)) {
      assertFalse(EXPLORATORY_LABEL in text)
      assertFalse("Incomplete:" in text)
      assertFalse("(incomplete)" in text)
    }
    assertContains(summary, "- frozen commit: none (development benchmark)")
  }
}
