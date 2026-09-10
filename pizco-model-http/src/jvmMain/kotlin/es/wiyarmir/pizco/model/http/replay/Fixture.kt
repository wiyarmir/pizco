package es.wiyarmir.pizco.model.http.replay

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * One recorded conversation with a chat-completions server, replayable offline.
 *
 * A fixture is the whole exchange, not a single call: [interactions] are consumed in order, so a
 * tool call and the follow-up turn that carries its result live in the same file. Fixtures marked
 * [synthetic] were authored by running the real request encoder over a scripted transcript instead
 * of being captured from a live server; they exist so the replay suite is green before anyone holds
 * a credential, and a live recording replaces them under the same name.
 */
@Serializable
public data class Fixture(
  val name: String,
  val recordedAt: String,
  val adapter: String,
  val server: FixtureServer,
  val synthetic: Boolean = false,
  val interactions: List<Interaction>,
)

@Serializable public data class FixtureServer(val kind: String, val model: String)

@Serializable
public data class Interaction(
  val request: RecordedRequest,
  val response: RecordedResponse,
  /** What the adapter is expected to produce for this interaction, asserted by the replay tests. */
  val expected: ExpectedTerminal? = null,
)

@Serializable
public data class RecordedRequest(
  val method: String,
  val path: String,
  val headers: Map<String, String>,
  val body: JsonObject,
)

/**
 * @property bodyBase64 the raw response bytes, base64-encoded: an SSE body is not valid JSON and
 *   must survive byte for byte, including its line endings.
 * @property chunkBoundaries cumulative byte offsets at which the recorder observed a read boundary;
 *   the last entry is the end of the capture. A replay may honour them or re-chunk at will.
 * @property complete whether the recorder saw the body close. `false` means the consumer stopped
 *   first — it reached its own terminal event, or was cancelled — while the body was still open, so
 *   the capture is a prefix of what the server would have sent. A replay of it ends the body where
 *   the capture stopped, which is exactly what the consumer saw.
 * @property truncatedCapture whether the recorder's capture bound was reached. The consumer still
 *   received every byte; the recording holds only the first bounded prefix of them.
 */
@Serializable
public data class RecordedResponse(
  val status: Int,
  val headers: Map<String, String>,
  val bodyBase64: String,
  val chunkBoundaries: List<Int>,
  val complete: Boolean = true,
  val truncatedCapture: Boolean = false,
)

/** The terminal `ModelEvent` a replay of one interaction must produce. */
@Serializable
public data class ExpectedTerminal(
  val finishReason: String? = null,
  val toolNames: List<String> = emptyList(),
  val failureCode: String? = null,
)

/**
 * The encoder for fixture files: pretty-printed so a committed fixture reviews as a diff, and
 * `encodeDefaults` on so `synthetic` and empty lists are visible in the file rather than implied.
 */
public val FixtureJson: Json = Json {
  prettyPrint = true
  encodeDefaults = true
  ignoreUnknownKeys = false
  explicitNulls = true
}
