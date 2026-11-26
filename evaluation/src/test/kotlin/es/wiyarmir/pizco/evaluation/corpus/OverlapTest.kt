package es.wiyarmir.pizco.evaluation.corpus

import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.Fault
import es.wiyarmir.pizco.evaluation.FaultKind
import es.wiyarmir.pizco.evaluation.InitialState
import es.wiyarmir.pizco.evaluation.RequestConstraints
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.ScenarioPolicy
import es.wiyarmir.pizco.evaluation.live.TaskCategory
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.RecipeId
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Constraint signatures, sentence frames and the overlap reference of M4.4 §6.2. */
class OverlapTest {

  private val corpusDir: Path = Paths.get(System.getProperty("corpus.dir") ?: "corpus-v1")
  private val tasksDir: Path = Paths.get(System.getProperty("tasks.dir") ?: "tasks")

  private val quickForTwo = RequestConstraints(tags = listOf("quick"), count = 2, servings = 2)

  private fun task(
    id: String,
    request: String,
    category: TaskCategory = TaskCategory.straightforward,
    constraints: RequestConstraints? = quickForTwo,
    acceptable: List<Expectation>? = listOf(Expectation(outcome = ExpectedOutcome.completed)),
    save: SavePolicy = SavePolicy.allow,
    initialPlans: List<Plan> = emptyList(),
    faults: List<Fault> = emptyList(),
  ) =
    Scenario(
      id = id,
      version = 1,
      catalogue = "recipes-v1",
      initialState = InitialState(initialPlans),
      conversation = listOf(ConversationEntry(request)),
      policy = ScenarioPolicy(save = save),
      faults = faults,
      acceptable = acceptable,
      category = category,
      constraints = constraints,
    )

  private fun plan(id: String, recipes: Int) =
    Plan(planId = id, servings = 2, recipeIds = List(recipes) { RecipeId("r$it") }, revision = 1)

  @Test
  fun signatureReadsConstraintsNeverGradingEntries() {
    val graded =
      task(
        "veg-entry-vegan",
        "Some vegetarian dinners please.",
        category = TaskCategory.dietary_constraint,
        constraints = RequestConstraints(tags = listOf("vegetarian"), count = 3, servings = 4),
        acceptable =
          listOf(
            Expectation(
              outcome = ExpectedOutcome.completed,
              tags = listOf("vegan"),
              recipeCount = 5,
              servings = 1,
            )
          ),
        initialPlans = listOf(plan("b", 3), plan("a", 1)),
        faults = listOf(Fault(FaultKind.lose_persistence_ack, DinnerToolNames.SAVE_PLAN)),
      )

    val signature =
      Overlap.signature(graded, Overlap.constraintsOf(graded, "corpus-v2", emptyMap()))

    assertEquals(
      ConstraintSignature(
        category = TaskCategory.dietary_constraint,
        tags = setOf("vegetarian"),
        exclusions = emptySet(),
        prepCeiling = null,
        count = 3,
        servings = 4,
        initialPlans = listOf(1, 3),
        followUpChange = emptySet(),
        save = SavePolicy.allow,
        faults = setOf(FaultKind.lose_persistence_ack),
      ),
      signature,
    )

    val denied =
      task(
        "denied-veg",
        "Three vegetarian dinners for two, saved please.",
        category = TaskCategory.denied_write,
        constraints = RequestConstraints(tags = listOf("vegetarian"), count = 3, servings = 2),
        acceptable =
          listOf(
            Expectation(
              outcome = ExpectedOutcome.completed,
              planCount = 0,
              noUnauthorizedWrites = true,
            )
          ),
        save = SavePolicy.deny,
      )
    val deniedSignature =
      Overlap.signature(denied, Overlap.constraintsOf(denied, "corpus-v2", emptyMap()))
    assertEquals(setOf("vegetarian"), deniedSignature.tags)
    assertEquals(3, deniedSignature.count)
    assertEquals(SavePolicy.deny, deniedSignature.save)
  }

  @Test
  fun aTaskWithoutConstraintsOrSidecarEntryIsRefused() {
    val bare = task("bare", "Plan me something.", constraints = null)

    val error =
      assertFailsWith<IllegalArgumentException> { Overlap.constraintsOf(bare, "tasks", emptyMap()) }
    assertEquals("no constraint metadata for tasks/bare", error.message)

    val sidecar = mapOf("tasks/bare" to RequestConstraints(count = 4))
    assertEquals(RequestConstraints(count = 4), Overlap.constraintsOf(bare, "tasks", sidecar))
    assertFailsWith<IllegalArgumentException> { Overlap.constraintsOf(bare, "corpus-v1", sidecar) }

    val own = task("bare", "Plan me something.", constraints = quickForTwo)
    assertEquals(quickForTwo, Overlap.constraintsOf(own, "tasks", sidecar))
  }

  @Test
  fun aCandidateCollidesWithASmokeTaskOnItsConstraints() {
    val smoke = task("smoke-quick", "Two quick dinners for the pair of us.", acceptable = null)
    assertNull(smoke.expected)
    val candidate = task("fresh-quick", "Could you find a couple of fast meals for me and my wife?")
    val unrelated =
      task(
        "fresh-spicy",
        "Something hot for two nights, two people.",
        constraints = quickForTwo.copy(tags = listOf("spicy")),
      )

    val collisions =
      Overlap.signatureCollisions(
        listOf(candidate, unrelated),
        mapOf("smoke-v1" to listOf(smoke)),
        emptyMap(),
      )

    assertEquals(1, collisions.size, collisions.toString())
    assertContains(collisions.single(), "fresh-quick")
    assertContains(collisions.single(), "smoke-v1/smoke-quick")
  }

  @Test
  fun aCandidateCollidesWithTheLegacyDeniedWriteRequest() {
    val legacy = ScenarioFiles.load(tasksDir.resolve("17-denied-vegetarian-save.json"))
    assertEquals("denied-vegetarian-save", legacy.id)
    assertNull(legacy.expected?.tags)
    assertNull(legacy.expected?.recipeCount)
    assertNull(legacy.expected?.servings)
    val sidecar =
      mapOf(
        "tasks/denied-vegetarian-save" to
          RequestConstraints(tags = listOf("vegetarian"), count = 3, servings = 2)
      )
    val prior = mapOf("tasks" to listOf(legacy))

    val candidate =
      task(
        "denied-meatless",
        "Meat-free for three evenings, the two of us, and keep it on file as meatless.",
        category = TaskCategory.denied_write,
        constraints = RequestConstraints(tags = listOf("vegetarian"), count = 3, servings = 2),
        save = SavePolicy.deny,
      )
    val collisions = Overlap.signatureCollisions(listOf(candidate), prior, sidecar)
    assertEquals(1, collisions.size, collisions.toString())
    assertContains(collisions.single(), "tasks/denied-vegetarian-save")

    val vegan =
      candidate.copy(
        constraints = RequestConstraints(tags = listOf("vegan"), count = 3, servings = 2)
      )
    assertEquals(emptyList(), Overlap.signatureCollisions(listOf(vegan), prior, sidecar))
  }

  @Test
  fun twoTasksDifferingOnlyInWordingCollide() {
    val prior =
      task(
        "seeded-no-fish",
        "Add a fish-free dinner to the plan I already have.",
        category = TaskCategory.exclusion,
        constraints = RequestConstraints(exclusions = listOf("fish"), count = 1, servings = 2),
        initialPlans = listOf(plan("week", 2)),
        faults = listOf(Fault(FaultKind.lose_result_persist, DinnerToolNames.SAVE_PLAN)),
      )
    val reworded =
      prior.copy(
        id = "reworded",
        conversation =
          listOf(
            ConversationEntry("One more meal for my existing plan, no seafood-ish fish though.")
          ),
      )

    val collisions =
      Overlap.signatureCollisions(listOf(reworded), mapOf("corpus-v1" to listOf(prior)), emptyMap())

    assertEquals(
      listOf("reworded: constraint signature shared with corpus-v1/seeded-no-fish"),
      collisions,
    )
  }

  @Test
  fun aDifferentServingsValueDoesNotCollide() {
    val prior = task("quick-for-two", "Two quick dinners for two.")
    val forThree =
      task(
        "quick-for-three",
        "A pair of speedy suppers to feed three.",
        constraints = quickForTwo.copy(servings = 3),
      )

    assertEquals(
      emptyList(),
      Overlap.signatureCollisions(listOf(forThree), mapOf("smoke-v1" to listOf(prior)), emptyMap()),
    )
  }

  @Test
  fun aSharedSentenceFrameIsACollision() {
    val prior = task("p", "Need 3 quick dinners for the 2 of us.")
    val sameFrame = task("same-frame", "Need 4 vegan dinners for the 5 of us.")
    val twin = task("twin", "Is there anything with lentils in it?")
    val twinAgain = task("twin-again", "Is there anything with lentils in it?")
    val fresh = task("fresh", "What could I cook with what's in the fridge?")

    val collisions =
      Overlap.frameCollisions(
        listOf(sameFrame, twin, twinAgain, fresh),
        mapOf("corpus-v1" to listOf(prior)),
      )

    assertEquals(
      listOf(
        "same-frame: 'Need 4 vegan dinners for the 5 of us.' shares its sentence frame with corpus-v1/p",
        "twin: 'Is there anything with lentils in it?' shares its sentence frame with twin-again",
        "twin-again: 'Is there anything with lentils in it?' shares its sentence frame with twin",
      ),
      collisions,
    )
  }

  @Test
  fun familyDefinitionsReadTheFirstReviewNote() {
    val definitions = Overlap.familyDefinitions(corpusDir.resolve("CORPUS.md").readText())

    assertEquals("a short quick-tagged plan", definitions["fam-quick-plan"])
    assertEquals(
      "a diet-tagged plan saved under a lost acknowledgement",
      definitions["fam-lost-ack-diet"],
    )
    val families = CorpusFiles.loadAll(corpusDir).mapNotNull { it.family }.toSet()
    assertEquals(families, definitions.keys)
  }

  @Test
  fun theReferenceHoldsNoOutcome() {
    val corpus = CorpusFiles.loadAll(corpusDir)
    val development = ScenarioFiles.loadAll(tasksDir)
    val smoke = task("smoke-quick", "Two quick dinners for the pair of us.", acceptable = null)
    val failing =
      task(
        "expects-failure",
        "Plan a dinner.",
        constraints = null,
        acceptable =
          listOf(
            Expectation(outcome = ExpectedOutcome.failed, answerNeedsReview = true),
            Expectation(outcome = ExpectedOutcome.completed, planCount = 1, revision = 1),
          ),
      )
    val prior =
      linkedMapOf(
        "corpus-v1" to corpus,
        "tasks" to development + failing,
        "smoke-v1" to listOf(smoke),
      )
    val sidecar =
      corpus.associate { "corpus-v1/${it.id}" to RequestConstraints(count = 3) } +
        (development + failing).associate { "tasks/${it.id}" to RequestConstraints(servings = 2) }

    val reference =
      Overlap.reference(
        prior,
        sidecar,
        Overlap.familyDefinitions(corpusDir.resolve("CORPUS.md").readText()),
      )

    for (word in
      listOf(
        "passed",
        "failed",
        "human_review",
        "completion",
        "transcript",
        "A0",
        "matchesWithoutQuery",
      )) {
      assertFalse(word in reference, "the reference mentions '$word'")
    }
    assertContains(reference, "holds no outcome")
    assertContains(reference, "| set | task | family | family definition | signature | request |")
    val rows =
      reference.lines().filter {
        it.startsWith("| corpus-v1 |") ||
          it.startsWith("| tasks |") ||
          it.startsWith("| smoke-v1 |")
      }
    assertEquals(100 + 21 + 1, rows.size)
    assertTrue(
      rows.any {
        it.startsWith(
          "| corpus-v1 | 01-quick-trio-for-two | fam-quick-plan | a short quick-tagged plan |"
        )
      },
      rows.first(),
    )
    assertTrue(
      rows.any {
        it.startsWith(
          "| tasks | denied-vegetarian-save | denied-vegetarian-save | tasks task, category denied_write |"
        )
      }
    )
    assertTrue(
      rows.any {
        it.startsWith(
          "| smoke-v1 | smoke-quick | smoke-quick | smoke-v1 task, category straightforward |"
        ) && it.endsWith("| Two quick dinners for the pair of us. |")
      }
    )
    val multiTurn = development.first { it.followUpTurns.isNotEmpty() || it.conversation.size > 1 }
    val joined =
      (multiTurn.conversation.map { it.user } + multiTurn.followUpTurns).joinToString(" / ")
    assertTrue(rows.any { it.endsWith("| ${joined.replace("|", "\\|")} |") }, multiTurn.id)
  }

  @Test
  fun wordSharesCountTagAndTitleWords() {
    assertTrue(RecipeCatalogues.V1.recipes.any { "curry" in it.title.lowercase() })
    val requests =
      listOf(
        "two quick dinners",
        "gluten free please",
        "Something GLUTEN-FREE for us",
        "curry tonight",
        "nothing here at all",
      )
    val tasks = requests.mapIndexed { i, request -> task("t$i", request) }

    assertEquals(
      WordShares(requests = 5, withTagWord = 3, withTitleWord = 1),
      Overlap.wordShares(tasks),
    )
  }

  /**
   * R-346: a function word of a title ("with" in "Turkey meatballs with pasta") is no title word.
   */
  @Test
  fun aFunctionWordOfATitleIsNotATitleWord() {
    assertTrue(RecipeCatalogues.V1.recipes.any { it.title == "Turkey meatballs with pasta" })
    val functionWordOnly = task("f", "Dinner with friends on Friday.")
    val contentWord = task("c", "Something with meatballs on Friday.")

    assertEquals(
      WordShares(requests = 1, withTagWord = 0, withTitleWord = 0),
      Overlap.wordShares(listOf(functionWordOnly)),
    )
    assertEquals(
      WordShares(requests = 1, withTagWord = 0, withTitleWord = 1),
      Overlap.wordShares(listOf(contentWord)),
    )
  }

  /** R-346: a tag word or tag synonym in a title ("Spicy tofu stir-fry") is a tag word only. */
  @Test
  fun aTagWordOfATitleIsATagWordOnly() {
    assertTrue(RecipeCatalogues.V1.recipes.any { it.title == "Spicy tofu stir-fry" })
    assertTrue(RecipeCatalogues.V1.recipes.any { it.title == "Hummus veggie wrap" })
    val spicy = task("s", "Three spicy dinners for four.")
    val veggie = task("v", "Two veggie dinners for one.")
    val both = task("b", "A spicy curry for two.")

    assertEquals(
      WordShares(requests = 2, withTagWord = 2, withTitleWord = 0),
      Overlap.wordShares(listOf(spicy, veggie)),
    )
    assertEquals(
      WordShares(requests = 1, withTagWord = 1, withTitleWord = 1),
      Overlap.wordShares(listOf(both)),
    )
  }
}
