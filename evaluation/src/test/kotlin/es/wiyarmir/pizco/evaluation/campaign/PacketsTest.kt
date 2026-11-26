package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.ConversationEntry
import es.wiyarmir.pizco.evaluation.Expectation
import es.wiyarmir.pizco.evaluation.ExpectedOutcome
import es.wiyarmir.pizco.evaluation.InitialState
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.TraceEntry
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.FinalStateRecord
import es.wiyarmir.pizco.evaluation.live.LlamaMode
import es.wiyarmir.pizco.evaluation.live.TranscriptEntry
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeId
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.io.TempDir

class PacketsTest {
  @TempDir lateinit var root: Path

  private val seed = 7L

  private fun task(id: String): Scenario =
    scenario(id)
      .copy(
        conversation = listOf(ConversationEntry("plan dinners for $id")),
        followUpTurns = listOf("make it four servings"),
        initialState = InitialState(listOf(Plan("week-0", 2, listOf(RecipeId("r-initial")), 1))),
        acceptable =
          listOf(
            Expectation(ExpectedOutcome.completed, planCount = 1, servings = 4),
            Expectation(ExpectedOutcome.awaiting_input, questionAbout = listOf("servings")),
          ),
      )

  private val tasks = listOf("a", "b").associateWith(::task)

  /** A human-review record carrying a transcript, a trace and a final state of its own. */
  private fun humanReview(entry: PlanEntry): AttemptRecord =
    recordFor(entry, AttemptStatus.HUMAN_REVIEW)
      .copy(
        redactedTranscript =
          listOf(
            TranscriptEntry("user", "plan dinners for ${entry.taskId}"),
            TranscriptEntry("assistant", "Saved week-1 for ${entry.taskId} r${entry.repeat}."),
          ),
        trace =
          listOf(
            TraceEntry(
              runId = "run-1",
              actionId = "act-1",
              actionKey = "key-1",
              toolName = "save_plan",
              arguments = buildJsonObject { put("planId", JsonPrimitive("week-1")) },
              dispatched = true,
              deduplicated = false,
              outcomeCode = "ok",
            )
          ),
        finalState =
          FinalStateRecord(
            plans =
              listOf(
                Plan("week-0", 2, listOf(RecipeId("r-initial")), 1),
                Plan("week-1", 4, listOf(RecipeId("r-one"), RecipeId("r-two")), 1),
              ),
            ledger =
              listOf(
                CommittedOperation("op-1", "week-1", 1, 4, listOf(RecipeId("r-one")), null, 10),
                CommittedOperation(
                  "op-2",
                  "week-1",
                  2,
                  4,
                  listOf(RecipeId("r-one"), RecipeId("r-two")),
                  null,
                  20,
                ),
              ),
          ),
      )

  private val plan = CampaignPlan.build(listOf("a", "b"), 2, 1)

  /** Every fifth entry is a human review, the rest pass. */
  private fun mixed(entry: PlanEntry): Planned =
    Planned.Done(
      if (entry.ordinal % 5 == 0) humanReview(entry) else recordFor(entry, AttemptStatus.PASSED)
    )

  private fun packetFiles(): List<Path> =
    root.resolve("packets").listDirectoryEntries("case-*.md").sortedBy { it.name }

  private fun bodies(): Map<String, String> =
    packetFiles().associate { it.name.removeSuffix(".md") to it.readText() }

  @Test
  fun onePacketPerHumanReviewAttemptInShuffledOrder() {
    val store = writeCampaign(root, plan, outcome = ::mixed)
    val attempts = store.attempts()
    val review = attempts.filter { it.record.status == AttemptStatus.HUMAN_REVIEW }

    val written = Packets.write(root, attempts, tasks, seed)

    assertEquals(review.size, written)
    assertEquals(7, review.size)
    assertEquals(
      (1..7).map { "case-%04d".format(it) },
      packetFiles().map { it.name.removeSuffix(".md") },
    )
    val inPlanOrder = review.sortedBy { it.entry.ordinal }.map { Packets.recordPath(it.entry) }
    val mapped = Packets.mapping(root).toSortedMap().values.map { it.path }
    assertEquals(inPlanOrder.shuffled(Random(seed)), mapped)
    assertNotEquals(inPlanOrder, mapped, "case ids do not follow the plan order")
  }

  @Test
  fun packetsNameNeitherModelNorCell() {
    val store = writeCampaign(root, plan, outcome = ::mixed)
    val attempts = store.attempts()
    Packets.write(root, attempts, tasks, seed)

    val forbidden =
      listOf("candidate", "reference", "state_dependent", "constrained", "unconstrained") +
        attempts.map { it.record.model.name }.distinct() +
        attempts.map { it.entry.fileStem() }.distinct()
    for ((case, body) in bodies()) {
      for (token in forbidden) assertFalse(token in body, "$case names '$token'")
    }
  }

  @Test
  fun packetsContainRequestAcceptableTranscriptTraceAndFinalState() {
    val store = writeCampaign(root, plan, outcome = ::mixed)
    val attempts = store.attempts()
    Packets.write(root, attempts, tasks, seed)

    for ((case, body) in bodies()) {
      val mapped = Packets.mapping(root).getValue(case)
      val record = attempts.single { Packets.recordPath(it.entry) == mapped.path }.record
      assertContains(body, "# $case")
      assertContains(body, "## Request")
      assertContains(body, "1. plan dinners for ${mapped.taskId}")
      assertContains(body, "2. make it four servings")
      assertContains(body, "## Acceptable outcomes")
      assertContains(body, "1. outcome: completed; planCount: 1; servings: 4")
      assertContains(body, "2. outcome: awaiting_input; questionAbout: [\"servings\"]")
      assertContains(body, "## Initial state")
      assertContains(body, "## Transcript")
      for (turn in record.redactedTranscript) assertContains(body, "**${turn.role}**: ${turn.text}")
      assertContains(body, "## Tool trace")
      assertContains(body, "| 1 | save_plan | {\"planId\":\"week-1\"} | true | false | ok |")
      assertContains(body, "## Final state")
      val initial = body.substringAfter("## Initial state").substringBefore("## Transcript")
      assertContains(initial, "- plan `week-0`: servings 2, revision 1, recipes r-initial")
      val final = body.substringAfter("## Final state")
      for (p in record.finalState!!.plans) {
        assertContains(
          final,
          "- plan `${p.planId}`: servings ${p.servings}, revision ${p.revision}, recipes " +
            p.recipeIds.joinToString(", ") { it.value },
        )
      }
      for ((i, op) in record.finalState.ledger.withIndex()) {
        assertContains(
          final,
          "| ${i + 1} | ${op.operationId} | ${op.planId} | ${op.revision} | ${op.servings} | " +
            "${op.recipeIds.joinToString(", ") { it.value }} |",
        )
      }
    }
  }

  @Test
  fun packetsRegenerateFromAReopenedStoreOnly() {
    writeCampaign(root, plan, outcome = ::mixed).let {
      Packets.write(root, it.attempts(), tasks, seed)
    }
    val before =
      packetFiles().associate { it.name to it.readBytes() } +
        ("mapping.json" to root.resolve("packets/mapping.json").readBytes())
    root.resolve("packets").toFile().deleteRecursively()

    val reopened = CampaignStore(root)
    Packets.write(root, reopened.attempts(), tasks, seed)

    val after =
      packetFiles().associate { it.name to it.readBytes() } +
        ("mapping.json" to root.resolve("packets/mapping.json").readBytes())
    assertEquals(before.keys, after.keys)
    for ((name, bytes) in before) assertContentEquals(bytes, after.getValue(name), name)
    assertTrue(
      bodies().values.all { "- plan `week-1`: servings 4, revision 1, recipes r-one, r-two" in it }
    )
  }

  @Test
  fun regenerationKeepsExistingCaseIdsAndAppendsNewOnes() {
    fun pick(taskId: String, repeat: Int, model: ModelRole, cell: Cell) = plan.single {
      it.taskId == taskId && it.repeat == repeat && it.model == model && it.cell == cell
    }
    val allC = Cell(Tools.all, LlamaMode.CONSTRAINED)
    val sdU = Cell(Tools.state_dependent, LlamaMode.UNCONSTRAINED)
    val sdC = Cell(Tools.state_dependent, LlamaMode.CONSTRAINED)
    val first =
      listOf(
        pick("a", 1, ModelRole.candidate, allC),
        pick("a", 1, ModelRole.reference, sdU),
        pick("b", 1, ModelRole.candidate, sdC),
      )
    val store =
      writeCampaign(root, plan) {
        if (it in first) Planned.Done(humanReview(it)) else Planned.NeverStarted
      }
    assertEquals(3, Packets.write(root, store.attempts(), tasks, seed))
    val mappingBefore = Packets.mapping(root)
    val filesBefore = packetFiles().associate { it.name to it.readBytes() }

    // Same stems as two existing cases, in another task and another repeat.
    val later =
      listOf(pick("b", 1, ModelRole.candidate, allC), pick("a", 2, ModelRole.reference, sdU))
    assertEquals(later.map { it.fileStem() }, first.take(2).map { it.fileStem() })
    for (entry in later) store.begin(entry, 100 + entry.ordinal).complete(humanReview(entry))

    assertEquals(5, Packets.write(root, CampaignStore(root).attempts(), tasks, seed))

    val mappingAfter = Packets.mapping(root)
    for ((case, mapped) in mappingBefore) assertEquals(mapped, mappingAfter.getValue(case))
    assertEquals(setOf("case-0004", "case-0005"), mappingAfter.keys - mappingBefore.keys)
    assertEquals(
      later.map { Packets.recordPath(it) }.toSet(),
      (mappingAfter - mappingBefore.keys).values.map { it.path }.toSet(),
    )
    assertEquals(5, mappingAfter.values.map { it.path }.distinct().size)
    for ((name, bytes) in filesBefore) {
      assertContentEquals(bytes, root.resolve("packets").resolve(name).readBytes(), name)
    }
  }

  @Test
  fun mappingResolvesEveryCaseId() {
    val store = writeCampaign(root, plan, outcome = ::mixed)
    Packets.write(root, store.attempts(), tasks, seed)

    val mapping = Packets.mapping(root)
    assertEquals(packetFiles().map { it.name.removeSuffix(".md") }.toSet(), mapping.keys)
    for ((case, mapped) in mapping) {
      val file = root.resolve(mapped.path)
      assertTrue(file.exists(), "$case → ${mapped.path}")
      val attempt = ReportJson.decodeFromString(CampaignAttempt.serializer(), file.readText())
      assertEquals(mapped.taskId, attempt.entry.taskId)
      assertEquals(mapped.repeat, attempt.entry.repeat)
      assertEquals(mapped.model, attempt.entry.model)
      assertEquals(
        Cell(mapped.tools, LlamaMode.entries.single { it.label == mapped.grammar }),
        attempt.entry.cell,
      )
      assertEquals(AttemptStatus.HUMAN_REVIEW, attempt.record.status)
    }
    assertTrue(Files.isRegularFile(root.resolve("packets/mapping.json")))
  }

  private fun withArguments(entry: PlanEntry, arguments: JsonObject?) =
    humanReview(entry).let { it.copy(trace = it.trace.map { t -> t.copy(arguments = arguments) }) }

  @Test
  fun toolArgumentsAreNormalisedWithoutNulls() {
    val arguments = buildJsonObject {
      put("query", JsonNull)
      put("tags", JsonArray(listOf(JsonPrimitive("quick"))))
      put(
        "filter",
        buildJsonObject {
          put("a", JsonNull)
          put("b", JsonPrimitive(1))
        },
      )
      put(
        "list",
        JsonArray(
          listOf(
            buildJsonObject {
              put("x", JsonNull)
              put("y", JsonPrimitive(2))
            }
          )
        ),
      )
    }
    val store = writeCampaign(root, plan) { Planned.Done(withArguments(it, arguments)) }
    Packets.write(root, store.attempts(), tasks, seed)

    for (body in bodies().values) {
      assertFalse("null" in body.substringAfter("## Tool trace").substringBefore("## Final state"))
      assertContains(
        body,
        """| 1 | save_plan | {"tags":["quick"],"filter":{"b":1},"list":[{"y":2}]} |""",
      )
    }
  }

  @Test
  fun emptiedAndMissingArgumentsRender() {
    val store =
      writeCampaign(root, plan) {
        Planned.Done(
          withArguments(
            it,
            if (it.ordinal % 2 == 0) buildJsonObject { put("a", JsonNull) } else null,
          )
        )
      }
    Packets.write(root, store.attempts(), tasks, seed)
    val all = bodies().values.joinToString("\n")
    assertContains(all, "| 1 | save_plan | {} |")
    assertContains(all, "| 1 | save_plan | none |")
  }

  @Test
  fun regenerationRewritesBodiesAndKeepsTheMapping() {
    val store = writeCampaign(root, plan, outcome = ::mixed)
    Packets.write(root, store.attempts(), tasks, seed)
    val mappingBefore = root.resolve("packets/mapping.json").readBytes()
    val mapped = Packets.mapping(root)
    for (file in packetFiles()) file.toFile().writeText("stale")

    Packets.write(root, CampaignStore(root).attempts(), tasks, seed)

    assertContentEquals(mappingBefore, root.resolve("packets/mapping.json").readBytes())
    assertEquals(mapped, Packets.mapping(root))
    assertTrue(bodies().values.none { it == "stale" })
  }
}
