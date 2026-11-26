package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SearchContract
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.LlamaCodes
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject

/** The smoke window (M4.4 §1.10): no smoke execution starts this long after the first one did. */
const val SMOKE_WINDOW_MILLIS: Long = 7_200_000L

/** At most this many smoke executions, counted as started records across every smoke run. */
const val SMOKE_MAX_EXECUTIONS: Int = 600

/** The smoke plan runs at most this many times, as `run-1` to `run-3`. */
const val SMOKE_MAX_RUNS: Int = 3

/** The one corpus the smoke mode runs, relative to the repository. */
const val SMOKE_CORPUS: String = "evaluation/smoke-v1"

/** The run directory names the smoke mode accepts. */
internal val SMOKE_RUNS: List<String> = (1..SMOKE_MAX_RUNS).map { "run-$it" }

/**
 * `bounds.json`, beside the smoke run directories: written once, at the first smoke execution's
 * start, and read by every later run, so all of them share its deadline. [firstExecutionStartedAt]
 * is the guard's clock reading just before that execution began, a few milliseconds before its
 * started record's `startedAt`, so the deadline errs early.
 */
@Serializable
data class SmokeBoundsRecord(
  val firstExecutionStartedAt: Long,
  val deadlineEpochMillis: Long,
  val maxExecutions: Int,
  val maxPlanRuns: Int,
)

/**
 * The hard bounds of the smoke runs under [root], the parent of every `run-<n>` (M4.4 §1.10): no
 * execution starts once [SMOKE_MAX_EXECUTIONS] started records exist, nor at or after the shared
 * deadline, the first execution's start plus [SMOKE_WINDOW_MILLIS]. An execution already running is
 * never stopped: its own wall deadline bounds the drain. Plain synchronous file I/O, for the
 * runner's `Dispatchers.IO`.
 */
class SmokeBounds(val root: Path, val now: () -> Long) {
  val path: Path = root.resolve(FILE)

  /**
   * The reason no execution may start now, or null to let one start. The first call that lets one
   * start writes `bounds.json`, create-only.
   */
  fun beforeExecution(): StopReason? {
    if (startedRecords() >= SMOKE_MAX_EXECUTIONS) return StopReason.bound
    val at = now()
    val bounds = record() ?: create(at)
    return if (at >= bounds.deadlineEpochMillis) StopReason.deadline else null
  }

  /** The stored bounds, or null before the first smoke execution. */
  fun record(): SmokeBoundsRecord? =
    if (path.exists()) PizcoJson.decodeFromString(SmokeBoundsRecord.serializer(), path.readText())
    else null

  /**
   * Every `*.started.json` under every `run-*` directory of [root]: live, quarantined
   * (`.interrupted-<n>`) and retired (`.retry-<n>`) executions alike.
   */
  fun startedRecords(): Int {
    if (!root.isDirectory()) return 0
    val runs =
      Files.list(root).use { entries ->
        entries.filter { it.isDirectory() && it.name.startsWith("run-") }.toList()
      }
    return runs.sumOf { run ->
      Files.walk(run).use { files ->
        files.filter { it.name.endsWith(STARTED) && Files.isRegularFile(it) }.count().toInt()
      }
    }
  }

  /** Published whole or not at all, and never over an existing record. */
  private fun create(at: Long): SmokeBoundsRecord {
    val record =
      SmokeBoundsRecord(at, at + SMOKE_WINDOW_MILLIS, SMOKE_MAX_EXECUTIONS, SMOKE_MAX_RUNS)
    Files.createDirectories(root)
    val temp = Files.createTempFile(root, "bounds-", ".json.tmp")
    temp.writeText(PizcoJson.encodeToString(SmokeBoundsRecord.serializer(), record))
    try {
      Files.createLink(path, temp)
    } finally {
      Files.delete(temp)
    }
    return record
  }

  companion object {
    const val FILE = "bounds.json"
    private const val STARTED = ".started.json"
  }
}

/**
 * Whether one contract's descriptions reached one model's prompt in one grammar path: [missing]
 * names every tool or parameter description absent from it, `<contract>/<tool>[.<parameter>]`.
 */
@Serializable
data class PromptCheck(
  val contract: String,
  val model: ModelRole,
  val grammar: String,
  val missing: List<String>,
)

/**
 * The smoke mode's prompt check (M4.4 §1.10): the first request of the smoke set, rendered by each
 * model in each grammar path under each contract, written to `<out>/prompts/` with the checks.
 */
object SmokePrompts {
  private const val DIR = "prompts"
  private const val CHECKS = "checks.json"

  /** The request a first turn sends under [contract]: the system prompt, [text], its registry. */
  fun request(contract: SearchContract, text: String): ModelRequest =
    ModelRequest(
      DinnerInstructions.SYSTEM,
      listOf(Message.User(text)),
      specs(contract),
      GenerationLimits(),
    )

  /**
   * Renders [request] under every contract for every (model, grammar) of [renderers], writes each
   * prompt to `<out>/prompts/<contract>-<model>-<grammar>.txt` and the checks to `checks.json`, and
   * returns the checks, contract by contract, then by model and grammar.
   */
  fun record(
    out: Path,
    contracts: List<SearchContract>,
    text: String,
    renderers: Map<Pair<ModelRole, LlamaMode>, (ModelRequest, Boolean) -> String>,
  ): List<PromptCheck> {
    val dir = out.resolve(DIR)
    Files.createDirectories(dir)
    val checks = contracts.flatMap { contract ->
      val request = request(contract, text)
      ModelRole.entries.flatMap { role ->
        LlamaMode.entries.map { mode ->
          val render = checkNotNull(renderers[role to mode]) { "no prompt for $role/$mode" }
          val prompt = render(request, mode.constrained)
          dir.resolve("${contract.id}-${role.name}-${mode.label}.txt").writeText(prompt)
          PromptCheck(contract.id, role, mode.label, missing(contract.id, request.tools, prompt))
        }
      }
    }
    dir
      .resolve(CHECKS)
      .writeText(PizcoJson.encodeToString(ListSerializer(PromptCheck.serializer()), checks))
    return checks
  }

  /** The recorded checks of the run in [out], empty when none was recorded. */
  fun read(out: Path): List<PromptCheck> {
    val file = out.resolve(DIR).resolve(CHECKS)
    return if (file.exists())
      PizcoJson.decodeFromString(ListSerializer(PromptCheck.serializer()), file.readText())
    else emptyList()
  }

  /** Each description of [tools] absent from [prompt], compared JSON-escaped as it is sent. */
  internal fun missing(contract: String, tools: List<ToolSpec>, prompt: String): List<String> =
    tools
      .flatMap { descriptions("$contract/${it.name}", it) }
      .filterNot { (_, text) ->
        prompt.contains(PizcoJson.encodeToString(String.serializer(), text).removeSurrounding("\""))
      }
      .map { it.first }

  private fun descriptions(name: String, tool: ToolSpec): List<Pair<String, String>> = buildList {
    add(name to tool.description)
    tool.inputSchema.properties.forEach { (key, schema) -> parameter("$name.$key", schema) }
  }

  private fun MutableList<Pair<String, String>>.parameter(name: String, schema: Schema) {
    schema.description?.let { add(name to it) }
    when (schema) {
      is Schema.Nullable -> parameter(name, schema.inner)
      is Schema.Arr -> parameter("$name[]", schema.items)
      is Schema.Obj -> schema.properties.forEach { (key, inner) -> parameter("$name.$key", inner) }
      else -> Unit
    }
  }

  /** The registry an attempt under [contract] builds, over a throwaway service. */
  private fun specs(contract: SearchContract): List<ToolSpec> {
    val registry =
      DinnerTools.registry(
        DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository()),
        EpochClock { 0L },
        contract = contract,
      )
    return registry.specs(registry.names)
  }
}

/**
 * `CHECKS.md`, the whole report of a smoke run (M4.4 §1.10): the five integration checks, each
 * `verified` or `not verified` with what fails it. They are harness properties, read from the
 * records alone, never model outcomes: nothing here is graded, and no completion, pass count or
 * rate is printed. The header states the plan's coverage, so a narrowed plan shows.
 *
 * "Every record decodes" is read off the live final records: an undecodable one makes `campaign
 * report` refuse (exit 2) rather than print `not verified`, and retired `.retry-<n>` records,
 * infrastructure failures by construction, are not inspected.
 */
object SmokeChecks {
  const val FILE = "CHECKS.md"

  /** The contracts whose `search_recipes` output carries the recovery hint (spec §2.4, §2.6). */
  private val HINTED = setOf("B", "A+B")

  /** The envelope decode reasons: a v2 call the grammar should have shaped but did not. */
  private val DECODE_REASONS =
    setOf(
      LlamaCodes.NO_LEADING_OBJECT,
      LlamaCodes.MALFORMED_JSON,
      LlamaCodes.TRAILING_TEXT,
      LlamaCodes.MISSING_ACTION,
      LlamaCodes.UNKNOWN_ACTION,
      LlamaCodes.UNKNOWN_TOOL,
      LlamaCodes.MALFORMED_ENVELOPE,
    )

  private class Check(
    val key: String,
    val text: String,
    val verified: Boolean,
    val items: List<String>,
  )

  fun markdown(
    manifest: CampaignManifest,
    attempts: List<CampaignAttempt>,
    prompts: List<PromptCheck>,
  ): String {
    val records = records(manifest, attempts)
    val prompted = prompts(manifest, prompts)
    val hints = hints(attempts)
    val (grammarCall, grammar) = grammar(manifest, attempts)
    val defects =
      attempts.filter { it.record.disposition == Disposition.HARNESS_DEFECT }.map(::where)
    val checks =
      listOf(
        Check(
          "records",
          "every record decodes and carries its contract id and the five budgets; the manifest " +
            "holds the instructions hash and each contract's interface and output identities",
          records.isEmpty(),
          records,
        ),
        Check(
          "prompts",
          "each contract's tool and parameter descriptions reach both models' rendered prompts " +
            "in both grammar paths",
          prompted.isEmpty(),
          prompted,
        ),
        Check(
          "hints",
          "every B or A+B search that returned no recipes for a query shows both " +
            "`matchesWithoutQuery` and `queryMatchedNothing` in its transcript tool entry",
          hints.isEmpty(),
          hints,
        ),
        Check(
          "grammar",
          "under a version-2 contract, a constrained-cell attempt made a `search_recipes` call " +
            "through the constrained path, and no constrained-cell response carries an envelope " +
            "decode reason; a call the grammar shaped but runtime validation refused is a model " +
            "outcome and does not count against this",
          grammarCall && grammar.isEmpty(),
          if (grammarCall) grammar
          else listOf("no constrained-cell `search_recipes` call under a version-2 contract"),
        ),
        Check("harness", "no attempt is a harness defect", defects.isEmpty(), defects),
      )
    return buildString {
      appendLine("# Smoke integration checks")
      appendLine()
      appendLine(
        "Evaluation version ${manifest.evaluationVersion}, corpus ${manifest.corpusVersion} " +
          "(${manifest.corpusHash}), head ${manifest.headCommit}."
      )
      appendLine()
      appendLine("## Plan coverage")
      appendLine()
      val tasks = manifest.plan.map { it.taskId }.distinct()
      appendLine("- tasks (${tasks.size}): ${tasks.joinToString(", ")}")
      appendLine("- models: ${manifest.plan.map { it.model.name }.distinct().joinToString(", ")}")
      appendLine("- cells: ${manifest.cells.joinToString(", ")}")
      appendLine("- contracts: ${CampaignReport.contractIds(manifest).joinToString(", ")}")
      appendLine("- repeats: ${manifest.repeats}")
      appendLine("- planned entries: ${manifest.plan.size}")
      appendLine()
      appendLine("## Checks")
      appendLine()
      appendLine(
        "Harness properties of M4.4 §1.10, read from the records alone. Nothing here is a model " +
          "outcome, and nothing is scored."
      )
      appendLine()
      for (check in checks) {
        val verdict = if (check.verified) "verified" else "not verified"
        appendLine("- ${check.key}: $verdict — ${check.text}")
        for (item in check.items) appendLine("  - $item")
      }
    }
  }

  private fun records(manifest: CampaignManifest, attempts: List<CampaignAttempt>): List<String> {
    val manifestGaps = buildList {
      if (manifest.instructionsHash == null) add("campaign.json: instructions hash")
      val recorded = manifest.contracts?.associateBy { it.id }.orEmpty()
      for (id in manifest.plan.map { it.contractId }.distinct()) {
        val record = recorded[id]
        if (record == null || record.toolSpecs.isEmpty() || record.outputContract.isEmpty()) {
          add("campaign.json: identities of $id")
        }
      }
    }
    val recordGaps = attempts.mapNotNull { attempt ->
      val budgets = attempt.record.budgets
      val gaps = buildList {
        if (attempt.entry.contract == null) add("contract id")
        if (budgets.maxRepairs == null || budgets.maxOutputTokens == null) add("budgets")
      }
      if (gaps.isEmpty()) null else "${where(attempt)}: ${gaps.joinToString(", ")}"
    }
    return manifestGaps + recordGaps
  }

  private fun prompts(manifest: CampaignManifest, prompts: List<PromptCheck>): List<String> =
    CampaignReport.contractIds(manifest).flatMap { contract ->
      ModelRole.entries.flatMap { role ->
        LlamaMode.entries.flatMap { mode ->
          val path = "(${role.name}, ${mode.label})"
          val check = prompts.firstOrNull {
            it.contract == contract && it.model == role && it.grammar == mode.label
          }
          check?.missing?.map { "$it $path" } ?: listOf("$contract $path: not rendered")
        }
      }
    }

  /** Searches paired with their outputs by [Mechanism.searchResults]; a mismatch fails too. */
  private fun hints(attempts: List<CampaignAttempt>): List<String> =
    attempts
      .filter { it.entry.contractId in HINTED }
      .filterNot { attempt ->
        val paired = Mechanism.searchResults(attempt.record) ?: return@filterNot false
        paired.all { (search, output) ->
          val query = search.arguments?.get("query")
          output == null ||
            query == null ||
            query is JsonNull ||
            !output.startsWith(Mechanism.EMPTY_SEARCH_OUTPUT) ||
            hinted(output)
        }
      }
      .map(::where)

  private fun hinted(output: String): Boolean {
    val fields = Json.parseToJsonElement(output).jsonObject
    return "matchesWithoutQuery" in fields && "queryMatchedNothing" in fields
  }

  /**
   * Whether a constrained-cell attempt under a version-2 contract called `search_recipes` at all (a
   * call validation refused still came through the grammar), and each such attempt's decode
   * reasons.
   */
  private fun grammar(
    manifest: CampaignManifest,
    attempts: List<CampaignAttempt>,
  ): Pair<Boolean, List<String>> {
    val v2 =
      manifest.contracts
        .orEmpty()
        .filter { record ->
          record.toolSpecs.any { it.name == DinnerToolNames.SEARCH && it.version == 2 }
        }
        .map { it.id }
        .toSet()
    val constrained = attempts.filter {
      it.entry.cell.grammar == LlamaMode.CONSTRAINED && it.entry.contractId in v2
    }
    val called = constrained.any { attempt ->
      attempt.record.trace.any { it.toolName == DinnerToolNames.SEARCH }
    }
    val reasons = constrained.flatMap { attempt ->
      attempt.record.grades
        ?.responses
        .orEmpty()
        .flatMap { listOfNotNull(it.envelopeReason, it.decodeReason) }
        .filter { it in DECODE_REASONS }
        .distinct()
        .map { "${where(attempt)}: $it" }
    }
    return called to reasons
  }

  private fun where(attempt: CampaignAttempt): String =
    "${attempt.entry.taskId}/r${attempt.entry.repeat}/${attempt.entry.fileStem()}"
}
