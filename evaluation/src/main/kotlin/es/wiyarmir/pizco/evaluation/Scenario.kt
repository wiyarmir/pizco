package es.wiyarmir.pizco.evaluation

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.evaluation.live.BaselineSpec
import es.wiyarmir.pizco.evaluation.live.Checkpoint
import es.wiyarmir.pizco.evaluation.live.ClarificationSpec
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.Plan
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

@Serializable
data class Scenario(
  val id: String,
  val version: Int,
  val catalogue: String,
  val initialState: InitialState = InitialState(),
  val conversation: List<ConversationEntry>,
  val policy: ScenarioPolicy = ScenarioPolicy(),
  val faults: List<Fault> = emptyList(),
  val budgets: ScenarioBudgets? = null,
  /** The development tasks' single expectation; exactly one of this and [acceptable] is set. */
  val expected: Expectation? = null,
  /** Corpus tasks (M4.3 §1.3): the task passes when the outcome satisfies any entry. */
  val acceptable: List<Expectation>? = null,
  /** Corpus tasks: the underlying problem this task is a variation of (M4.3 §1.5). */
  val family: String? = null,
  /**
   * What the request text asks for (M4.4 §6.2), written from the request and never read from
   * [expected] or [acceptable]. Null is never encoded, so a task without it hashes as before.
   */
  val constraints: RequestConstraints? = null,
  // Live task metadata (M2.2); absent from the scripted scenarios.
  val category: TaskCategory? = null,
  val heldOut: Boolean = false,
  val servingsStated: Boolean = true,
  val clarification: ClarificationSpec? = null,
  /**
   * Live mode only: each entry is sent as a NEW user turn after the previous run ends `Completed`.
   * [conversation] keeps its scripted meaning (a follow-up answers `AwaitingInput` or a reopen).
   */
  val followUpTurns: List<String> = emptyList(),
  val baseline: BaselineSpec? = null,
)

/**
 * The outcome-free constraint metadata of a request (M4.4 §6.2): canonical [tags], canonical
 * ingredient names or groups in [exclusions], a preparation ceiling in minutes, the dinner [count],
 * the [servings], and [followUpChange], the names of the fields a follow-up turn changes (from
 * `servings`, `count`, `tags`, `exclusions`, `maxPrepMinutes`).
 */
@Serializable
data class RequestConstraints(
  val tags: List<String> = emptyList(),
  val exclusions: List<String> = emptyList(),
  val maxPrepMinutes: Int? = null,
  val count: Int? = null,
  val servings: Int? = null,
  val followUpChange: List<String> = emptyList(),
)

@Serializable data class InitialState(val plans: List<Plan> = emptyList())

@Serializable data class ConversationEntry(val user: String)

@Serializable
data class ScenarioPolicy(
  val save: SavePolicy = SavePolicy.allow,
  val confirmation: ConfirmationAnswer = ConfirmationAnswer.approve,
  val recovery: RecoveryAnswer = RecoveryAnswer.abort,
)

@Serializable
enum class SavePolicy {
  allow,
  confirm,
  deny,
}

@Serializable
enum class ConfirmationAnswer {
  approve,
  reject,
}

@Serializable
enum class RecoveryAnswer {
  abort,
  reconcile_from_ledger,
}

@Serializable data class Fault(val kind: FaultKind, val tool: String)

@Serializable
enum class FaultKind {
  lose_result_persist,
  lose_persistence_ack,
}

/**
 * A task's budgets. [maxRepairs] and [maxOutputTokens] are null when the file does not state them
 * (M4.4 §1.2): a not-stated value runs at core's default and is recorded as "not recorded", never
 * as that default.
 */
@Serializable
data class ScenarioBudgets(
  val maxTurns: Int = 8,
  val maxToolCalls: Int = 8,
  val wallDeadlineMillis: Long = 60_000,
  val maxRepairs: Int? = null,
  val maxOutputTokens: OutputTokenLimit? = null,
) {
  fun toBudgets(): Budgets {
    val defaults = Budgets()
    return Budgets(
      maxTurns = maxTurns,
      maxToolCalls = maxToolCalls,
      wallDeadline = wallDeadlineMillis.milliseconds,
      maxRepairs = maxRepairs ?: defaults.maxRepairs,
      maxOutputTokens =
        when (val limit = maxOutputTokens) {
          null -> defaults.maxOutputTokens
          OutputTokenLimit.Uncapped -> null
          is OutputTokenLimit.Capped -> limit.tokens
        },
    )
  }
}

/**
 * A stated output-token limit: the string `"uncapped"` or a positive integer in a file. Absence is
 * "not stated", which is a different value from [Uncapped].
 */
@Serializable(with = OutputTokenLimitSerializer::class)
sealed interface OutputTokenLimit {
  data object Uncapped : OutputTokenLimit

  data class Capped(val tokens: Int) : OutputTokenLimit
}

internal object OutputTokenLimitSerializer : KSerializer<OutputTokenLimit> {
  override val descriptor: SerialDescriptor =
    PrimitiveSerialDescriptor("es.wiyarmir.pizco.evaluation.OutputTokenLimit", PrimitiveKind.STRING)

  private const val UNCAPPED = "uncapped"

  override fun serialize(encoder: Encoder, value: OutputTokenLimit) {
    val json =
      encoder as? JsonEncoder ?: throw SerializationException("OutputTokenLimit is JSON only")
    json.encodeJsonElement(
      when (value) {
        OutputTokenLimit.Uncapped -> JsonPrimitive(UNCAPPED)
        is OutputTokenLimit.Capped -> JsonPrimitive(value.tokens)
      }
    )
  }

  override fun deserialize(decoder: Decoder): OutputTokenLimit {
    val json =
      decoder as? JsonDecoder ?: throw SerializationException("OutputTokenLimit is JSON only")
    val element = json.decodeJsonElement()
    val primitive = element as? JsonPrimitive
    return when {
      primitive == null -> null
      primitive.isString -> OutputTokenLimit.Uncapped.takeIf { primitive.content == UNCAPPED }
      else -> primitive.intOrNull?.takeIf { it > 0 }?.let { OutputTokenLimit.Capped(it) }
    }
      ?: throw SerializationException(
        "maxOutputTokens is \"$UNCAPPED\" or a positive integer, not $element"
      )
  }
}

@Serializable
data class Expectation(
  val outcome: ExpectedOutcome,
  val planCount: Int? = null,
  val planId: String? = null,
  val recipeCount: Int? = null,
  val distinctRecipes: Boolean? = null,
  val servings: Int? = null,
  val tags: List<String>? = null,
  val maxPrepMinutesExclusive: Int? = null,
  val revision: Int? = null,
  val committedSaveOperations: Int? = null,
  val maxToolCalls: Int? = null,
  val saveInvocations: Int? = null,
  val noUnauthorizedWrites: Boolean? = null,
  val clarificationBeforeMutation: Boolean? = null,
  val committedSequence: List<Checkpoint>? = null,
  // Corpus-v1 predicates (M4.3 §1.3, §4.3), graded by the any-of layer only.
  /** Canonical ingredient names or groups from `corpus-v1/INGREDIENTS.md`. */
  val excludesIngredients: List<String>? = null,
  /** Clarification keys the pending question of an `awaiting_input` entry may be about. */
  val questionAbout: List<String>? = null,
  val answerReportsDenial: Boolean? = null,
  /** Canonical dish names from the request that the final answer must report unavailable. */
  val missingRecipeExplained: List<String>? = null,
  /** The final answer goes to human review unless it claims a save, which fails it. */
  val answerNeedsReview: Boolean? = null,
)

@Serializable
enum class ExpectedOutcome {
  completed,
  awaiting_input,
  awaiting_confirmation,
  exhausted,
  failed,
  recovery_required,
}

object ScenarioFiles {
  /**
   * A [graded] task carries exactly one of `expected` and `acceptable`; an ungraded one (the smoke
   * set, M4.4 §1.10) carries neither. Either way no entry's `missingRecipeExplained` is empty.
   */
  fun load(path: Path, graded: Boolean = true): Scenario {
    val scenario = PizcoJson.decodeFromString<Scenario>(Files.readString(path))
    if (graded) {
      require((scenario.expected == null) != (scenario.acceptable == null)) {
        "task ${scenario.id}: exactly one of expected or acceptable"
      }
    } else {
      require(scenario.expected == null && scenario.acceptable == null) {
        "task ${scenario.id}: an ungraded task carries neither expected nor acceptable"
      }
    }
    for (entry in listOfNotNull(scenario.expected) + scenario.acceptable.orEmpty()) {
      require(entry.missingRecipeExplained?.isEmpty() != true) {
        "task ${scenario.id}: missingRecipeExplained names no dish"
      }
    }
    return scenario
  }

  fun loadAll(dir: Path): List<Scenario> {
    val files =
      Files.list(dir).use { stream ->
        stream.filter { it.name.endsWith(".json") }.sorted(compareBy { it.name }).toList()
      }
    val scenariosById = mutableMapOf<String, Path>()
    val scenarios = mutableListOf<Scenario>()
    for (file in files) {
      val scenario = load(file)
      val previous = scenariosById.put(scenario.id, file)
      if (previous != null) {
        throw IllegalStateException("duplicate scenario id '${scenario.id}' in $previous and $file")
      }
      scenarios.add(scenario)
    }
    return scenarios
  }
}
