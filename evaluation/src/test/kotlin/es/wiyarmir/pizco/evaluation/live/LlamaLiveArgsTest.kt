package es.wiyarmir.pizco.evaluation.live

import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The `live --adapter llama` flags of design §6.1, the task partition the held-out procedure needs,
 * and `compare --dimension mode`.
 */
class LlamaLiveArgsTest {

  private fun parsed(vararg argv: String): LiveArgs =
    (parseLiveArgs(argv.toList()) as LiveParseResult.Parsed).args

  private fun invalid(vararg argv: String): String =
    (parseLiveArgs(argv.toList()) as LiveParseResult.Invalid).message

  @Test
  fun parsesTheLlamaAdapterModeAndSeedBase() {
    val args =
      parsed(
        "--tasks",
        "evaluation/tasks",
        "--adapter",
        "llama",
        "--model",
        "/models/Qwen3-1.7B-Q4_K_M.gguf",
        "--mode",
        "constrained",
        "--variant",
        "all",
        "--seed-base",
        "9000",
        "--out",
        "reports/set",
      )

    assertEquals(LiveAdapter.LLAMA, args.adapter)
    assertEquals(LlamaMode.CONSTRAINED, args.mode)
    assertEquals("/models/Qwen3-1.7B-Q4_K_M.gguf", args.model)
    assertEquals(9000, args.seedBase)
    assertEquals(Paths.get("reports/set"), args.out)
  }

  @Test
  fun theUnconstrainedModeIsItsOwnValue() {
    val args =
      parsed(
        "--tasks",
        "t",
        "--adapter",
        "llama",
        "--model",
        "m.gguf",
        "--mode",
        "unconstrained",
        "--variant",
        "all",
        "--out",
        "o",
      )

    assertEquals(LlamaMode.UNCONSTRAINED, args.mode)
    assertEquals(false, args.mode!!.constrained)
  }

  @Test
  fun theHttpAdapterIsTheDefaultAndHasNoMode() {
    val args = parsed("--tasks", "t", "--model", "qwen", "--variant", "all", "--out", "o")

    assertEquals(LiveAdapter.HTTP, args.adapter)
    assertNull(args.mode)
    assertEquals(TaskPartition.ALL, args.partition)
  }

  @Test
  fun llamaWithoutAModelPathIsAUsageError() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--adapter",
        "llama",
        "--mode",
        "constrained",
        "--variant",
        "all",
        "--out",
        "o",
      )

    assertContains(message, "--model")
  }

  @Test
  fun aMissingModelFileIsExitTwo() {
    val tasks = createTempDirectory("pizco-llama-tasks")
    val out = createTempDirectory("pizco-llama-out")
    tasks.resolve("t.json").writeText(TASK)

    val code =
      runLive(
        listOf(
          "--tasks",
          "$tasks",
          "--adapter",
          "llama",
          "--model",
          "${out.resolve("absent.gguf")}",
          "--mode",
          "constrained",
          "--variant",
          "all",
          "--out",
          "$out",
        ),
        emptyMap(),
      )

    assertEquals(2, code, "a model path that is not a readable file is a usage error, not a crash")
  }

  @Test
  fun llamaWithoutAModeIsAUsageError() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--adapter",
        "llama",
        "--model",
        "m.gguf",
        "--variant",
        "all",
        "--out",
        "o",
      )

    assertContains(message, "--mode")
  }

  @Test
  fun aModeWithoutTheLlamaAdapterIsAUsageError() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--model",
        "qwen",
        "--mode",
        "constrained",
        "--variant",
        "all",
        "--out",
        "o",
      )

    assertContains(message, "--mode")
    assertContains(message, "llama")
  }

  @Test
  fun theBaselineVariantHasNoLlamaAdapter() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--adapter",
        "llama",
        "--model",
        "m.gguf",
        "--mode",
        "constrained",
        "--variant",
        "baseline",
        "--out",
        "o",
      )

    assertContains(message, "baseline")
  }

  @Test
  fun anUnknownModeIsAUsageErrorNamingBothValues() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--adapter",
        "llama",
        "--model",
        "m.gguf",
        "--mode",
        "loose",
        "--variant",
        "all",
        "--out",
        "o",
      )

    assertContains(message, "loose")
    assertContains(message, "constrained")
    assertContains(message, "unconstrained")
  }

  @Test
  fun anUnknownAdapterIsAUsageErrorNamingBothValues() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--adapter",
        "psychic",
        "--model",
        "m",
        "--variant",
        "all",
        "--out",
        "o",
      )

    assertContains(message, "psychic")
    assertContains(message, "llama")
  }

  @Test
  fun theHeldOutPartitionAndTaskSelectionParse() {
    val args =
      parsed(
        "--tasks",
        "t",
        "--model",
        "qwen",
        "--variant",
        "all",
        "--out",
        "o",
        "--partition",
        "held-out",
        "--only",
        "beef-wellington-and-duck",
        "--only",
        "denied-party-week",
      )

    assertEquals(TaskPartition.HELD_OUT, args.partition)
    assertEquals(setOf("beef-wellington-and-duck", "denied-party-week"), args.only)
  }

  @Test
  fun anUnknownPartitionIsAUsageError() {
    val message =
      invalid(
        "--tasks",
        "t",
        "--model",
        "q",
        "--variant",
        "all",
        "--out",
        "o",
        "--partition",
        "secret",
      )

    assertContains(message, "secret")
    assertContains(message, "development")
  }

  @Test
  fun anUnknownTaskIdIsExitTwoRatherThanAnEmptyRunSet() {
    val tasks = createTempDirectory("pizco-llama-tasks")
    val out = createTempDirectory("pizco-llama-out")
    tasks.resolve("t.json").writeText(TASK)

    assertEquals(
      2,
      runLive(
        listOf(
          "--tasks",
          "$tasks",
          "--variant",
          "baseline",
          "--out",
          "$out",
          "--only",
          "no-such-task",
        ),
        emptyMap(),
      ),
    )
  }

  @Test
  fun compareAcceptsTheModeDimension() {
    val parsed =
      parseCompareArgs(listOf("--dimension", "mode", "--sets", "a", "b", "--out", "c.md"))
        as CompareParseResult.Parsed

    assertEquals(CompareDimension.mode, parsed.args.dimension)
  }

  @Test
  fun anUnknownDimensionNamesTheModeDimensionToo() {
    val invalid =
      parseCompareArgs(listOf("--dimension", "vibes", "--sets", "a", "b", "--out", "c.md"))
        as CompareParseResult.Invalid

    assertContains(invalid.message, "mode")
  }

  // ---- the seed schedule ---------------------------------------------------------------------

  @Test
  fun theStableHashIsDeterministicAndIndependentOfTheJvm() {
    // Recorded values, not `String.hashCode()`: the schedule must reproduce on any runtime, and
    // these constants are what makes a re-run of the same corpus comparable to a committed one.
    assertEquals(0x186B72, stableHash("quick-vegetarian-week"))
    assertEquals(0x3B90C6, stableHash("denied-party-week"))
    assertEquals(0x1C9DC5, stableHash(""))
    assertEquals(stableHash("t1"), stableHash("t1"))
  }

  @Test
  fun theStableHashIsBoundedSoASeedNeverOverflows() {
    val ids = listOf("", "t1", "quick-vegetarian-week", "lost-ack-vegetarian", "x".repeat(500))

    for (id in ids) {
      val hash = stableHash(id)
      assertTrue(hash in 0 until (1 shl 24), "$id hashed to $hash")
    }
  }

  @Test
  fun theSeedIsTheTaskAndTheRepeatTogether() {
    val one = llamaSeed(seedBase = 1000, taskId = "t1", attemptIndex = 0)
    val two = llamaSeed(seedBase = 1000, taskId = "t1", attemptIndex = 1)
    val other = llamaSeed(seedBase = 1000, taskId = "t2", attemptIndex = 0)

    assertEquals(1000 + stableHash("t1"), one)
    assertEquals(one + 1, two)
    assertTrue(one != other, "two tasks in the same repeat do not share a seed")
  }

  private companion object {
    val TASK =
      """
      {
        "id": "sample-baseline",
        "version": 1,
        "catalogue": "recipes-v1",
        "category": "straightforward",
        "baseline": {
          "planId": "week-1",
          "tags": ["vegetarian"],
          "maxPrepMinutes": 30,
          "count": 3,
          "servings": 2
        },
        "conversation": [{ "user": "Plan three vegetarian dinners for two." }],
        "expected": { "outcome": "completed" }
      }
      """
        .trimIndent()
  }
}
