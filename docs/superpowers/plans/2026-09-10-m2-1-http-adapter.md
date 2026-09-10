# M2.1 — HTTP Adapter, Protocol Replay, Swift Probe Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship `pizco-model-http` (OpenAI-compatible chat completions over an injected Ktor client, streaming SSE, tool calls, adapter-owned `ask_user`), a fixture recorder/replayer that validates outbound requests, a JVM fault server and env-gated live smoke, `--adapter http` in the evaluation CLI, and an executable Swift probe with a committed direct-export observation log.

**Architecture:** Two independently testable decoding layers (`SseParser` bytes → events; `ChatStreamAssembler` events → `ModelEvent`) behind `OpenAiChatAdapter`, whose request encoder maps the core message model to the wire format and adds the synthetic `ask_user` tool. Recording and replay wrap the Ktor engine so the real decoder is exercised offline. The Swift probe is a spike-local Kotlin/Native framework exporting core plus testing, driven by an async Swift executable. Core changes are limited to adding the `macosArm64` target.

**Tech Stack:** Kotlin 2.4.10 KMP, Ktor 3.5.2 (`ktor-client-core`, `ktor-client-content-negotiation` not required — bodies are hand-encoded JSON; `ktor-client-mock` in commonTest; `ktor-client-cio` + `ktor-server-cio` in jvmTest), kotlinx.serialization 1.11.0, coroutines 1.11.0, Arrow (existing), Swift 6.3 / Xcode 26.4 on the self-hosted macOS runner.

**Spec:** `docs/superpowers/specs/2026-09-10-m2-1-http-adapter-and-swift-probe-design.md` (binding; the "Finish and failure semantics" table and "Acceptance criteria" are the definition of done). Working agreements: `AGENTS.md`.

## Global Constraints

- New module `:pizco-model-http` (dir `pizco-model-http`, package `es.wiyarmir.pizco.model.http`), KMP `explicitApi()`, targets `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `js(IR){nodejs()}`; `commonMain` depends on `:pizco-core` (api), `ktor-client-core`, `kotlinx-serialization-json`; never a Ktor engine in `commonMain`. The `HttpClient` is injected and never closed by the adapter.
- `pizco-core` and `pizco-testing` change only by adding `macosArm64()` (Task 7). No other core changes; a core gap is a finding, not a silent fix.
- Every row of the spec's finish/failure table is a test. An executable tool call is never emitted from incomplete or invalid arguments. `Complete` and `Failed` are mutually exclusive and terminal.
- The synthetic tool name defaults to `ask_user`; a domain tool with that name is rejected before any network call.
- Credentials appear only in request headers; recordings are sanitised case-insensitively (spec §3).
- No adapter-level transport retries in 2.1.
- Every module applies ktfmt Google style; conventional commits; no AI attribution trailers; never publish a command not run.
- Verification: after Tasks 1–5 `./gradlew ktfmtCheck :pizco-model-http:jvmTest` while iterating and `./gradlew ktfmtCheck jvmTest :evaluation:test` before each commit; the full matrix (`testAndroidHostTest iosSimulatorArm64Test jsNodeTest`, plus `macosArm64Test` once Task 7 adds it) after Tasks 4, 7 and 8.

---

## File structure

```
gradle/libs.versions.toml                 + ktor = "3.5.2"; ktor-client-core, ktor-client-mock, ktor-client-cio, ktor-server-core, ktor-server-cio
settings.gradle.kts                       + ":pizco-model-http", ":spikes:swift-probe:kotlin"
.github/workflows/ci.yml                  + macOS test step, Swift probe step
pizco-model-http/build.gradle.kts
pizco-model-http/src/commonMain/kotlin/es/wiyarmir/pizco/model/http/
  OpenAiChatConfig.kt      config data class + validation
  Wire.kt                  @Serializable request body types and chunk types (lenient Json instance for chunks)
  SseParser.kt             incremental SSE parser
  ChatStreamAssembler.kt   chunk → ModelEvent state machine incl. AskUser handling and bounds
  RequestEncoder.kt        ModelRequest → JSON body; AskUserTool spec
  OpenAiChatAdapter.kt     ModelAdapter over HttpClient; failure mapping; cancellation
pizco-model-http/src/commonTest/.../SseParserTest.kt ChatStreamAssemblerTest.kt RequestEncoderTest.kt OpenAiChatAdapterTest.kt
pizco-model-http/src/jvmMain/.../replay/Fixture.kt (format) FixtureRecorder.kt FixtureReplayEngine.kt RequestMatcher.kt
pizco-model-http/src/jvmTest/.../FixtureReplayTest.kt FixtureRecorderTest.kt FaultServerTest.kt LiveSmokeTest.kt
pizco-model-http/fixtures/*.json
evaluation/src/main/.../Main.kt (+ --adapter), evaluation/src/test/.../MainTest.kt
spikes/swift-probe/kotlin/build.gradle.kts, src/commonMain/.../ProbeSession.kt
spikes/swift-probe/swift/main.swift, Direct.swift, run.sh, direct-probe.log
docs/decisions/0006-http-adapter-and-swift-probe.md, rulings.md (R-59…R-63, R-45), README.md, roadmap.md
```

---

### Task 1: Module scaffold, catalog, SSE parser

**Files:** `gradle/libs.versions.toml`, `settings.gradle.kts`, `pizco-model-http/build.gradle.kts`, `src/commonMain/.../OpenAiChatConfig.kt`, `SseParser.kt`; tests `SseParserTest.kt`, `OpenAiChatConfigTest.kt`.

**Produces:**
```kotlin
public data class OpenAiChatConfig(
  val baseUrl: String, val model: String, val apiKey: String? = null,
  val extraHeaders: Map<String, String> = emptyMap(), val temperature: Double? = null,
  val askUserToolName: String = "ask_user", val requestTimeout: Duration? = null,
  val maxEventBytes: Int = 1_048_576, val maxToolArgumentBytes: Int = 262_144,
) { init { require(baseUrl.isNotBlank()); require(model.isNotBlank()); require(askUserToolName.matches(Regex("[a-zA-Z0-9_-]{1,64}"))); require(maxEventBytes > 0); require(maxToolArgumentBytes > 0) } }

/** Incremental server-sent-events parser. Feed byte chunks of any size; collect events. */
public class SseParser(private val maxEventBytes: Int) {
  public sealed interface Event { public data class Data(val payload: String) : Event; public data object Done : Event }
  /** Returns the events completed by this chunk. */
  public fun feed(bytes: ByteArray): List<Event>
  /** Signals end of stream; returns any trailing complete event; `pending` reports unterminated bytes. */
  public fun finish(): List<Event>
  public val pendingBytes: Int
  public class EventTooLarge(limit: Int) : IllegalStateException("SSE event exceeds $limit bytes")
}
```

**Rules:** byte-level buffering: accumulate raw bytes; split on `\n`, tolerating `\r\n`; decode a line to UTF-8 only once it is complete (so a multi-byte character split across chunks is never mangled); an event is a run of lines terminated by a blank line; only `data:` fields matter (multi-line `data:` joined with `\n`); `data: [DONE]` → `Done`; comments (`:`) and `event:`/`id:`/`retry:` ignored; if the buffered bytes of one event exceed `maxEventBytes` throw `EventTooLarge` (the adapter maps it). `finish()` flushes an event that lacks a trailing blank line.

**Tests (`SseParserTest`):** `assemblesEventsAcrossArbitraryChunkSizes` (one fixed byte string fed at sizes 1, 2, 3, 7, 64, all → identical events), `splitUtf8CharacterAcrossChunksIsIntact` (a payload with `"é"` and `"🍝"` split mid-sequence), `crlfLineEndings`, `multiLineDataJoined`, `commentsAndOtherFieldsIgnored`, `doneRecognised`, `oversizedEventThrows`, `finishFlushesUnterminatedEvent`, `pendingBytesReportsPartialLine`. `OpenAiChatConfigTest`: blanks and bad tool names rejected.

**Build:** `pizco-model-http/build.gradle.kts` mirrors `pizco-testing`'s plus `macosArm64()`; `commonMain.dependencies { api(project(":pizco-core")); implementation(libs.ktor.client.core); implementation(libs.kotlinx.serialization.json) }`; `commonTest { implementation(kotlin("test")); implementation(libs.kotlinx.coroutines.test); implementation(libs.ktor.client.mock); implementation(project(":pizco-testing")) }`; `jvmTest { implementation(libs.ktor.client.cio); implementation(libs.ktor.server.core); implementation(libs.ktor.server.cio) }`. Android namespace `es.wiyarmir.pizco.model.http`.

- [ ] Commit: `feat(http): pizco-model-http scaffold, config and incremental SSE parser`

---

### Task 2: Wire model and stream assembler (the failure table)

**Files:** `Wire.kt`, `ChatStreamAssembler.kt`; test `ChatStreamAssemblerTest.kt`.

**Produces:**
```kotlin
// Wire.kt — chunk side (lenient Json: ignoreUnknownKeys = true, isLenient = false, explicitNulls = false)
@Serializable internal data class ChatChunk(val id: String? = null, val choices: List<ChunkChoice> = emptyList(), val usage: WireUsage? = null)
@Serializable internal data class ChunkChoice(val index: Int = 0, val delta: ChunkDelta = ChunkDelta(), @SerialName("finish_reason") val finishReason: String? = null)
@Serializable internal data class ChunkDelta(val content: String? = null, @SerialName("tool_calls") val toolCalls: List<ChunkToolCall> = emptyList())
@Serializable internal data class ChunkToolCall(val index: Int, val id: String? = null, val function: ChunkFunction? = null)
@Serializable internal data class ChunkFunction(val name: String? = null, val arguments: String? = null)
@Serializable internal data class WireUsage(@SerialName("prompt_tokens") val promptTokens: Int? = null, @SerialName("completion_tokens") val completionTokens: Int? = null)

public sealed interface AssemblerOutcome {
  public data class Events(val events: List<ModelEvent>) : AssemblerOutcome   // zero or more TextDelta, at most one terminal
}
public class ChatStreamAssembler(private val askUserToolName: String, private val maxToolArgumentBytes: Int) {
  /** Feed one SSE data payload. Returns TextDeltas to emit now; a terminal event once, when [SseParser.Event.Done] or [end] establishes completion. */
  public fun onData(payload: String): List<ModelEvent>
  public fun onDone(): List<ModelEvent>
  /** Body ended without [DONE]. */
  public fun onEnd(): List<ModelEvent>
  public val terminated: Boolean
}
```

**Rules (spec table, binding):** finish reason accepted once (`stop|tool_calls|length|content_filter`); choice `index != 0` → `stream_malformed`; content/tool deltas or a second finish reason after the first → `stream_malformed`; at most one usage-only chunk after finish; chunk JSON that fails to decode → `stream_malformed` with byte offset/ordinal in the message; accumulated arguments per tool index over `maxToolArgumentBytes` → `stream_too_large`; on `onDone()` without finish → `stream_malformed`; on `onEnd()` without finish → `stream_truncated` (retryable); on `onEnd()` with finish → same as `onDone()`. Completion: `length` → `LENGTH` (tool fragments discarded); `content_filter`/unknown → `ERROR`; `stop` with no calls → `STOP`; with calls (either `stop` or `tool_calls`): each call needs non-empty `id`, non-empty `function.name`, and arguments that parse to a `JsonObject` (empty string → `{}` is NOT accepted: treat empty as `{}` only when the schema allows no required properties? No — the adapter cannot know; empty arguments string is accepted as `{}` because the OpenAI protocol emits `""` for zero-argument tools; document it) — any violation → `ERROR`, no actions. `ask_user`: exactly one call and no others; arguments exactly `{"question": <non-blank string ≤ 2000 chars>}` with no extra keys → `Complete(question, [], ASK_USER)`; otherwise `ERROR`. Several domain calls → all returned as actions with `TOOL_CALLS` (engine rejects). Failed events: `ModelEvent.Failed(ModelFailure(code, message, retryable))` with codes `stream_malformed` (false), `stream_truncated` (true), `stream_too_large` (false). After any terminal event, further input is ignored and `terminated == true`.

**Tests (`ChatStreamAssemblerTest`, one per table row plus):** `textOnlyStop`, `singleToolCallFragmentedArguments` (arguments split into 5 fragments, id and name in the first), `emptyArgumentsBecomeEmptyObject`, `severalDomainCallsAreAllReturned`, `askUserMapsToAskUser`, `askUserMixedWithDomainCallIsError`, `askUserTwiceIsError`, `askUserMissingQuestionIsError`, `askUserNonStringQuestionIsError`, `askUserBlankQuestionIsError`, `askUserExtraPropertyIsError`, `askUserTooLongIsError`, `emptyToolIdIsError`, `emptyToolNameIsError`, `truncatedArgumentsAreError`, `lengthDiscardsToolFragments`, `contentFilterIsError`, `unknownFinishReasonIsError`, `doneWithoutFinishIsMalformed`, `endWithoutFinishIsTruncatedRetryable`, `secondFinishReasonIsMalformed`, `duplicateTerminalChunkIsMalformed`, `deltaAfterFinishIsMalformed`, `usageOnlyChunkAcceptedOnce`, `secondUsageChunkIsMalformed`, `usageNullWhenAbsent`, `choiceIndexNonZeroIsMalformed`, `malformedChunkJsonIsMalformedWithOrdinal`, `oversizedArgumentsAreTooLarge`, `inputAfterTerminalIsIgnored`, `textDeltasEmittedImmediately`.

- [ ] Commit: `feat(http): chat completions stream assembler with binding finish and failure semantics`

---

### Task 3: Request encoder and adapter over an injected client

**Files:** `RequestEncoder.kt`, `OpenAiChatAdapter.kt` (+ `Wire.kt` request types); tests `RequestEncoderTest.kt`, `OpenAiChatAdapterTest.kt` (MockEngine).

**Produces:**
```kotlin
internal object RequestEncoder {
  fun body(request: ModelRequest, config: OpenAiChatConfig): JsonObject       // spec §2 "Request encoding"
  fun askUserToolSpec(name: String): JsonObject                                // { type: function, function{ name, description, parameters: {type: object, properties:{question:{type:string}}, required:[question], additionalProperties:false } } }
}
public class OpenAiChatAdapter(private val client: HttpClient, private val config: OpenAiChatConfig) : ModelAdapter
```

**Rules:** `generate` is `flow { }`: (1) reserved-name check → `Failed("reserved_tool_name")` and return; (2) POST `${baseUrl.trimEnd('/')}/chat/completions` with `Content-Type: application/json`, `Accept: text/event-stream`, `Authorization: Bearer <apiKey>` when set, `extraHeaders`; body = `RequestEncoder.body`; wrap the whole call in `withTimeoutOrNull(min(config.requestTimeout, limits.deadline))` when either is set → on timeout `Failed("timeout", retryable = true)`; (3) status ≥ 400 → read body, try `error.message` → `Failed("http_<status>", retryable = status == 429 || status >= 500)`; (4) stream: `client.prepareRequest{...}.execute { response -> val channel = response.bodyAsChannel(); loop readAvailable into a buffer → parser.feed → for each Data payload assembler.onData → emit; Done → assembler.onDone → emit; on channel end → parser.finish then assembler.onEnd }`; `EventTooLarge` → `Failed("stream_too_large")`; IO exceptions → `Failed("transport", retryable = true)`; `CancellationException` rethrown (never converted); after a terminal event, stop reading (return from `execute`). Never emit after a terminal. `identity = ModelIdentity("openai-chat:${model}@${baseUrl}")`. Tool-result content encoding and repair-hint message per spec.

**Tests:** `RequestEncoderTest`: `roundTripsTranscriptWithPairedToolResults` (system, user, assistant with tool_calls, tool message with `tool_call_id`, canonical arguments string), `repairHintAppendedAsSystem`, `askUserAlwaysOffered` (also when `request.tools` empty), `flagsAndLimits` (`stream`, `stream_options.include_usage`, `tool_choice: auto`, `parallel_tool_calls: false`, `max_tokens`, `temperature` only when set), `toolResultSuccessAndFailureContent`. `OpenAiChatAdapterTest` (MockEngine serving SSE bodies as `ByteReadChannel`, chunked via a helper): `textRoundTrip`, `toolCallRoundTrip`, `askUserRoundTrip`, `reservedToolNameFailsBeforeNetwork` (MockEngine asserts zero requests), `http429IsRetryableWithErrorMessage`, `http500Retryable`, `http400NotRetryable`, `prematureEofIsTruncated`, `malformedSseIsMalformed`, `cancellationStopsStreamAndRethrows` (collect with `take(1)` on a slow mock stream then cancel; assert `CancellationException`, no further events), `timeoutFromDeadline` (MockEngine delays; `limits.deadline = 50ms` → `Failed("timeout")`), `neverClosesInjectedClient`, `headersCarryCredentialsBodyDoesNot`.

**Verify:** full matrix after this task (commonMain of a new module).

- [ ] Commit: `feat(http): OpenAiChatAdapter over an injected Ktor client`

---

### Task 4: Fixture format, recorder, replayer, synthetic fixtures

**Files:** `src/jvmMain/.../replay/Fixture.kt`, `FixtureRecorder.kt`, `FixtureReplayEngine.kt`, `RequestMatcher.kt`; `pizco-model-http/fixtures/*.json`; tests `FixtureReplayTest.kt`, `FixtureRecorderTest.kt`.

**Produces:**
```kotlin
@Serializable public data class Fixture(val name: String, val recordedAt: String, val adapter: String, val server: FixtureServer, val synthetic: Boolean = false, val interactions: List<Interaction>)
@Serializable public data class FixtureServer(val kind: String, val model: String)
@Serializable public data class Interaction(val request: RecordedRequest, val response: RecordedResponse)
@Serializable public data class RecordedRequest(val method: String, val path: String, val headers: Map<String, String>, val body: JsonObject)
@Serializable public data class RecordedResponse(val status: Int, val headers: Map<String, String>, val bodyBase64: String, val chunkBoundaries: List<Int>)

/** Wraps a real engine; captures sanitised interactions in order. */
public class FixtureRecorder(delegate: HttpClientEngine, private val redactHeaders: Set<String> = emptySet(), private val maskBodyFields: Set<String> = emptySet()) : HttpClientEngine by delegate { public fun toFixture(name, serverKind, model): Fixture }
/** Serves a fixture's responses in order; validates each outbound request; never throws on mismatch — records it. */
public class FixtureReplayEngine(private val fixture: Fixture, private val chunking: Chunking = Chunking.Recorded) : HttpClientEngine {
  public sealed interface Chunking { object Recorded; data class Fixed(val bytes: Int); object SplitUtf8 }
  public val violations: List<String>; public val consumed: Int
}
internal object RequestMatcher { fun diff(expected: RecordedRequest, actual: RecordedRequest): String? }  // null when equivalent
```

**Rules:** sanitisation per spec §3 (case-insensitive header names; request `authorization`, `proxy-authorization`, `cookie`, `api-key`, `x-api-key`, `openai-organization`, `openai-project`, all `extraHeaders` keys passed via `redactHeaders`; response `set-cookie` and `redactHeaders`). Matcher compares method, path, and canonical bodies after normalising: drop `metadata`/`user` fields if present, ignore key order (canonical JSON), compare `messages` roles/order/`tool_call_id`s/tool names/arguments, `tools[].function.name` + `parameters`, `stream`, `tool_choice`, `parallel_tool_calls`; produces a unified diff of the two canonical pretty-printed bodies on mismatch. On a mismatch the replay engine still serves the recorded response (so the adapter proceeds) but appends to `violations`. Fixture files hand-authored for 2.1 (`synthetic: true`): `text-only.json`, `tool-call-and-followup.json` (two interactions), `ask-user.json`, `length-truncation.json`, `http-429.json`; each body is a valid chat completions request the encoder produces for a small scripted transcript (write the fixture by running the encoder in a test and committing the output — a `FixtureAuthoringTest` marked `@Ignore` that regenerates them on demand is acceptable).

**Tests:** `FixtureReplayTest`: for every file in `fixtures/` (dir from a system property set in the build like `scenarios.dir`), replay through a real `OpenAiChatAdapter` + `HttpClient(FixtureReplayEngine)` with recorded, 1-byte, 7-byte and split-UTF-8 chunking → identical `ModelEvent` terminal per interaction, `violations.isEmpty()`, `consumed == interactions.size`; `alteredOutboundContextFailsWithDiff` (same fixture, but the test removes a tool result from the transcript → `violations.single()` contains a diff mentioning the missing `tool` message; assert independently of the adapter result); `alteredToolSetFails`. `FixtureRecorderTest` (MockEngine as delegate): captures request/response, mixed-case `AUTHORIZATION` removed, custom `X-Secret` from `redactHeaders` removed, response `Set-Cookie` removed, body unchanged, chunk boundaries recorded, round-trips through `PizcoJson` (with `encodeDefaults` as appropriate).

- [ ] Commit: `feat(http): fixture recorder and replay engine with outbound request validation`

---

### Task 5: Fault server, live smoke, evaluation CLI `--adapter http`

**Files:** `src/jvmTest/.../FaultServerTest.kt`, `LiveSmokeTest.kt`; `evaluation/src/main/.../Main.kt`, `evaluation/build.gradle.kts` (dependency on `:pizco-model-http` and `ktor-client-cio`), `evaluation/src/test/.../MainTest.kt`.

**Rules:**
- `FaultServerTest`: embedded `ktor-server-cio` on an ephemeral port, one route `/v1/chat/completions` whose behaviour is selected per test: `disconnectAfterBytes(n)`, `stallForever`, `malformedSse`, `omitDone`, `duplicateTerminal`, `status(429, body)`, `status(500, none)`, `slowDrip(validStream, delayPerChunk)`. Assert exact `ModelFailure` codes/retryable per the spec table, `Complete` for slow-drip, and for cancellation: start collecting, cancel after the first `TextDelta`, assert the server observes the client disconnect (a `CompletableDeferred` completed in the route's `finally`).
- `LiveSmokeTest`: reads `PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_MODEL`, optional `PIZCO_HTTP_API_KEY`; when the first two are absent → `Assumptions.assumeTrue(false, "PIZCO_HTTP_* not set")` (JUnit 5; if the module uses kotlin-test on JVM with JUnit 5 platform, use `org.junit.jupiter.api.Assumptions` — add `junit-jupiter-api` to jvmTest if needed) so it shows as skipped; otherwise the three assertions of spec §5 with a caller-owned CIO client closed in `finally`; `PIZCO_HTTP_RECORD_DIR` set → also wrap the engine in `FixtureRecorder` and write `<dir>/live-<timestamp>.json`.
- CLI: `--adapter scripted|http` (default scripted). `http` → read the three env vars; missing required → print the variable names, exit 2; else `OpenAiChatAdapter(HttpClient(CIO), config)` shared across scenarios, closed at exit; `ScenarioAdapters { adapter }`. Update usage text. `MainTest`: `parseArgs` accepts `--adapter http`; unknown adapter value is a usage error; `httpAdapterWithoutEnvExitsTwo` (call the internal `buildAdapter(env: Map<String,String>)` with an empty map and assert the usage-error result rather than exiting).

- [ ] Commit: `feat(http): local fault server tests, env-gated live smoke, evaluation --adapter http`

---

### Task 6: Swift probe

**Files:** `pizco-core/build.gradle.kts`, `pizco-testing/build.gradle.kts` (+ `macosArm64()`), `settings.gradle.kts` (+ `:spikes:swift-probe:kotlin`), `spikes/swift-probe/kotlin/build.gradle.kts`, `src/commonMain/kotlin/es/wiyarmir/pizco/spike/ProbeSession.kt`, `spikes/swift-probe/swift/main.swift`, `Direct.swift`, `run.sh`, `direct-probe.log`, `.github/workflows/ci.yml`.

**Rules:**
- `macosArm64()` added to core and testing; run `./gradlew macosArm64Test` (both modules) and add it to CI after the iOS step.
- Spike module: targets `macosArm64()` and `iosSimulatorArm64()`; `binaries.framework("PizcoProbe") { isStatic = true; export(project(":pizco-core")); export(project(":pizco-testing")) }`; `commonMain.dependencies { api(project(":pizco-core")); api(project(":pizco-testing")) }`.
- `ProbeSession` (spec §7): `open(callback: (String?) -> Unit)`, `send(text, callback: (ProbeResult) -> Unit)`, `close()`; internally `Session(SessionId("probe"), SessionConfig(ScriptedModelAdapter(listOf(call("echo", {"text":"hi"}), text("Done!"))), ToolRegistry.build { add(echoTool()) }, "probe"))`; `MainScope()` launching `open()`/`send()` and invoking callbacks on the main dispatcher; `ProbeResult(kind: String, text: String, toolCalls: Int)` where `toolCalls` counts `ActionStarted` events via an `EventSink`.
- `main.swift`: `@main struct Probe { static func main() async }`; `withCheckedContinuation` bridges; a `Task` timeout of 10 s via `withThrowingTaskGroup` race; asserts `kind == "completed"`, `text == "Done!"`, `toolCalls == 1`; exit codes 0/1/2; calls `close()`.
- `Direct.swift` (compiled separately, diagnostics captured, never required to compile): create `SessionId`, `SessionConfig` with a `ScriptedModelAdapter`, attempt `session.open()`/`send` directly (suspend → completion handler), switch over `RunResult` subclasses, attempt to implement `Tool` (context parameter), read a `Flow`/`Either`-typed member.
- `run.sh`: builds `linkDebugFrameworkMacosArm64`, compiles `main.swift` with `swiftc -F <framework dir> -framework PizcoProbe`, runs it, then compiles `Direct.swift` with `-typecheck` capturing stderr to `direct-probe.log` (exit status ignored for this step; the log is the artefact). CI step runs `spikes/swift-probe/run.sh` on the self-hosted runner. Commit the generated `direct-probe.log`.
- Findings for ADR 0006 (Task 7) come from the log: list only what appears there.

- [ ] Commit: `feat(spike): executable Swift probe over a spike-local wrapper; macOS targets for core and testing`

---

### Task 7: Docs, rulings, README, roadmap, PR

**Files:** `docs/decisions/0006-http-adapter-and-swift-probe.md`, `docs/decisions/rulings.md`, `README.md`, `docs/roadmap.md`.

**Rules:** ADR 0006 sections per spec §8, including the target-evidence table (per target: compiles / mock-tested / network-tested, with only JVM network-tested), the streaming failure table verbatim, the fixture format, live-smoke gating, and Swift observations quoted from `direct-probe.log`. Rulings R-59…R-63 as spec §8; R-45 → `implemented`. README: module, usage snippet compiled in a test (`ReadmeHttpExampleTest` in `pizco-model-http` commonTest using MockEngine), env variables, `--adapter http`, `spikes/swift-probe/run.sh`. Roadmap: 2.1 row done pending merge with exact commands. Findings log in this plan filled.

- [ ] Commit: `docs: ADR 0006, rulings R-59…R-63, README and roadmap for milestone 2.1`
- [ ] Final: full matrix incl. `macosArm64Test` + `:evaluation:test` + `spikes/swift-probe/run.sh` green; PR #6 body refreshed with per-target counts; `gh pr ready 6`. No PR replies.

## Findings log (filled during execution)

| Task | Observation | Decision |
|---|---|---|
| 1 | `:pizco-model-http:macosArm64Test` could not resolve `:pizco-core` for `macos_arm64`: neither core nor testing declared the target, which the plan had scheduled for Task 6. Ktor 3.5.2 itself publishes the target | Pull `macosArm64()` forward to Task 1 (one line in each build file, no source change) so the module tests on every target it declares |
| 2 | The spec's finish table does not cover `finish_reason = tool_calls` with no calls, an unknown finish reason, or an empty `arguments` string | `tool_calls` with no calls → `ERROR` (the server announced calls and sent none); an unknown finish reason counts as *a* finish and maps to `ERROR`; `""` arguments → `{}`. Each pinned by its own test and recorded in R-60 |
| 2 | Rejecting *every* post-finish choice made a server that sends a trailing empty delta look malformed | Tolerate a no-op post-finish choice (index 0, empty delta — `content: ""` included — no finish reason); everything else after the finish stays `stream_malformed`, and that enumeration is closed (R-60) |
| 3 | The prescribed `flow { }` shape is green on JVM/Android/iOS/macOS and red on Node: Ktor runs the `execute` block on the engine's dispatcher, so `Flow invariant is violated` turned 11 of 18 JS tests into `Failed("transport")` | Land `channelFlow { … }.buffer(Channel.RENDEZVOUS)`: `send` is legal from any coroutine and rendezvous keeps a plain flow's backpressure. Recorded in R-60 |
| 3 | Sending the terminal event inside `withTimeoutOrNull` yields two terminal events when the deadline lands after delivery and none when it cuts the rendezvous `send` before delivery | Record the terminal event during the timed section and send it once afterwards; a `TextDelta` may still be lost to the deadline, which is harmless (R-60) |
| 4 | Editing a fixture left `:pizco-model-http:jvmTest` `UP-TO-DATE`, so the edit was never tested | Declare `fixtures/` as a task input alongside the `fixtures.dir` system property (R-61) |
| 4 | `HttpClientEngine by delegate` never sees a request: `install(client)`'s default body wires the send pipeline to the engine it runs on — the delegate | Both the recorder and the replay engine extend `HttpClientEngineBase` and forward `config`/`dispatcher`/`supportedCapabilities` (R-61) |
| 5 | A mid-stream disconnect of a chunked body could not be provoked deterministically against CIO — channel cancel, short content length and throwing from the handler each split between `stream_truncated` and `timeout` — and never surfaced as `transport` | Express the same client-observable condition deterministically (write n bytes, end the body) and record the observation rather than encode a flaky abort in a test (R-60) |
| 5 | `SseParser.finish()` flushed a partial trailing `data:` line, so a connection cut inside an event was reported as `stream_malformed` (permanent) instead of `stream_truncated` (retryable) | Discard the incomplete trailing event per the SSE specification; `pendingBytes` still reports the bytes of the event in progress (R-60) |
| 5 | `:pizco-model-http:jsNodeTest` failed on Mocha's 2-second per-test default, deterministically, because this module's two timing tests deliberately run on the real clock | Set `useMocha { timeout = "15s" }` for the module rather than shortening tests whose margins are the point (R-63) |
| 6 | The debug `PizcoProbe` framework links but the executable dies at load: `Symbol not found: _mach_memory_info_redacted`, a libSystem symbol in the Xcode 26.4 SDK but not in the macOS 26.3 dyld cache. A debug Kotlin/Native binary keeps unreferenced cinterop stubs | Link the release framework in `run.sh`, with the diagnosis in its header comment (R-62) |
| 6 | `export(project(":pizco-core"))` alone left `Either` and `StateFlow` out of the header, where a missing export would have read as a language limitation | Export `arrow-core` and `kotlinx-coroutines-core` too (as `api` dependencies of the spike) before recording any Swift finding (R-62) |
| 6 | Exported Kotlin classes are not `Sendable`, so `ProbeResult` cannot cross a `CheckedContinuation` or an `@Sendable` closure under Swift 6 strict concurrency | Keep strict concurrency on and use a `@MainActor` one-shot slot with `CheckedContinuation<Void, Never>`; record the limitation (R-62) |
| CI | `cancellationStopsStreamAndRethrows` flaked on iOS (push run green, pull_request run red on 57f3ab6): virtual-time drip vs real engine dispatcher | second chunk gated behind a latch the test never releases |
