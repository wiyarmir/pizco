package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelProbe
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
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
 * The exploratory mode of M4.4 §4: a labelled, unfrozen replay of `evaluation/corpus-v1` under the
 * five stated budgets and a replay version, on a tree clean except its own `--out`. Each case runs
 * `campaign --exploratory` and `campaign report` against a temporary repository holding one
 * corpus-v1 task, its `INGREDIENTS.md` and a `FREEZE.json` that does not decode.
 */
class ExploratoryModeTest {
  @TempDir lateinit var temp: Path

  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")

  private val taskFile = "01-quick-trio-for-two.json"

  private val budgets =
    "maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000,maxRepairs=1,maxOutputTokens=uncapped"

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

  private fun replayArgs(
    repo: Path,
    corpus: Path = repo.resolve("evaluation/corpus-v1"),
    version: String? = "replay-1",
    budgets: String? = this.budgets,
  ): Array<String> =
    (listOf(
        "--exploratory",
        "--corpus",
        corpus.toString(),
        "--contracts",
        "A0,A",
        "--repeats",
        "1",
        "--candidate",
        "/models/candidate.gguf",
        "--reference",
        "/models/reference.gguf",
        "--out",
        outOf(repo).toString(),
      ) +
        (version?.let { listOf("--evaluation-version", it) } ?: emptyList()) +
        (budgets?.let { listOf("--budgets", it) } ?: emptyList()))
      .toTypedArray()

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

  @Test
  fun theLabelIsWrittenVerbatimToTheManifestAndReportHeadings() {
    assertEquals(
      "Exploratory diagnostic replay on previously exposed corpus-v1; not held-out evidence; " +
        "not an eval-1 reproduction.",
      EXPLORATORY_LABEL,
    )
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
    assertEquals(16, CampaignStore(out).attempts().size)
    assertTrue(CampaignStore(out).progress().complete == true)

    // A resume into the same untracked --out: the tree is clean except the campaign's own output.
    val resumed = cli(*replayArgs(repo), models = fakes())
    assertEquals(0, resumed.code, resumed.stderr)
    assertEquals(16, CampaignStore(out).attempts().size)

    val report = cli("report", "--out", out.toString(), repository = repo)

    assertEquals(0, report.code, report.stderr)
    for (file in listOf("SUMMARY.md", "ARMS.md")) {
      val lines = out.resolve(file).readText().lines()
      assertEquals("# $EXPLORATORY_LABEL", lines.first(), file)
      val text = lines.joinToString("\n")
      assertContains(text, "harness instrumentation and the reporting differ from eval-1's")
      assertFalse("Incomplete:" in text, "a complete replay is not labelled incomplete: $file")
      assertFalse("(incomplete)" in text, file)
    }
    assertContains(
      out.resolve("SUMMARY.md").readText(),
      "- frozen commit: none (exploratory replay)",
    )
  }

  @Test
  fun anEvalVersionLabelIsRefused() {
    val repo = repo()
    for (version in listOf("eval-3", null)) {
      // null: the default version, eval-1.
      val run = cli(*replayArgs(repo, version = version), models = fakes())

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
        *replayArgs(repo).let { argv ->
          argv.also { it[it.indexOf("--out") + 1] = repo.resolve("evaluation").toString() }
        },
        models = fakes(),
      )
    assertEquals(2, tracked.code)
    assertContains(tracked.stderr, "out directory overlaps tracked files")
    assertFalse(repo.resolve("evaluation/campaign.json").exists())
  }

  @Test
  fun exploratoryModeRequiresTheFiveFieldBudgets() {
    val repo = repo()

    val none = cli(*replayArgs(repo, budgets = null), models = fakes())

    assertEquals(2, none.code)
    assertContains(none.stderr, "--exploratory needs --budgets")
    assertFalse(outOf(repo).exists())

    val three =
      cli(
        *replayArgs(repo, budgets = "maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000"),
        models = fakes(),
      )
    assertEquals(2, three.code)
    assertContains(three.stderr, "--budgets needs $BUDGETS_FORMAT")
    assertFalse(outOf(repo).exists())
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
  fun anIncompleteReplayIsLabelledIncompleteWithItsResolvedFraction() {
    val repo = repo()
    val out = outOf(repo)
    // Every candidate constrained execution fails in transport: an infrastructure failure, retried
    // and still unresolved, in both contracts' two constrained cells.
    val failing = fakes { role, mode ->
      if (role == ModelRole.candidate && mode == LlamaMode.CONSTRAINED) {
        listOf(ScriptedStep.Fail(ModelFailure("transport", "connection reset")))
      } else listOf(ScriptedModelAdapter.text("Ok."))
    }

    val run = cli(*replayArgs(repo), models = failing)

    assertEquals(0, run.code, run.stderr)
    val store = CampaignStore(out)
    assertEquals(false, store.progress().complete)
    assertEquals(
      4,
      store.attempts().count { it.record.disposition == Disposition.INFRASTRUCTURE_FAILURE },
    )

    val report = cli("report", "--out", out.toString(), repository = repo)

    assertEquals(0, report.code, report.stderr)
    val incomplete =
      "Incomplete: 12 / 16 entries resolved; unresolved: infrastructure_failure 4; no " +
        "comparative rate for the full corpus is claimed."
    val summary = out.resolve("SUMMARY.md").readText()
    val arms = out.resolve("ARMS.md").readText()
    for ((file, text) in listOf("SUMMARY.md" to summary, "ARMS.md" to arms)) {
      val lines = text.lines()
      assertEquals("# $EXPLORATORY_LABEL", lines[0], file)
      assertEquals(incomplete, lines.drop(1).first { it.isNotBlank() }, file)
    }
    // Every rate, delta and interaction row of both contracts' sections.
    for (header in
      listOf(
        "| scope | completion rate |",
        "| model | grammar | comparison |",
        "| model | tools | comparison |",
        "| cell | comparison |",
        "| model | complete blocks |",
      )) {
      val rows = rowsOf(summary, header)
      assertTrue(rows.size >= 4, "$header: $rows")
      for (row in rows) assertContains(row, "(incomplete)")
    }
    val completion = rowsOf(arms, "| arm | model | cell | completion |")
    val deltas = rowsOf(arms, "| arm | model | cell | pairs |")
    assertEquals(2 * 8, completion.size, completion.joinToString("\n"))
    assertEquals(8, deltas.size, deltas.joinToString("\n"))
    for (row in completion + deltas) assertContains(row, "(incomplete)")
  }

  @Test
  fun exploratoryIsRefusedForAnotherCorpus() {
    for ((index, corpus) in listOf("evaluation/corpus-v2", "copy/corpus-v1").withIndex()) {
      val repo = repo(corpus, name = "repo-$index")

      val run = cli(*replayArgs(repo, corpus = repo.resolve(corpus)), models = fakes())

      assertEquals(2, run.code, corpus)
      assertContains(run.stderr, "--exploratory runs --corpus evaluation/corpus-v1 alone")
      assertFalse(outOf(repo).exists(), corpus)
    }
  }
}
