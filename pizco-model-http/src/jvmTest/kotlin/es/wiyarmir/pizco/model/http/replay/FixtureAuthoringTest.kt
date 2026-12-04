package es.wiyarmir.pizco.model.http.replay

import es.wiyarmir.pizco.model.http.RequestEncoder
import java.io.File
import kotlin.test.Ignore
import kotlin.test.Test

/**
 * Regenerates the committed synthetic fixtures from [FixtureScripts].
 *
 * Ignored by default: it writes into the source tree, and a fixture is reviewed as a committed
 * diff, not silently rewritten by every build. Run it deliberately (drop the `@Ignore`, or invoke
 * it from an IDE) after a deliberate change to the outbound request shape, then read the diff.
 *
 * The request bodies come from the real [RequestEncoder], so a synthetic fixture is a genuine
 * encoder output rather than hand-typed JSON that might never have been produced by this code.
 */
class FixtureAuthoringTest {

  @Test
  @Ignore
  fun regenerateSyntheticFixtures() {
    val dir = File(System.getProperty("fixtures.dir") ?: "fixtures")
    dir.mkdirs()
    FixtureScripts.all.forEach { script ->
      val interactions =
        script.requests.indices.map { i ->
          Interaction(
            request =
              RecordedRequest(
                method = "POST",
                path = "/v1/chat/completions",
                headers =
                  mapOf("Content-Type" to "application/json", "Accept" to "text/event-stream"),
                // Masked as the recorder masks: a committed fixture never holds image bytes.
                body = maskImageData(RequestEncoder.body(script.requests[i], script.config)),
              ),
            response = script.responses[i],
            expected = script.expected[i],
          )
        }
      val fixture =
        Fixture(
          name = script.name,
          recordedAt = RECORDED_AT,
          adapter = "openai-chat",
          server = FixtureServer(kind = "other", model = script.config.model),
          synthetic = true,
          interactions = interactions,
        )
      File(dir, "${script.name}.json")
        .writeText(FixtureJson.encodeToString(Fixture.serializer(), fixture) + "\n")
    }
  }

  private companion object {
    /** Fixed: a synthetic fixture is authored, not captured, and must not churn on every run. */
    const val RECORDED_AT = "2026-09-10T00:00:00Z"
  }
}
