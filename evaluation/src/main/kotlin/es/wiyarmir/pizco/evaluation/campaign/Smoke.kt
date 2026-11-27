package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.model.llama.LlamaCodes
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject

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
 * The smoke mode's prompt check (M4.4 §1.10): each committed smoke run recorded, before its first
 * execution, every contract's first request rendered by each model in each grammar path, under
 * `<out>/prompts/`, with the checks in `checks.json`. The smoke run path went when the selected
 * contract shipped (R-387); the report still reads what a run recorded.
 */
object SmokePrompts {
  private const val DIR = "prompts"
  private const val CHECKS = "checks.json"

  /** The recorded checks of the run in [out], empty when none was recorded. */
  fun read(out: Path): List<PromptCheck> {
    val file = out.resolve(DIR).resolve(CHECKS)
    return if (file.exists())
      PizcoJson.decodeFromString(ListSerializer(PromptCheck.serializer()), file.readText())
    else emptyList()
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
