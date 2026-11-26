package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.FaultKind
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeTags
import kotlinx.serialization.Serializable

/**
 * The constraint tuple of M4.4 §6.2 step 2. [category], [initialPlans], [save] and [faults] come
 * from the task fixture, the rest from its [RequestConstraints]; nothing comes from a grading
 * entry.
 */
@Serializable
data class ConstraintSignature(
  val category: TaskCategory?,
  val tags: Set<String>,
  val exclusions: Set<String>,
  val prepCeiling: Int?,
  val count: Int?,
  val servings: Int?,
  /** The sorted recipe counts of the task's initial plans. */
  val initialPlans: List<Int>,
  val followUpChange: Set<String>,
  val save: SavePolicy,
  val faults: Set<FaultKind>,
)

/** Of [requests] request texts, how many name a tag word and how many a `recipes-v1` title word. */
data class WordShares(val requests: Int, val withTagWord: Int, val withTitleWord: Int)

/**
 * The mechanical overlap checks of M4.4 §6.2 (constraint signatures and sentence frames) and the
 * outcome-free reference the overlap reviewer reads (`evaluation/corpus-v2/OVERLAP.md`).
 *
 * A prior set is named by its directory (`corpus-v1`, `tasks`, `smoke-v1`); the immutable sets take
 * their constraint metadata from the sidecar, keyed `"<set>/<task id>"`.
 */
object Overlap {
  /**
   * Title tokens that are never title words (R-346). Of these, only "with" ("Turkey meatballs with
   * pasta") is long enough to be a title word in `recipes-v1`.
   */
  val FUNCTION_WORDS: Set<String> =
    setOf("with", "and", "of", "the", "a", "an", "in", "on", "for", "to")

  /**
   * Single words that name a tag without being one of its forms (R-346): the synonyms the prior
   * constraint metadata maps to a tag. They count as tag words, never as title words.
   */
  val TAG_SYNONYMS: Set<String> =
    setOf("veggie", "veg", "plant-based", "fast", "speedy", "hot", "heat")

  /** [task]'s own constraints, else its sidecar entry; a task with neither is refused. */
  fun constraintsOf(
    task: Scenario,
    set: String,
    sidecar: Map<String, RequestConstraints>,
  ): RequestConstraints =
    task.constraints
      ?: sidecar["$set/${task.id}"]
      ?: throw IllegalArgumentException("no constraint metadata for $set/${task.id}")

  fun signature(task: Scenario, constraints: RequestConstraints): ConstraintSignature =
    ConstraintSignature(
      category = task.category,
      tags = constraints.tags.toSet(),
      exclusions = constraints.exclusions.toSet(),
      prepCeiling = constraints.maxPrepMinutes,
      count = constraints.count,
      servings = constraints.servings,
      initialPlans = task.initialState.plans.map { it.recipeIds.size }.sorted(),
      followUpChange = constraints.followUpChange.toSet(),
      save = task.policy.save,
      faults = task.faults.map { it.kind }.toSet(),
    )

  /** The request with case, digits and tag words removed: what is left is its sentence frame. */
  fun frame(request: String): String {
    var text = request.lowercase().replace(Regex("[0-9]"), " ")
    for (tag in RecipeTags.ALL) {
      for (form in tagForms(tag)) {
        text = text.replace(Regex("\\b${Regex.escape(form)}\\b"), " ")
      }
    }
    return text.replace(Regex("\\s+"), " ").trim()
  }

  /**
   * One message per candidate in [tasks] whose signature equals a prior task's. Candidates carry
   * their own constraints; prior tasks resolve theirs through [constraintsOf].
   */
  fun signatureCollisions(
    tasks: List<Scenario>,
    prior: Map<String, List<Scenario>>,
    sidecar: Map<String, RequestConstraints>,
  ): List<String> {
    val priorSignatures = prior.flatMap { (set, priorTasks) ->
      priorTasks.map { "$set/${it.id}" to signature(it, constraintsOf(it, set, sidecar)) }
    }
    return tasks.flatMap { task ->
      val own =
        signature(
          task,
          requireNotNull(task.constraints) { "no constraint metadata for ${task.id}" },
        )
      priorSignatures
        .filter { (_, signature) -> signature == own }
        .map { (label, _) -> "${task.id}: constraint signature shared with $label" }
    }
  }

  /**
   * One message per request of [tasks] whose sentence frame is shared with a prior task or another
   * task of [tasks] (M4.3 §1.6 extended by M4.4 §6.2 step 3).
   */
  fun frameCollisions(tasks: List<Scenario>, prior: Map<String, List<Scenario>>): List<String> {
    val framed =
      prior.flatMap { (set, priorTasks) ->
        priorTasks.flatMap { task ->
          requests(task).map { Triple(null, "$set/${task.id}", frame(it)) }
        }
      } + tasks.flatMap { task -> requests(task).map { Triple(task.id, task.id, frame(it)) } }
    return tasks.flatMap { task ->
      requests(task).flatMap { request ->
        val own = frame(request)
        framed
          .filter { (candidateId, _, frame) -> frame == own && candidateId != task.id }
          .map { (_, label, _) -> label }
          .distinct()
          .map { label -> "${task.id}: '$request' shares its sentence frame with $label" }
      }
    }
  }

  /**
   * Per family id, the text after "`fam-…`: " up to the first `;` of the first review-log note of
   * [corpusMarkdown] that opens with that family.
   */
  fun familyDefinitions(corpusMarkdown: String): Map<String, String> {
    val note = Regex("""^`(fam-[a-z0-9-]+)`: ([^;]*)""")
    val definitions = linkedMapOf<String, String>()
    for (row in
      markdownTable(corpusMarkdown, listOf("task", "author", "reviewer", "verdict", "note"))) {
      val match = note.find(row.last()) ?: continue
      definitions.putIfAbsent(match.groupValues[1], match.groupValues[2].trim())
    }
    return definitions
  }

  /**
   * `OVERLAP.md`: one row per prior task with its family, the family's definition, its constraint
   * signature and its request texts, and nothing about any outcome. A task without a family (the
   * development, legacy held-out and smoke tasks) is its own family, defined by its set and
   * category.
   */
  fun reference(
    prior: Map<String, List<Scenario>>,
    sidecar: Map<String, RequestConstraints>,
    definitions: Map<String, String>,
  ): String = buildString {
    appendLine("# Overlap reference")
    appendLine()
    appendLine(
      "The prior tasks a corpus-v2 family is checked against (M4.4 §6.2): corpus-v1, the 20 task"
    )
    appendLine(
      "files of `evaluation/tasks/` and the smoke set. This file holds no outcome: it lists each"
    )
    appendLine(
      "prior task's family, constraint signature and request text, and nothing a run produced."
    )
    appendLine()
    appendLine("| set | task | family | family definition | signature | request |")
    appendLine("|---|---|---|---|---|---|")
    for ((set, tasks) in prior) {
      for (task in tasks) {
        val family = task.family ?: task.id
        val definition =
          if (task.family == null) "$set task, category ${task.category}"
          else requireNotNull(definitions[family]) { "no definition for family $family" }
        val cells =
          listOf(
            set,
            task.id,
            family,
            definition,
            render(signature(task, constraintsOf(task, set, sidecar))),
            requests(task).joinToString(" / "),
          )
        appendLine(cells.joinToString(" | ", "| ", " |") { it.replace("|", "\\|") })
      }
    }
  }

  /**
   * A tag word is a canonical tag, the tag with `_` replaced by a space or a hyphen, or one of
   * [TAG_SYNONYMS]; a title word is a lowercase alphabetic token of four or more letters from a
   * `recipes-v1` title that is neither one of [FUNCTION_WORDS] nor a tag word ("spicy" of "Spicy
   * tofu stir-fry", "veggie" of "Hummus veggie wrap"), per R-346. Both match case-insensitively on
   * word boundaries.
   */
  fun wordShares(tasks: List<Scenario>): WordShares {
    val requests = tasks.flatMap { requests(it) }
    val tagWords = RecipeTags.ALL.flatMap { tagForms(it) }.toSet() + TAG_SYNONYMS
    val titleWords =
      RecipeCatalogues.V1.recipes
        .flatMap { it.title.lowercase().split(Regex("[^a-z]+")) }
        .filter { it.length >= 4 && it !in FUNCTION_WORDS && it !in tagWords }
        .toSet()
    fun names(request: String, words: Set<String>): Boolean = words.any {
      Regex("\\b${Regex.escape(it)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(request)
    }
    return WordShares(
      requests = requests.size,
      withTagWord = requests.count { names(it, tagWords) },
      withTitleWord = requests.count { names(it, titleWords) },
    )
  }

  private fun tagForms(tag: String): Set<String> =
    setOf(tag, tag.replace('_', ' '), tag.replace('_', '-'))

  private fun requests(task: Scenario): List<String> =
    task.conversation.map { it.user } + task.followUpTurns

  private fun render(signature: ConstraintSignature): String =
    with(signature) {
      listOf(
          "category ${category ?: "-"}",
          "tags ${tags.sorted()}",
          "exclusions ${exclusions.sorted()}",
          "prep ceiling ${prepCeiling ?: "-"}",
          "count ${count ?: "-"}",
          "servings ${servings ?: "-"}",
          "initial plans $initialPlans",
          "follow-up change ${followUpChange.sorted()}",
          "save $save",
          "faults ${faults.map { it.name }.sorted()}",
        )
        .joinToString("; ")
    }
}
