package es.wiyarmir.pizco.example.testing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * The debug launch parsing (design §4.2). These rules decide which files the app writes to and
 * whether it stops at a gate, so "malformed input raises" is the property under test: a debug build
 * that shrugged at a typo would run against the app's real files directory and answer a different
 * question from the one the death test asked.
 */
class TestLaunchTest {

  private fun parse(vararg pairs: Pair<String, String>) = TestLaunch.parse { key ->
    pairs.toMap()[key]
  }

  @Test
  fun noScriptExtraMeansTheAppRunsExactlyAsItShips() {
    assertNull(TestLaunch.parse { null })
    assertNull(parse(TestLaunch.EXTRA_CASE to "a", TestLaunch.EXTRA_STORAGE to "a"))
    assertNull(parse(TestLaunch.EXTRA_SCRIPT to " "))
  }

  @Test
  fun everyScriptNameAndBothGatesParse() {
    TestLaunch.Script.entries.forEach { script ->
      assertEquals(
        TestLaunch.Configuration(script, "a", TestLaunch.Gate.A, "ns-a"),
        parse(
          TestLaunch.EXTRA_SCRIPT to script.value,
          TestLaunch.EXTRA_CASE to "a",
          TestLaunch.EXTRA_GATE to "A",
          TestLaunch.EXTRA_STORAGE to "ns-a",
        ),
      )
    }
    assertEquals(
      TestLaunch.Gate.B,
      parse(
          TestLaunch.EXTRA_SCRIPT to "respond-only",
          TestLaunch.EXTRA_CASE to "b",
          TestLaunch.EXTRA_GATE to "B",
          TestLaunch.EXTRA_STORAGE to "b",
        )
        ?.gate,
    )
  }

  /** Step 6 launches with no gate at all; that is an absent gate, not a failure. */
  @Test
  fun anAbsentGateIsTheRetryConfiguration() {
    assertNull(
      parse(
          TestLaunch.EXTRA_SCRIPT to "call-same-request-id",
          TestLaunch.EXTRA_CASE to "a",
          TestLaunch.EXTRA_STORAGE to "a",
        )
        ?.gate
    )
  }

  @Test
  fun anUnknownScriptRaises() {
    assertFailsWith<IllegalArgumentException> {
      parse(
        TestLaunch.EXTRA_SCRIPT to "respond-twice",
        TestLaunch.EXTRA_CASE to "a",
        TestLaunch.EXTRA_STORAGE to "a",
      )
    }
  }

  @Test
  fun anUnknownGateRaises() {
    assertFailsWith<IllegalArgumentException> {
      parse(
        TestLaunch.EXTRA_SCRIPT to "respond-only",
        TestLaunch.EXTRA_CASE to "a",
        TestLaunch.EXTRA_GATE to "C",
        TestLaunch.EXTRA_STORAGE to "a",
      )
    }
  }

  @Test
  fun aScriptWithoutACaseOrANamespaceRaises() {
    assertFailsWith<IllegalArgumentException> {
      parse(TestLaunch.EXTRA_SCRIPT to "respond-only", TestLaunch.EXTRA_STORAGE to "a")
    }
    assertFailsWith<IllegalArgumentException> {
      parse(TestLaunch.EXTRA_SCRIPT to "respond-only", TestLaunch.EXTRA_CASE to "a")
    }
  }

  /** The namespace becomes a directory name under `filesDir/ns`; it must not escape it. */
  @Test
  fun aNamespaceThatIsNotOnePathSegmentRaises() {
    listOf("..", "a/b", "a b", "../../etc").forEach { storage ->
      assertFailsWith<IllegalArgumentException>("$storage must be refused") {
        parse(
          TestLaunch.EXTRA_SCRIPT to "respond-only",
          TestLaunch.EXTRA_CASE to "a",
          TestLaunch.EXTRA_STORAGE to storage,
        )
      }
    }
  }

  /**
   * The retry script must reuse the first script's `request_id`: that is what makes step 6 a retry
   * of the same operation rather than a second addition, and what gate B deduplicates.
   */
  @Test
  fun bothCallScriptsNameTheSameOperation() {
    val call = { script: TestLaunch.Script ->
      TestLaunch.steps(script).first().let { it as ScriptedStep.Respond }.response.actions.single()
    }
    val first = call(TestLaunch.Script.CallThenRespond)
    val retry = call(TestLaunch.Script.CallSameRequestId)
    assertEquals("add_item", first.toolName)
    assertEquals(first.arguments, retry.arguments)
    assertEquals(
      TestLaunch.REQUEST_ID,
      first.arguments["request_id"]?.toString()?.trim('"'),
      "the operation key the test asserts is ${TestLaunch.OPERATION_KEY}",
    )
    assertEquals(
      listOf(ScriptedStep.Respond::class),
      TestLaunch.steps(TestLaunch.Script.RespondOnly).map { it::class },
      "the relaunch script must not be able to call a tool",
    )
  }
}
