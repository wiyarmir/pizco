package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import io.ktor.client.HttpClient
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest

/**
 * Replays every committed fixture through the real adapter.
 *
 * The pass is three assertions, not one: the terminal `ModelEvent` matches the expectation stored
 * beside the recording, the engine saw no request it did not recognise, and it served exactly as
 * many interactions as the fixture holds. The last two are checked against the fixture itself, so a
 * turn that silently failed before it ever reached the network cannot look like a pass.
 */
class FixtureReplayTest {

  private val fixturesDir = File(System.getProperty("fixtures.dir") ?: "fixtures")

  private val chunkings =
    listOf(
      FixtureReplayEngine.Chunking.Recorded,
      FixtureReplayEngine.Chunking.Fixed(1),
      FixtureReplayEngine.Chunking.Fixed(7),
      FixtureReplayEngine.Chunking.SplitUtf8,
    )

  @Test
  fun everyFixtureReplaysUnderEveryChunking() = runTest {
    val files = fixtures()
    assertTrue(files.isNotEmpty(), "no fixtures found in $fixturesDir")
    for (file in files) {
      val fixture = load(file)
      val script = FixtureScripts.byName.getValue(fixture.name)
      assertEquals(
        script.requests.size,
        fixture.interactions.size,
        "${file.name}: the script and the recording disagree on the number of turns",
      )
      for (chunking in chunkings) {
        val engine = FixtureReplayEngine(fixture, chunking)
        val adapter = OpenAiChatAdapter(HttpClient(engine), script.config)
        fixture.interactions.forEachIndexed { index, interaction ->
          val events = adapter.generate(script.requests[index]).toList()
          assertTerminal(
            checkNotNull(interaction.expected) { "${file.name} #$index has no expectation" },
            events.last(),
            "${file.name} [$chunking] #$index",
          )
        }
        assertEquals(emptyList(), engine.violations, "${file.name} [$chunking]")
        assertEquals(fixture.interactions.size, engine.consumed, "${file.name} [$chunking]")
      }
    }
  }

  @Test
  fun imagePartsFixtureReplays() = runTest {
    val file = File(fixturesDir, "image-parts.json")
    assertTrue(file.isFile, "missing $file")
    val fixture = load(file)
    val script = FixtureScripts.byName.getValue(fixture.name)
    val engine = FixtureReplayEngine(fixture)
    val adapter = OpenAiChatAdapter(HttpClient(engine), script.config)

    val events = adapter.generate(script.requests.single()).toList()

    assertTerminal(fixture.interactions.single().expected!!, events.last(), file.name)
    assertEquals(emptyList(), engine.violations)
    assertEquals(1, engine.consumed)
  }

  @Test
  fun alteredOutboundContextFailsWithDiff() = runTest {
    val fixture = load(File(fixturesDir, "tool-call-and-followup.json"))
    val script = FixtureScripts.byName.getValue(fixture.name)
    val engine = FixtureReplayEngine(fixture)
    val adapter = OpenAiChatAdapter(HttpClient(engine), script.config)

    adapter.generate(script.requests[0]).toList()
    // The host forgets to feed the tool result back: the second turn no longer matches the
    // conversation the fixture was recorded against.
    val followUp = script.requests[1]
    val truncated =
      followUp.copy(messages = followUp.messages.filterNot { it is Message.ToolResult })
    val events = adapter.generate(truncated).toList()

    assertIs<ModelEvent.Complete>(
      events.last(),
      "the recorded response is still served, so the adapter proceeds",
    )
    val violation = engine.violations.single()
    assertContains(violation, "tool-call-and-followup")
    assertContains(violation, "\"role\": \"tool\"", ignoreCase = false)
    assertContains(violation, "tool_call_id")
    assertContains(
      violation,
      "- ",
      message = "the missing message shows as a removed line: $violation",
    )
    assertEquals(2, engine.consumed)
  }

  @Test
  fun alteredToolSetFails() = runTest {
    val fixture = load(File(fixturesDir, "tool-call-and-followup.json"))
    val script = FixtureScripts.byName.getValue(fixture.name)
    val engine = FixtureReplayEngine(fixture)
    val adapter = OpenAiChatAdapter(HttpClient(engine), script.config)

    val renamed =
      ToolSpec(
        "lookup",
        1,
        "Search restaurants by cuisine.",
        Schema.Obj(mapOf("query" to Schema.Str())),
      )
    val request: ModelRequest = script.requests[0].copy(tools = listOf(renamed))
    adapter.generate(request).toList()

    val violation = engine.violations.single()
    assertContains(violation, "\"search\"")
    assertContains(violation, "\"lookup\"")
  }

  private fun assertTerminal(expected: ExpectedTerminal, actual: ModelEvent, where: String) {
    if (expected.failureCode != null) {
      assertEquals(
        expected.failureCode,
        assertIs<ModelEvent.Failed>(actual, where).failure.code,
        where,
      )
      return
    }
    val response = assertIs<ModelEvent.Complete>(actual, where).response
    assertEquals(
      FinishReason.valueOf(checkNotNull(expected.finishReason)),
      response.finishReason,
      where,
    )
    assertEquals(expected.toolNames, response.actions.map { it.toolName }, where)
  }

  private fun fixtures() =
    fixturesDir.listFiles { file -> file.name.endsWith(".json") }.orEmpty().sortedBy { it.name }

  private fun load(file: File) = FixtureJson.decodeFromString(Fixture.serializer(), file.readText())
}
