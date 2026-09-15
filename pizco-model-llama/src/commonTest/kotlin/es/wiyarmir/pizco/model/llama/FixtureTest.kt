package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.ActionId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * Replays every committed fixture on every target. The files are the shared contract: Task 3's JVM
 * and Android adapter and Task 7's Apple bridge replay these same bytes.
 */
class FixtureTest {

  private fun group(name: String): List<Pair<String, String>> =
    generatedFixtures[name].orEmpty().also {
      assertTrue(it.isNotEmpty(), "no fixtures under fixtures/$name")
    }

  @Test
  fun preparedRequestsMatchTheirFixtures() {
    group("prepare").forEach { (file, text) ->
      val fixture = fixtureJson.decodeFromString(PrepareFixture.serializer(), text)
      val prepared =
        LlamaProtocol.prepare(fixture.input.request.toModelRequest(), fixture.input.constrained)

      assertEquals(fixture.expected.messages, prepared.messages, file)
      assertEquals(fixture.expected.grammar, prepared.grammar, file)
      assertEquals(fixture.expected.maxOutputTokens, prepared.maxOutputTokens, file)
      assertEquals(fixture.expected.remainingMillis?.milliseconds, prepared.remaining, file)
      assertEquals(fixture.expected.unenforced, prepared.unenforced, file)
    }
  }

  @Test
  fun decodedOutputsMatchTheirFixtures() {
    group("decode").forEach { (file, text) ->
      val fixture = fixtureJson.decodeFromString(DecodeFixture.serializer(), text)
      val ids = fixture.input.actionIds.iterator()
      val request =
        FixtureRequest(
            instructions = "decode fixture",
            tools = fixture.input.tools.map(::toolSpecNamed),
          )
          .toModelRequest()

      val result =
        LlamaProtocol.decode(
          output = fixture.input.output,
          request = request,
          stoppedOnLength = fixture.input.stoppedOnLength,
          actionIds = { ActionId(ids.next()) },
        )

      when (fixture.expected.kind) {
        "response" -> {
          val response = (result as? DecodeResult.Response)?.response
          assertEquals(fixture.expected.response, response, file)
        }
        "invalid" -> assertEquals(DecodeResult.Invalid(fixture.expected.reason!!), result, file)
        "truncated" -> assertEquals(DecodeResult.Truncated(fixture.expected.reason!!), result, file)
        else -> throw IllegalArgumentException("$file: unknown expected kind")
      }
    }
  }

  @Test
  fun extractedDeltasMatchTheirFixtures() {
    group("extract").forEach { (file, text) ->
      val fixture = fixtureJson.decodeFromString(ExtractFixture.serializer(), text)
      val extractor = LlamaProtocol.Extractor()

      assertEquals(
        fixture.expected.emissions,
        fixture.input.chunks.map { extractor.feed(it) },
        file,
      )
      assertEquals(fixture.expected.finish, extractor.finish(), file)
    }
  }

  @Test
  fun everyFixtureNameMatchesItsFileName() {
    listOf("prepare", "decode", "extract").forEach { dir ->
      group(dir).forEach { (file, text) ->
        val name =
          when (dir) {
            "prepare" -> fixtureJson.decodeFromString(PrepareFixture.serializer(), text).name
            "decode" -> fixtureJson.decodeFromString(DecodeFixture.serializer(), text).name
            else -> fixtureJson.decodeFromString(ExtractFixture.serializer(), text).name
          }
        assertEquals(file.removeSuffix(".json"), name, "$dir/$file")
      }
    }
  }
}
