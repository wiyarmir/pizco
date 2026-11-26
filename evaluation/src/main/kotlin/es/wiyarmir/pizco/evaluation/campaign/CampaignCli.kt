package es.wiyarmir.pizco.evaluation.campaign

import arrow.core.raise.catch
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.OutputTokenLimit
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.USAGE
import es.wiyarmir.pizco.evaluation.corpus.CorpusFiles
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.corpus.Ingredients
import es.wiyarmir.pizco.evaluation.live.DESKTOP_LLAMA_LABEL
import es.wiyarmir.pizco.evaluation.live.HardwareProbe
import es.wiyarmir.pizco.evaluation.live.LlamaLive
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.TaskPartition
import es.wiyarmir.pizco.evaluation.live.record
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import es.wiyarmir.pizco.model.llama.LlamaPinned
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

internal data class CampaignArgs(
  val corpus: Path,
  val out: Path,
  val candidate: Path,
  val reference: Path,
  val repeats: Int = 3,
  val seedBase: Int = 1,
  val only: Set<String> = emptySet(),
  val cells: List<Cell> = ALL_CELLS,
  val deadline: Instant? = null,
  val partition: TaskPartition = TaskPartition.ALL,
  val dryRun: Boolean = false,
  val evaluationVersion: String = "eval-1",
  val skipFreeze: Boolean = false,
  /**
   * Replaces every task's budgets for a development benchmark or an exploratory replay; never a
   * frozen corpus's.
   */
  val budgets: ScenarioBudgets? = null,
  /** The `search_recipes` contracts, a plan factor in this order (spec §2.7). */
  val contracts: List<String> = listOf(SHIPPED_SEARCH_CONTRACT),
  /** The smoke mode of M4.4 §1.10. */
  val smoke: Boolean = false,
  /** The exploratory replay of M4.4 §4. */
  val exploratory: Boolean = false,
)

internal sealed interface CampaignParseResult {
  data class Parsed(val args: CampaignArgs) : CampaignParseResult

  data class Invalid(val message: String) : CampaignParseResult
}

/** [argv] is everything after the `campaign` subcommand. */
internal fun parseCampaignArgs(argv: List<String>): CampaignParseResult {
  var corpus: String? = null
  var out: String? = null
  var candidate: String? = null
  var reference: String? = null
  var repeats = 3
  var seedBase = 1
  val only = LinkedHashSet<String>()
  var cells = ALL_CELLS
  var deadline: Instant? = null
  var partition = TaskPartition.ALL
  var dryRun = false
  var evaluationVersion = "eval-1"
  var skipFreeze = false
  var budgets: ScenarioBudgets? = null
  var contracts = listOf(SHIPPED_SEARCH_CONTRACT)
  var smoke = false
  var exploratory = false
  var i = 0
  while (i < argv.size) {
    val flag = argv[i]
    val value = argv.getOrNull(i + 1)
    fun needs(what: String): CampaignParseResult.Invalid =
      CampaignParseResult.Invalid("$flag needs $what")
    when (flag) {
      "--dry-run" -> {
        dryRun = true
        i += 1
        continue
      }
      "--skip-freeze" -> {
        skipFreeze = true
        i += 1
        continue
      }
      "--smoke" -> {
        smoke = true
        i += 1
        continue
      }
      "--exploratory" -> {
        exploratory = true
        i += 1
        continue
      }
      "--corpus" -> corpus = value ?: return needs("a directory")
      "--out" -> out = value ?: return needs("a directory")
      "--candidate" -> candidate = value ?: return needs("a .gguf file")
      "--reference" -> reference = value ?: return needs("a .gguf file")
      "--repeats" ->
        repeats = value?.toIntOrNull()?.takeIf { it >= 1 } ?: return needs("a positive number")
      "--seed-base" -> seedBase = value?.toIntOrNull() ?: return needs("a whole number")
      "--only" -> only.add(value ?: return needs("a task id"))
      "--cells" -> cells = value?.let(::parseCells) ?: return needs(CELLS_FORMAT)
      "--deadline" ->
        deadline =
          value?.let {
            try {
              Instant.parse(it)
            } catch (_: DateTimeParseException) {
              null
            }
          } ?: return needs("an ISO instant such as 2026-12-01T00:00:00Z")
      "--partition" ->
        partition =
          when (value) {
            "all" -> TaskPartition.ALL
            "development" -> TaskPartition.DEVELOPMENT
            "held-out" -> TaskPartition.HELD_OUT
            else -> return needs("all, development or held-out")
          }
      "--evaluation-version" -> evaluationVersion = value ?: return needs("a version label")
      "--budgets" -> budgets = value?.let(::parseBudgets) ?: return needs(BUDGETS_FORMAT)
      "--contracts" -> contracts = value?.let(::parseContracts) ?: return needs(CONTRACTS_FORMAT)
      else -> return CampaignParseResult.Invalid("unknown argument '$flag'")
    }
    i += 2
  }
  return CampaignParseResult.Parsed(
    CampaignArgs(
      corpus = Paths.get(corpus ?: return CampaignParseResult.Invalid("campaign needs --corpus")),
      out = Paths.get(out ?: return CampaignParseResult.Invalid("campaign needs --out")),
      candidate =
        Paths.get(candidate ?: return CampaignParseResult.Invalid("campaign needs --candidate")),
      reference =
        Paths.get(reference ?: return CampaignParseResult.Invalid("campaign needs --reference")),
      repeats = repeats,
      seedBase = seedBase,
      only = only,
      cells = cells,
      deadline = deadline,
      partition = partition,
      dryRun = dryRun,
      evaluationVersion = evaluationVersion,
      skipFreeze = skipFreeze,
      budgets = budgets,
      contracts = contracts,
      smoke = smoke,
      exploratory = exploratory,
    )
  )
}

private const val CELLS_FORMAT =
  "all or a comma list of <all|state_dependent>/<constrained|unconstrained>"

/** The one spelling of the `--budgets` format: the refusal and [USAGE] both print it. */
internal const val BUDGETS_FORMAT =
  "maxTurns=<n>,maxToolCalls=<n>,wallDeadlineMillis=<n>,maxRepairs=<n>," +
    "maxOutputTokens=<n|uncapped>"

private fun parseCells(value: String): List<Cell>? {
  if (value == "all") return ALL_CELLS
  val cells =
    value.split(",").map { item ->
      val (tools, grammar) = item.split("/").takeIf { it.size == 2 } ?: return null
      Cell(
        Tools.entries.firstOrNull { it.name == tools } ?: return null,
        LlamaMode.entries.firstOrNull { it.label == grammar } ?: return null,
      )
    }
  return cells.takeIf { it.isNotEmpty() && it.distinct().size == it.size }
}

private val CONTRACTS_FORMAT =
  "a comma list of distinct contract ids from ${SearchContracts.ALL.joinToString(", ") { it.id }}"

/** Known ids, each once, at least one. */
private fun parseContracts(value: String): List<String>? {
  val ids = value.split(",")
  val known = SearchContracts.ALL.map { it.id }.toSet()
  return ids.takeIf { it.all { id -> id in known } && it.distinct().size == it.size }
}

/** All five keys, each stated: an override never leaves a budget to a run-time default. */
private fun parseBudgets(value: String): ScenarioBudgets? {
  val fields =
    value.split(",").associate { item ->
      val (key, text) = item.split("=").takeIf { it.size == 2 } ?: return null
      key to text
    }
  if (
    fields.keys !=
      setOf("maxTurns", "maxToolCalls", "wallDeadlineMillis", "maxRepairs", "maxOutputTokens")
  ) {
    return null
  }
  fun int(key: String): Int? = fields.getValue(key).toIntOrNull()
  val outputTokens =
    if (fields.getValue("maxOutputTokens") == "uncapped") OutputTokenLimit.Uncapped
    else OutputTokenLimit.Capped(int("maxOutputTokens")?.takeIf { it > 0 } ?: return null)
  return ScenarioBudgets(
    maxTurns = int("maxTurns")?.takeIf { it > 0 } ?: return null,
    maxToolCalls = int("maxToolCalls")?.takeIf { it > 0 } ?: return null,
    wallDeadlineMillis =
      fields.getValue("wallDeadlineMillis").toLongOrNull()?.takeIf { it > 0 } ?: return null,
    // Zero is core's "no repair", which a task file may state too.
    maxRepairs = int("maxRepairs")?.takeIf { it >= 0 } ?: return null,
    maxOutputTokens = outputTokens,
  )
}

/**
 * `campaign`: the M4.3 campaign of spec §4.1 — every (task, repeat, contract, model, tools,
 * grammar), both engines resident, resumable into the same `--out`, bounded by the deadline stored
 * on the fresh start, and run only at the recorded freeze of `<corpus>/FREEZE.json`. The contracts
 * are `--contracts`, or [SHIPPED_SEARCH_CONTRACT] alone, recorded the same way either way with the
 * instructions hash and every contract's identities (M4.4 §1.3, §2.7).
 *
 * `--skip-freeze` runs the development benchmark `evaluation/tasks` or its corpus-graded copy
 * [DEVELOPMENT_COPY] without a freeze. `--exploratory` is the replay of M4.4 §4: [REPLAY_CORPUS]
 * alone, over a fixed plan ([exploratoryRefusal]) and under a replay version (never `eval-*`), on a
 * tree clean except `--out` ([FreezeCheck.cleanExceptOut]); it never reads `<corpus>/FREEZE.json`
 * and records [CampaignMode.exploratory], [EXPLORATORY_LABEL] and `headCommit`.
 *
 * `--smoke` is the smoke mode of M4.4 §1.10: [SMOKE_CORPUS] alone, unfrozen (it never reads a
 * `FREEZE.json`) and ungraded, into `<root>/run-<n>` for `n` in 1..[SMOKE_MAX_RUNS], every run
 * bounded by the [SmokeBounds] of `<root>`; before the first execution it records what each model
 * is shown ([SmokePrompts]).
 *
 * Exit 0 when every plan entry has a final record, 3 when the run stopped at its deadline (or, for
 * a smoke, at its bound), 2 for every usage error and refusal. [models] builds the four models
 * keyed by (role, grammar); the default opens each GGUF once through [LlamaLive.openBoth].
 * `--dry-run` never calls it. [repository] is where `report` and `packets` read
 * `evaluation/<corpusVersion>`; null is the repository the command runs in.
 */
internal fun runCampaign(
  argv: List<String>,
  @Suppress("UNUSED_PARAMETER") env: Map<String, String>,
  models: (CampaignArgs) -> Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> = LlamaModels(),
  repository: Path? = null,
): Int {
  when (argv.firstOrNull()) {
    "report" -> return runReport(argv.drop(1), packetsOnly = false, repository)
    "packets" -> return runReport(argv.drop(1), packetsOnly = true, repository)
    "select" -> return runSelect(argv.drop(1))
  }
  val args =
    when (val parsed = parseCampaignArgs(argv)) {
      is CampaignParseResult.Invalid -> return usage(parsed.message)
      is CampaignParseResult.Parsed -> parsed.args
    }
  if (!Files.isDirectory(args.corpus)) return usage("not a directory: ${args.corpus}")

  // The development benchmark and its corpus-graded copy are the directories that may run without
  // a freeze: they are the tuning and selection sets, run before anything is frozen.
  val repoRoot = topLevel(args.corpus)
  fun isCorpus(relative: String): Boolean =
    repoRoot != null &&
      repoRoot.resolve(relative).let { it.exists() && it.toRealPath() == args.corpus.toRealPath() }
  val benchmark = isCorpus("evaluation/tasks")
  val development = benchmark || isCorpus(DEVELOPMENT_COPY)
  val smokeRefused = if (args.smoke) smokeRefusal(args, repoRoot) else null
  if (smokeRefused != null) return refuse(smokeRefused)
  val exploratoryRefused = if (args.exploratory) exploratoryRefusal(args, ::isCorpus) else null
  if (exploratoryRefused != null) return refuse(exploratoryRefused)
  if (args.skipFreeze && !development) {
    return refuse(
      "--skip-freeze is accepted only with --corpus evaluation/tasks or $DEVELOPMENT_COPY"
    )
  }
  if (args.budgets != null && !args.skipFreeze && !args.exploratory) {
    return refuse(
      "--budgets is accepted only together with --skip-freeze or --exploratory: a corpus runs " +
        "the budgets frozen in its task files"
    )
  }
  // An exploratory replay never reads the freeze record (M4.4 §4).
  val frozen = !args.skipFreeze && !args.smoke && !args.exploratory
  val freezeFile = args.corpus.resolve("FREEZE.json")
  if (frozen && !Files.isRegularFile(freezeFile)) {
    return refuse("the corpus needs its recorded freeze beside its tasks: no $freezeFile")
  }

  val loaded =
    catch({
      if (benchmark) ScenarioFiles.loadAll(args.corpus)
      else CorpusFiles.loadAll(args.corpus, graded = !args.smoke)
    }) { e ->
      return refuse("cannot read tasks in ${args.corpus}: ${e.message}")
    }
  val partitioned =
    when (args.partition) {
      TaskPartition.ALL -> loaded
      TaskPartition.DEVELOPMENT -> loaded.filterNot { it.heldOut }
      TaskPartition.HELD_OUT -> loaded.filter { it.heldOut }
    }
  val selected = if (args.only.isEmpty()) partitioned else partitioned.filter { it.id in args.only }
  val unknown = args.only - selected.map { it.id }.toSet()
  if (unknown.isNotEmpty()) return refuse("no such task: ${unknown.joinToString(", ")}")
  if (selected.isEmpty())
    return refuse("no tasks in ${args.corpus} under --partition ${args.partition}")
  // A smoke grades nothing, so it resolves no ingredient name.
  val ingredients =
    if (args.smoke) IngredientMap(emptyMap(), emptyMap())
    else {
      val ingredientsPath = ingredientsFile(args.corpus, repoRoot, development)
      if (!ingredientsPath.exists()) {
        return refuse("the corpus needs its ingredient map: no $ingredientsPath")
      }
      catch({ Ingredients.load(ingredientsPath.readText()) }) { e ->
        return refuse("unreadable $ingredientsPath: ${e.message}")
      }
    }
  val tasks =
    args.budgets?.let { override -> selected.map { it.copy(budgets = override) } } ?: selected
  val budgets = tasks.map { it.budgets ?: ScenarioBudgets() }.distinct()
  if (budgets.size != 1)
    return refuse("a campaign runs one budget set, but the tasks declare $budgets")

  val freeze =
    if (args.exploratory) {
      val root = repoRoot ?: return refuse("${args.corpus} is not inside a git repository")
      when (val result = FreezeCheck.cleanExceptOut(root, realish(args.out))) {
        is FreezeCheck.Result.Refused ->
          return refuse(
            (listOf("exploratory replay refused: ${result.reason}") + result.files.map { "- $it" })
              .joinToString("\n")
          )
        is FreezeCheck.Result.Ok -> result
      }
    } else if (!frozen) null
    else {
      val root = repoRoot ?: return refuse("${args.corpus} is not inside a git repository")
      val recorded =
        catch({ FreezeCheck.read(freezeFile) }) { e ->
          return refuse("unreadable $freezeFile: ${e.message}")
        }
      if (recorded.evaluationVersion != args.evaluationVersion) {
        return refuse(
          "$freezeFile records ${recorded.evaluationVersion}, not ${args.evaluationVersion}"
        )
      }
      when (val result = FreezeCheck.verify(root, freezeFile.toRealPath(), realish(args.out))) {
        is FreezeCheck.Result.Refused ->
          return refuse(
            (listOf("freeze refused: ${result.reason}") + result.files.map { "- $it" })
              .joinToString("\n")
          )
        is FreezeCheck.Result.Ok -> result
      }
    }

  val store = CampaignStore(args.out)
  val resuming = args.out.resolve("campaign.json").exists()
  if (resuming && args.deadline != null) {
    return refuse(
      "--deadline is accepted only on a fresh start: ${args.out} already holds campaign.json, " +
        "whose stored deadline applies"
    )
  }
  val plan =
    CampaignPlan.build(tasks.map { it.id }, args.repeats, args.seedBase, args.cells, args.contracts)

  if (args.dryRun) {
    println(
      "dry run: ${plan.size} attempts into ${args.out} " +
        "(${if (resuming) "resume" else "fresh start"}; " +
        "freeze ${freeze?.frozenCommit ?: "skipped"}; deadline ${args.deadline ?: "stored or none"})"
    )
    for (entry in plan) {
      println(
        "plan ${entry.ordinal} ${entry.taskId} r${entry.repeat} ${entry.fileStem()} ${entry.seed}"
      )
    }
    return 0
  }

  val headCommit =
    freeze?.head
      ?: catch({ runGit(listOf("-C", repoRoot.toString(), "rev-parse", "HEAD")).trim() }) { e ->
        return refuse("cannot read HEAD: ${e.message}")
      }
  return try {
    val loadedModels =
      catch({ models(args) }) { e ->
        return refuse("models not loaded: ${e.message}")
      }
    val renderers = loadedModels.mapValues { (_, model) -> model.promptRenderer }
    if (args.smoke && renderers.values.any { it == null }) {
      return refuse(
        "smoke mode needs every model's prompt renderer: it checks the rendered prompts"
      )
    }
    runBlocking {
      val manifestGrammar = args.cells.first().grammar
      suspend fun recordOf(role: ModelRole): ModelRecord =
        checkNotNull(loadedModels[role to manifestGrammar]) { "no model for $role" }
          .infoProbe()
          .record
      val budget = budgets.single()
      val manifest =
        CampaignManifest(
          evaluationVersion = args.evaluationVersion,
          corpusVersion = args.corpus.toRealPath().name,
          corpusHash = corpusHash(selected),
          frozenCommit = freeze?.frozenCommit,
          headCommit = headCommit,
          createdAt = System.currentTimeMillis(),
          deadlineEpochMillis = args.deadline?.toEpochMilli(),
          repeats = args.repeats,
          seedBase = args.seedBase,
          cells = args.cells.map { "${it.tools.name}/${it.grammar.label}" },
          candidate = recordOf(ModelRole.candidate),
          reference = recordOf(ModelRole.reference),
          engineBuild = LlamaPinned.ENGINE_BUILD,
          budgets = budget.record(),
          plan = plan,
          instructionsHash = ContractIdentities.instructionsHash(),
          contracts =
            args.contracts.map { ContractIdentities.of(checkNotNull(SearchContracts.byId(it))) },
          mode =
            when {
              args.smoke -> CampaignMode.smoke
              args.exploratory -> CampaignMode.exploratory
              else -> null
            },
          label = if (args.exploratory) EXPLORATORY_LABEL else null,
        )
      if (resuming) {
        val stored = io { store.manifest() }
        try {
          io { store.verifySame(manifest.copy(deadlineEpochMillis = stored.deadlineEpochMillis)) }
        } catch (e: IllegalArgumentException) {
          return@runBlocking refuse(e.message ?: "resume refused")
        }
      } else {
        io { store.create(manifest) }
      }
      if (args.smoke) {
        // Before the first execution: what each model is shown under each contract (§1.10).
        io {
          SmokePrompts.record(
            args.out,
            args.contracts.map { checkNotNull(SearchContracts.byId(it)) },
            tasks.first().conversation.first().user,
            renderers.mapValues { (_, renderer) -> checkNotNull(renderer) },
          )
        }
      }

      val progress =
        CampaignRunner(
            store = store,
            tasks = tasks.associateBy { it.id },
            models = loadedModels,
            executor =
              AttemptExecutor(
                clock = TimeSource.Monotonic,
                epochClock = EpochClock { System.currentTimeMillis() },
                hardware = HardwareProbe.current(),
                ingredients = ingredients,
                onEvent = {},
                temperature = LlamaLive.temperature(),
                evidenceLabel = DESKTOP_LLAMA_LABEL,
                grade = !args.smoke,
              ),
            now = System::currentTimeMillis,
            startGuard =
              if (!args.smoke) ({ null })
              else
                SmokeBounds(
                  args.out.toAbsolutePath().normalize().parent,
                  System::currentTimeMillis,
                )::beforeExecution,
          )
          .run()
      println(
        "campaign ${args.out}: ${progress.completed.values.sum()} completed, " +
          "${progress.interrupted.values.sum()} interrupted, ${progress.unrun.values.sum()} unrun"
      )
      val code = campaignExitCode(progress)
      if (code == 3 && args.smoke) {
        println(
          "smoke stopped: ${progress.stops?.lastOrNull()?.reason}; no further smoke execution " +
            "starts; campaign report writes CHECKS.md"
        )
      } else if (code == 3) println("stopped at the deadline; re-run the same command to report")
      code
    }
  } catch (e: Exception) {
    refuse("campaign stopped: ${e.message ?: e::class.simpleName}")
  } finally {
    (models as? LlamaModels)?.let { runBlocking { it.close() } }
  }
}

/** The corpus-graded copy of the development benchmark (M4.4 §1.9), runnable without a freeze. */
internal const val DEVELOPMENT_COPY = "evaluation/${ArmsReport.DEVELOPMENT_CORPUS}"

/** The one corpus an exploratory replay runs (M4.4 §4). */
internal const val REPLAY_CORPUS = "evaluation/corpus-v1"

/** The §1.2 budgets an exploratory replay states, and the only ones it accepts (R-353). */
internal const val REPLAY_BUDGETS =
  "maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000,maxRepairs=1,maxOutputTokens=uncapped"

/** The arms a replay pairs with A0: every contract but the control. */
private val REPLAY_ARMS = SearchContracts.ALL.map { it.id } - SHIPPED_SEARCH_CONTRACT

/**
 * Why `campaign --exploratory` refuses [args], or null (M4.4 §4, R-353): it replays [REPLAY_CORPUS]
 * alone ([isCorpus] compares a repository-relative directory with `--corpus`), under a replay
 * version, never an `eval-*` one, and its plan is fixed: every task, the four cells, three repeats
 * from seed base 1, `A0` and one arm in that order, the [REPLAY_BUDGETS] stated on the command line
 * (the corpus task files are not edited), and a `--deadline` on the fresh start, where the ceiling
 * is stored. An option is refused when its value narrows or changes that plan; one stating the
 * fixed value (`--repeats 3`, `--cells all`) changes nothing and is accepted.
 */
private fun exploratoryRefusal(args: CampaignArgs, isCorpus: (String) -> Boolean): String? {
  val fixed = "the replay plan is fixed"
  return when {
    !isCorpus(REPLAY_CORPUS) ->
      "--exploratory runs --corpus $REPLAY_CORPUS alone, not ${args.corpus}"
    args.budgets == null ->
      "--exploratory needs --budgets $REPLAY_BUDGETS: the corpus task files are not edited"
    args.evaluationVersion.startsWith("eval-") ->
      "--exploratory refuses --evaluation-version ${args.evaluationVersion}: a replay carries " +
        "a replay label, never an eval-* version"
    args.repeats != 3 -> "--repeats ${args.repeats} is refused with --exploratory: $fixed at 3"
    args.seedBase != 1 -> "--seed-base ${args.seedBase} is refused with --exploratory: $fixed at 1"
    args.only.isNotEmpty() -> "--only is refused with --exploratory: $fixed at every task"
    args.partition != TaskPartition.ALL ->
      "--partition is refused with --exploratory: $fixed at every task"
    args.cells != ALL_CELLS -> "--cells is refused with --exploratory: $fixed at the four cells"
    args.contracts.size != 2 ||
      args.contracts[0] != SHIPPED_SEARCH_CONTRACT ||
      args.contracts[1] !in REPLAY_ARMS ->
      "--contracts ${args.contracts.joinToString(",")} is refused with --exploratory: $fixed at " +
        "$SHIPPED_SEARCH_CONTRACT,<arm> for one arm of ${REPLAY_ARMS.joinToString(", ")}"
    args.budgets != parseBudgets(REPLAY_BUDGETS) ->
      "--budgets is refused with --exploratory unless it states $REPLAY_BUDGETS: $fixed at the " +
        "§1.2 budgets"
    args.deadline == null && !args.out.resolve("campaign.json").exists() ->
      "--exploratory needs --deadline on a fresh start: the replay's ceiling is stored then"
    else -> null
  }
}

/**
 * Why `campaign --smoke` refuses [args], or null (M4.4 §1.10): it runs [SMOKE_CORPUS] alone, into
 * `<root>/run-1` to `run-3`, under the deadline every smoke run shares instead of its own, and its
 * coverage is fixed (R-352): every task, both models, the four cells and the five contracts in spec
 * order, at one repeat from seed base 1. An option is refused when its value narrows or changes
 * that plan; one stating the fixed value (`--cells all`) changes nothing and is accepted.
 */
private fun smokeRefusal(args: CampaignArgs, repoRoot: Path?): String? {
  val smokeSet = repoRoot?.resolve(SMOKE_CORPUS)
  if (smokeSet == null || !smokeSet.exists() || smokeSet.toRealPath() != args.corpus.toRealPath()) {
    return "--smoke runs --corpus $SMOKE_CORPUS alone, not ${args.corpus}"
  }
  if (args.out.toAbsolutePath().normalize().name !in SMOKE_RUNS) {
    return "--smoke writes into <root>/run-1, run-2 or run-3, not ${args.out}"
  }
  if (args.deadline != null) {
    return "--deadline is refused with --smoke: every smoke run shares the deadline in " +
      "<root>/${SmokeBounds.FILE}"
  }
  val fixed = "the smoke coverage is fixed"
  return when {
    args.repeats != 1 -> "--repeats ${args.repeats} is refused with --smoke: $fixed at one repeat"
    args.only.isNotEmpty() -> "--only is refused with --smoke: $fixed at every task"
    args.partition != TaskPartition.ALL ->
      "--partition is refused with --smoke: $fixed at every task"
    args.cells != ALL_CELLS -> "--cells is refused with --smoke: $fixed at the four cells"
    args.contracts != SearchContracts.ALL.map { it.id } ->
      "--contracts ${args.contracts.joinToString(",")} is refused with --smoke: $fixed at " +
        SearchContracts.ALL.joinToString(",") { it.id }
    args.seedBase != 1 -> "--seed-base ${args.seedBase} is refused with --smoke: $fixed at 1"
    else -> null
  }
}

/**
 * `campaign report --out <dir> [--estimate tasks=<n>,repeats=<n>[,contract=<id>]]` and `campaign
 * packets --out <dir>`, from the attempt files alone (spec §4.4, §7). `report` writes `SUMMARY.md`,
 * `ARMS.md` when [writesArmsMd], the packets, the "Estimate" section when asked (over one
 * contract's timings: `contract=` names one of the campaign's, and is required when it has
 * several), and `SECONDARY.md` once `<dir>/adjudication/` exists; `packets` rewrites only the
 * packets. The tasks are read from `evaluation/<corpusVersion>` of [repository] (null: the
 * repository the command runs in) and must hash to the manifest's `corpusHash`. A smoke run's
 * report is `CHECKS.md` alone ([SmokeChecks]); `packets` and `--estimate` refuse it.
 *
 * Exit 0 on success, 2 for a usage error, a missing or invalid `--out`, or any refusal.
 */
private fun runReport(argv: List<String>, packetsOnly: Boolean, repository: Path?): Int {
  val command = if (packetsOnly) "campaign packets" else "campaign report"
  var out: Path? = null
  var estimate: EstimateRequest? = null
  var i = 0
  while (i < argv.size) {
    val flag = argv[i]
    val value = argv.getOrNull(i + 1)
    when {
      flag == "--out" -> out = Paths.get(value ?: return usage("--out needs a directory"))
      flag == "--estimate" && !packetsOnly ->
        estimate = value?.let(::parseEstimate) ?: return usage("--estimate needs $ESTIMATE_FORMAT")
      else -> return usage("unknown argument '$flag'")
    }
    i += 2
  }
  val dir = out ?: return usage("$command needs --out")
  if (!dir.resolve("campaign.json").exists()) return usage("not a campaign directory: $dir")
  return try {
    val store = CampaignStore(dir)
    val manifest = store.manifest()
    if (manifest.mode == CampaignMode.smoke) {
      // Never scored (M4.4 §1.10, R-349): no packets, SUMMARY.md, ARMS.md or estimate.
      if (packetsOnly || estimate != null) {
        return refuse("$command refused: a smoke run reports CHECKS.md alone")
      }
      // Loaded ungraded, for the corpus hash: the checks themselves read the records alone.
      campaignTasks(manifest, repository)
      val checks = dir.resolve(SmokeChecks.FILE)
      checks.writeText(SmokeChecks.markdown(manifest, store.attempts(), SmokePrompts.read(dir)))
      println("checks: $checks")
      return 0
    }
    // An estimate is over one contract's timings: refused before anything is written.
    val contracts = manifest.plan.map { it.contractId }.distinct()
    val estimateContract = estimate?.contract
    if (estimateContract != null && estimateContract !in contracts) {
      return refuse(
        "--estimate contract=$estimateContract is not one of the campaign's contracts " +
          contracts.joinToString(", ")
      )
    }
    if (estimate != null && estimateContract == null && contracts.size > 1) {
      return refuse(
        "--estimate on a campaign with several contracts (${contracts.joinToString(", ")}) " +
          "needs contract=<id>"
      )
    }
    val tasks = campaignTasks(manifest, repository)
    val attempts = store.attempts()
    val packets = Packets.write(dir, attempts, tasks, manifest.seedBase.toLong())
    println("packets: $packets in ${dir.resolve("packets")}")
    if (packetsOnly) return 0
    val obs = CampaignStats.observations(store, tasks)
    val invalidated = dir.resolve("INVALIDATION.md").exists()
    val summary =
      CampaignReport.summaryMarkdown(manifest, attempts, obs, store.progress(), invalidated)
    val estimated =
      estimate?.let { request ->
        val timed = obs.filter { request.contract == null || it.contract == request.contract }
        val wall = manifest.budgets.wallDeadlineMillis
        "\n" +
          CampaignReport.estimateMarkdown(
            CampaignStats.estimate(timed, request.tasks, request.repeats, wall),
            request.tasks,
            request.repeats,
            wall,
            request.contract,
          )
      } ?: ""
    dir.resolve("SUMMARY.md").writeText(summary + estimated)
    println("summary: ${dir.resolve("SUMMARY.md")}")
    if (writesArmsMd(manifest)) {
      val arms = ArmsReport.markdown(manifest, attempts, obs, store.progress())
      dir.resolve("ARMS.md").writeText(arms)
      println("arms: ${dir.resolve("ARMS.md")}")
    }
    val adjudication = dir.resolve("adjudication")
    if (Files.isDirectory(adjudication)) {
      val secondary =
        Adjudication.secondaryMarkdown(
          manifest,
          attempts,
          tasks,
          Packets.mapping(dir),
          Adjudication.load(adjudication),
        )
      dir.resolve("SECONDARY.md").writeText(secondary)
      println("secondary: ${dir.resolve("SECONDARY.md")}")
    }
    0
  } catch (e: Exception) {
    refuse("$command refused: ${e.message ?: e::class.simpleName}")
  }
}

/**
 * Whether `campaign report` writes `ARMS.md` (spec §3.4): for a manifest of more than one contract,
 * never for a smoke run, which reports `CHECKS.md` alone (pre-flight ruling 8; its branch in
 * `runReport` also runs before this one).
 */
internal fun writesArmsMd(manifest: CampaignManifest): Boolean =
  manifest.mode != CampaignMode.smoke && CampaignReport.contractIds(manifest).size > 1

/**
 * `campaign select --batch <dir> [--batch <dir>] --out <file>` (spec §3.3): the pre-registered rule
 * applied to the development batches, each arm judged against its own batch's A0. The selection
 * document is written to `--out` whatever the outcome.
 *
 * Exit 0 on a selection or on A0 retained, 3 when a batch is incomplete (no selection), 2 for a
 * usage error or a refusal.
 */
private fun runSelect(argv: List<String>): Int {
  val batches = mutableListOf<Path>()
  var out: Path? = null
  var i = 0
  while (i < argv.size) {
    val flag = argv[i]
    val value = argv.getOrNull(i + 1)
    when (flag) {
      "--batch" -> batches.add(Paths.get(value ?: return usage("--batch needs a directory")))
      "--out" -> out = Paths.get(value ?: return usage("--out needs a file"))
      else -> return usage("unknown argument '$flag'")
    }
    i += 2
  }
  if (batches.isEmpty()) return usage("campaign select needs --batch")
  val file = out ?: return usage("campaign select needs --out")
  for (dir in batches) {
    if (!dir.resolve("campaign.json").exists()) return usage("not a campaign directory: $dir")
  }
  return try {
    val read = batches.map { dir ->
      val store = CampaignStore(dir)
      val manifest = store.manifest()
      // Never scored (M4.4 §1.10): refused before anything is computed over it.
      if (manifest.mode == CampaignMode.smoke) {
        return refuse("campaign select refused: $dir is a smoke run, which is never scored")
      }
      SelectionBatch(
        label = displayPath(dir),
        manifest = manifest,
        attempts = store.attempts(),
        obs = CampaignStats.observations(store, campaignTasks(manifest)),
        progress = store.progress(),
        invalidated = dir.resolve("INVALIDATION.md").exists(),
      )
    }
    val selection = ArmsReport.select(read)
    file.writeText(selection.markdown)
    println("selection: $file")
    when (val outcome = selection.outcome) {
      is SelectionOutcome.Incomplete -> {
        System.err.println("no selection: ${outcome.reasons.first()}")
        3
      }
      is SelectionOutcome.Selected -> {
        println("selected: ${outcome.arm}")
        0
      }
      SelectionOutcome.RetainA0 -> {
        println("no eligible arm: A0 is retained")
        0
      }
    }
  } catch (e: Exception) {
    refuse("campaign select refused: ${e.message ?: e::class.simpleName}")
  }
}

/**
 * [dir] as the committed selection document names it: relative to the repository it is in, else
 * with the home directory written `~`, so no `$HOME` reaches a committed file.
 */
private fun displayPath(dir: Path): String {
  val absolute = realish(dir)
  val root = topLevel(Paths.get("").toAbsolutePath())
  if (root != null && absolute.startsWith(root)) return root.relativize(absolute).toString()
  val home = Paths.get(System.getProperty("user.home")).toRealPath()
  return if (absolute.startsWith(home)) "~/${home.relativize(absolute)}" else dir.toString()
}

private const val ESTIMATE_FORMAT = "tasks=<n>,repeats=<n>[,contract=<id>]"

/**
 * [contract], when given, restricts the timing observations to that contract's entries. It is
 * required on a campaign of several contracts, so an estimate never pools arms; the cell keys then
 * carry no contract, since every estimate is over exactly one.
 */
private data class EstimateRequest(val tasks: Int, val repeats: Int, val contract: String?)

private fun parseEstimate(value: String): EstimateRequest? {
  val fields =
    value.split(",").associate { item ->
      val (key, text) = item.split("=").takeIf { it.size == 2 } ?: return null
      key to text
    }
  if (
    fields.keys != setOf("tasks", "repeats") && fields.keys != setOf("tasks", "repeats", "contract")
  )
    return null
  fun count(key: String): Int? = fields.getValue(key).toIntOrNull()?.takeIf { it > 0 }
  val contract = fields["contract"]
  if (contract != null && contract.isEmpty()) return null
  return EstimateRequest(count("tasks") ?: return null, count("repeats") ?: return null, contract)
}

/**
 * The campaign's tasks, from `evaluation/<corpusVersion>` of [repository] (null: the one the
 * command runs in), refused unless they hash as recorded.
 */
private fun campaignTasks(
  manifest: CampaignManifest,
  repository: Path? = null,
): Map<String, Scenario> {
  val repo =
    repository
      ?: checkNotNull(topLevel(Paths.get("").toAbsolutePath())) {
        "the report runs inside the repository that holds evaluation/${manifest.corpusVersion}"
      }
  val corpus = repo.resolve("evaluation").resolve(manifest.corpusVersion)
  check(Files.isDirectory(corpus)) { "no corpus directory $corpus" }
  val ids = manifest.plan.map { it.taskId }.toSet()
  val selected =
    CorpusFiles.loadAll(corpus, graded = manifest.mode != CampaignMode.smoke).filter {
      it.id in ids
    }
  val missing = ids - selected.map { it.id }.toSet()
  check(missing.isEmpty()) { "$corpus lacks the campaign's tasks ${missing.sorted()}" }
  check(corpusHash(selected) == manifest.corpusHash) {
    "the corpus hash of $corpus differs from the campaign's ${manifest.corpusHash}"
  }
  return selected.associateBy { it.id }
}

/** The manifest's `corpusHash`: the decoded task set, in load order. */
internal fun corpusHash(tasks: List<Scenario>): String =
  sha256(PizcoJson.encodeToString(ListSerializer(Scenario.serializer()), tasks))

/**
 * The default model factory: each GGUF loaded once and shared by its two modes, kept so the engines
 * can be closed once the campaign is over.
 */
private class LlamaModels : (CampaignArgs) -> Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> {
  private val opened = mutableListOf<LlamaLive>()

  override fun invoke(args: CampaignArgs): Map<Pair<ModelRole, LlamaMode>, ModelUnderTest> =
    runBlocking {
      buildMap {
        for ((role, path) in
          listOf(ModelRole.candidate to args.candidate, ModelRole.reference to args.reference)) {
          require(Files.isRegularFile(path)) { "not a model file: $path" }
          val both = LlamaLive.openBoth(path, args.seedBase)
          opened += both.values
          for ((mode, live) in both) put(role to mode, live.modelUnderTest(path))
        }
      }
    }

  suspend fun close() {
    for (live in opened) live.close()
  }
}

/**
 * The `INGREDIENTS.md` grading resolves names through: the corpus's own, or, for the development
 * benchmark, the repository's `evaluation/corpus-v1/INGREDIENTS.md`. The caller refuses a missing
 * one: grading `excludesIngredients` against an empty map would resolve nothing.
 */
private fun ingredientsFile(corpus: Path, repoRoot: Path?, development: Boolean): Path {
  val own = corpus.resolve("INGREDIENTS.md")
  return if (own.exists() || !development || repoRoot == null) own
  else repoRoot.resolve("evaluation/corpus-v1/INGREDIENTS.md")
}

/** The repository holding [dir], as a real path, or null when there is none. */
private fun topLevel(dir: Path): Path? =
  try {
    Paths.get(runGit(listOf("-C", dir.toString(), "rev-parse", "--show-toplevel")).trim())
      .toRealPath()
  } catch (_: IllegalStateException) {
    null
  }

/** [path] made real through its deepest existing ancestor, so it compares with the repo root. */
private fun realish(path: Path): Path {
  val absolute = path.toAbsolutePath().normalize()
  var existing = absolute
  while (!existing.exists()) existing = existing.parent ?: return absolute
  return existing.toRealPath().resolve(existing.relativize(absolute))
}

private fun sha256(text: String): String =
  MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") {
    "%02x".format(it)
  }

private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

private fun refuse(message: String): Int {
  System.err.println(message)
  return 2
}

private fun usage(message: String): Int {
  System.err.println("$message\n$USAGE")
  return 2
}
