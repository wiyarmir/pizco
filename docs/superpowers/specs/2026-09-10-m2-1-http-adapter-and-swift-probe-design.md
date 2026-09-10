# M2.1 — HTTP model adapter, protocol replay, and Swift probe

Status: approved design · 2026-09-10. Roadmap milestone 2.1; rulings R-39 (OpenAI-compatible chat
completions first) and R-45 (Swift spike alongside the first adapter). Companions:
[implementation guide](../../implementation-guide.md) §6, §7, §9; [testing strategy](../../testing-strategy.md)
Layer 2 and Layer 4; [ADR 0002](../../decisions/0002-core-execution-contract.md).

## Goal

Complete a genuine model → tool → model round trip through a real remote adapter, make every
recorded provider interaction replayable offline below `ModelEvent` with the outbound request
validated, and establish with an executable probe what the current Kotlin API looks like from Swift.

## Exit evidence (roadmap)

- A genuine model → tool → model round trip (credential-gated live smoke, visible skip when
  unconfigured).
- A captured interaction replays offline; a malformed outbound context fails the replay assertion.
- The exported API is callable from a minimal Swift probe that invokes `open`/`send` through a
  spike-local wrapper and inspects a deterministic result; observed limitations are documented.

## Decisions taken with the maintainer (2026-09-10)

| Decision | Choice |
|---|---|
| Asking the user | The adapter owns a synthetic `ask_user` tool advertised to the model alongside the domain tools; a call to it maps to `FinishReason.ASK_USER` with the question as the response text. Ordinary text maps to `STOP`; hosts never infer control flow from prose. The name is reserved: registering a domain tool named `ask_user` is rejected by the adapter at request time (`ADAPTER_UNSUPPORTED`-style failure before any call). A response that calls `ask_user` together with any other tool, or `ask_user` more than once, is protocol-invalid and yields `finishReason = ERROR` with no actions (the engine repairs). Scenario 6 will exercise this with a real model in 2.2. |
| Swift probe | An executable probe, not compile-only: a spike-local Kotlin wrapper exposes a Swift-friendly `open`/`send` over a `Session` configured with the scripted adapter and one tool; a Swift program calls it and asserts a deterministic result. Direct exports (`Session`, `Tool`, `RunResult`, `Either`, `Flow`) are probed separately and every limitation actually observed is documented. No production facade, no provider round trip. |
| Live smoke and CLI | Environment-gated live smoke (`PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_API_KEY` optional for local servers, `PIZCO_HTTP_MODEL`); missing configuration is a visible skip. The evaluation CLI gains `--adapter http`; an explicit HTTP run with missing configuration exits non-zero. The smoke is small and deterministic in its assertions; running all dinner scenarios against a model is evaluation (2.2), not a CI gate. Fixtures are recorded below `ModelEvent`, outbound requests are validated on replay, credentials never enter recordings. |
| Targets | `pizco-model-http` builds the full matrix; the Ktor `HttpClient` is injected and caller-owned. `commonTest` covers protocol parsing and assembly with `MockEngine`; the recorder, the local fault server and live checks are JVM infrastructure. Docs distinguish compile/mock coverage from platform networking evidence (only JVM has network evidence in 2.1). |
| Streaming failure semantics | Defined below; an executable tool call is never emitted from incomplete arguments. |

## 1. Module

```
pizco-model-http/                       Gradle :pizco-model-http, package es.wiyarmir.pizco.model.http
  commonMain  OpenAiChatAdapter, OpenAiChatConfig, wire model (@Serializable request/chunk types),
              SseParser (bytes → events), ChatStreamAssembler (events → ModelEvent), AskUserTool spec
  commonTest  SseParserTest, ChatStreamAssemblerTest, OpenAiChatAdapterTest (MockEngine), RequestEncodingTest
  jvmMain     FixtureRecorder (wraps an HttpClient engine, captures request + raw response bytes)
  jvmTest     FixtureReplayTest (fixtures/*.json through the real decoder), FaultServerTest (embedded server),
              LiveSmokeTest (env-gated)
  fixtures/   recorded interactions (sanitised JSON)
spikes/swift-probe/                     Kotlin/Native framework of a spike-local wrapper + Swift program + run script
evaluation                              --adapter http
```

Dependencies: `pizco-model-http` → `pizco-core`, `ktor-client-core`, `kotlinx-serialization-json`.
No engine dependency in `commonMain`; `MockEngine` in `commonTest`; `ktor-client-cio` or `okhttp`
and `ktor-server-cio` in `jvmTest` only. Versions pinned in the catalog: latest stable Ktor
compatible with Kotlin 2.4.10 and coroutines 1.11.0, verified by the build (R-23).

## 2. Adapter contract

```kotlin
public data class OpenAiChatConfig(
  val baseUrl: String,                       // e.g. https://api.openai.com/v1 or http://localhost:8080/v1
  val model: String,
  val apiKey: String? = null,                // Authorization: Bearer when present
  val extraHeaders: Map<String, String> = emptyMap(),
  val temperature: Double? = null,
  val askUserToolName: String = "ask_user",
  val requestTimeout: Duration? = null,      // adapter-level bound; GenerationLimits.deadline still applies
  val maxEventBytes: Int = 1_048_576,        // one SSE event; exceeding → stream_too_large
  val maxToolArgumentBytes: Int = 262_144,   // accumulated arguments per tool call; exceeding → stream_too_large
)

public class OpenAiChatAdapter(
  private val client: HttpClient,            // caller-owned; never closed by the adapter
  private val config: OpenAiChatConfig,
) : ModelAdapter {
  override val identity = ModelIdentity("openai-chat:${config.model}@${config.baseUrl}")
  override val capabilities = ModelCapabilities(structuredActions = true, streaming = true)
  override fun generate(request: ModelRequest): Flow<ModelEvent>
}
```

### Request encoding (`ModelRequest` → chat completions body)

- `messages`: `system` = `instructions`; `Message.User` → `user`; `Message.Assistant` → `assistant`
  with `content` (nullable when empty) and `tool_calls[]` (`id`, `type: function`,
  `function{name, arguments: <canonical JSON string>}`); `Message.ToolResult` → `tool` with
  `tool_call_id` and `content` = JSON string of `{ "ok": true, "output": … }` or
  `{ "ok": false, "code", "message", "retry" }`. `repairHint`, when set, is appended as a final
  `system` message: `"Your previous response was invalid: <hint>. Respond again."`
- `tools`: every `ToolSpec` as `{ type: function, function{ name, description, parameters:
  inputSchema.toJsonSchema() } }`, plus the synthetic `ask_user` tool
  (`{ question: string }`, required) whenever the request allows any tool; when `request.tools`
  is empty the synthetic tool is still offered so the model can ask instead of guessing.
  `tool_choice: "auto"`, `parallel_tool_calls: false`.
- `stream: true`, `stream_options: { include_usage: true }`; `max_tokens` from
  `limits.maxOutputTokens`; `temperature` when configured.
- Reserved name: if `request.tools` contains `askUserToolName`, `generate` emits
  `Failed(ModelFailure("reserved_tool_name", retryable = false))` before any network call.
- Credentials only in headers, never in the body or logs.

### Stream decoding (bytes → `ModelEvent`)

Two layers, each independently testable:

1. `SseParser`: incremental, byte-chunk agnostic. Buffers partial lines and split UTF-8 sequences,
   emits `data:` payloads, ignores comments and other fields, recognises `[DONE]`.
2. `ChatStreamAssembler`: consumes chunk JSON objects and produces `ModelEvent`s:
   - `choices[0].delta.content` → `TextDelta` immediately.
   - `choices[0].delta.tool_calls[]` fragments are accumulated per `index` (`id`, `function.name`,
     concatenated `function.arguments`); nothing is emitted for them until the stream completes.
   - `choices[0].finish_reason` is remembered; a usage-only chunk (`choices: []`, `usage{…}`)
     sets `Usage(prompt_tokens, completion_tokens)`.
   - Completion precondition: `Complete` is released only when exactly one supported
     `finish_reason` (`stop`, `tool_calls`, `length`, `content_filter`) was seen on choice index 0.
     `[DONE]` (or the body ending) after that precondition holds emits exactly one
     `Complete(ModelResponse)`; buffered tool calls are released only at that point.
   - After the first `finish_reason`: at most one usage-only chunk is accepted; any further
     `content` or `tool_calls` delta, any second `finish_reason` (identical or different), or a
     duplicate of the terminal chunk is `stream_malformed`. After `[DONE]` no further bytes are
     consumed. A chunk whose choice has `index != 0` is `stream_malformed` (`n > 1` is never
     requested).

### Finish and failure semantics (binding)

| Situation | Result |
|---|---|
| `finish_reason = stop`, no tool calls | `Complete(text, actions = [], STOP)` |
| `finish_reason = tool_calls` (or `stop` with tool calls present), every call well-formed (see below) | one domain call → `Complete(text, [ActionRequest(id, name, args)], TOOL_CALLS)`; one `ask_user` call → `Complete(question, [], ASK_USER)`; several domain calls → `Complete(text, all calls, TOOL_CALLS)` (the engine rejects the batch and repairs); `ask_user` mixed with any other call, or repeated → `Complete(text, [], ERROR)` |
| A tool call with an empty or missing `id`, or an empty or missing `function.name` | `Complete(text, [], ERROR)` — no `ActionRequest` is constructed |
| `ask_user` arguments not exactly `{ "question": <non-blank string> }` (missing key, non-string, blank after trim, longer than 2 000 characters, or any extra property) | `Complete(text, [], ERROR)` — never `ASK_USER`, never a thrown decoder exception. The synthetic tool bypasses the core registry, so the adapter validates it itself, as strictly as `additionalProperties: false` |
| Any tool call whose accumulated arguments are not a complete JSON object (truncated, malformed, empty) | `Complete(text, [], ERROR)` — never an executable call from incomplete arguments |
| `finish_reason = length` | `Complete(text, [], LENGTH)` (tool-call fragments discarded) |
| `finish_reason = content_filter` or unknown | `Complete(text, [], ERROR)` |
| Body ends without `[DONE]` and without any `finish_reason` (premature EOF) | `Failed(ModelFailure("stream_truncated", retryable = true))` |
| `[DONE]` arrives with no `finish_reason` seen | `Failed(ModelFailure("stream_malformed", retryable = false))` — the server ended a stream it never finished |
| Second `finish_reason`, duplicate terminal chunk, or content/tool deltas after `finish_reason` | `Failed(ModelFailure("stream_malformed", retryable = false))`; nothing buffered is released |
| A single SSE event larger than `maxEventBytes` (default 1 MiB) or accumulated tool-call arguments larger than `maxToolArgumentBytes` (default 256 KiB) | `Failed(ModelFailure("stream_too_large", retryable = false))`; the request is cancelled. Neither the wall deadline nor `max_tokens` bounds memory against a misbehaving endpoint, so the adapter does |
| Malformed SSE event or chunk JSON | `Failed(ModelFailure("stream_malformed", retryable = false))` with the offending payload's byte offset in the message |
| HTTP status ≥ 400 before the stream | `Failed(ModelFailure("http_<status>", retryable = status == 429 || status >= 500))` with the response body's `error.message` when parseable |
| Connection failure, timeout (`requestTimeout` or `limits.deadline`) | `Failed(ModelFailure("transport", retryable = true))` / `("timeout", retryable = true)` |
| Coroutine cancellation while streaming | the request is cancelled with the flow collector; no event is emitted after cancellation; the flow rethrows `CancellationException` |
| Text deltas already emitted, then a failure | the terminal event is still the `Failed` above; the adapter performs no transport retry once any event was emitted, and none before either in 2.1 (hosts wrap the adapter if they want retries) |

`Complete` and `Failed` are mutually exclusive and terminal; the flow completes normally after either.
`usage` is `null` when the server sends no usage chunk (unknown, never zero).

## 3. Fixtures: recorder and replayer

Fixture format (`pizco-model-http/fixtures/<name>.json`), `@Serializable`:

```json
{
  "name": "dinner-search-then-save",
  "recordedAt": "2026-09-10T10:00:00Z",
  "adapter": "openai-chat",
  "server": { "kind": "openai|llama.cpp|ollama|other", "model": "<model id>" },
  "interactions": [
    {
      "request": { "method": "POST", "path": "/chat/completions", "headers": { "content-type": "application/json" }, "body": { …canonical JSON… } },
      "response": { "status": 200, "headers": { "content-type": "text/event-stream" }, "bodyBase64": "…", "chunkBoundaries": [123, 456] }
    }
  ]
}
```

- **Recorder** (`jvmMain`): a Ktor engine wrapper (or `HttpClient` plugin) that captures each
  outbound request (headers minus `Authorization` and any header named in a redaction list; body as
  canonical JSON) and the raw response bytes with the chunk boundaries as received. Sanitisation
  is case-insensitive on header names and applies to both directions: request `Authorization`,
  `Proxy-Authorization`, `Cookie`, `api-key`, `x-api-key`, `openai-organization`, `openai-project`
  and every `OpenAiChatConfig.extraHeaders` key are removed; response `Set-Cookie` and any header in
  a configurable redaction list are removed; a configurable list of body fields may be masked
  (default none — the body carries only the conversation). Recorder tests cover a mixed-case
  `AUTHORIZATION`, a custom credential header from `extraHeaders`, and `Set-Cookie` on the response.
- **Replayer** (`jvmTest` + reusable class in `jvmMain` for the evaluation CLI later): an engine
  that serves the recorded responses in order, re-chunked either at the recorded boundaries or at
  arbitrary sizes (1 byte, 7 bytes, split inside multi-byte UTF-8), and **asserts the outbound
  request** before answering: method, path, `messages` roles and order, `tool_call_id` pairing,
  tool names and JSON-schema parameters, `stream`/`tool_choice`/`parallel_tool_calls` flags. Timestamps
  and request ids are normalised. A mismatch fails with a diff of the two canonical bodies — "a
  request mismatch must fail the fixture rather than silently accepting an obsolete conversation".
  Because a thrown mismatch would surface to the adapter as a `ModelFailure` and could be swallowed
  by a test that expects failure, the replayer also records every mismatch in a `violations` list
  and every consumed interaction; replay tests assert `violations.isEmpty()` and
  `consumed == interactions.size` independently of the adapter's output (the same false-pass guard
  the scripted drivers use).
- **Initial fixtures** (recorded from a live server by the maintainer with `--record`, sanitised,
  committed): one text-only reply, one tool call + follow-up reply, one `ask_user` call, one
  `length` truncation, one HTTP 429 error body. Until a live recording exists, the same tests run
  against **hand-authored synthetic fixtures** marked `"synthetic": true` so CI is green from the
  first commit; the live-recorded ones replace them when available.

## 4. Local fault server (JVM)

An embedded Ktor server started per test with programmable behaviours: disconnect after N bytes,
stall (no bytes for longer than `requestTimeout`), send malformed SSE, omit `[DONE]`, duplicate the
terminal chunk, return 429/500 with and without an `error` body, and slow-drip a valid stream.
Tests assert the exact `ModelFailure` codes above and that cancellation from the collector closes the
connection (server observes the client disconnect).

## 5. Live smoke (JVM, env-gated)

`LiveSmokeTest` reads `PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_MODEL`, optional `PIZCO_HTTP_API_KEY`.
Absent → JUnit assumption failure, reported as skipped (never passes). Present → three small,
deterministic assertions against a real server:

1. Text round trip: "Reply with exactly the word PONG." → `Complete` with `STOP`, text contains `PONG`.
2. Tool round trip: one tool `add(a:int,b:int)`; "Use the add tool to add 2 and 3, then tell me the
   result." → first response `TOOL_CALLS` with `add{a:2,b:3}` (order-insensitive on arguments); after
   feeding the result `5`, second response `STOP` with text containing `5`.
3. Streaming: at least one `TextDelta` precedes `Complete` in (1).

Each live run can also `--record` a fixture into a temp directory; committing it is a manual,
reviewed step.

## 6. Evaluation CLI: `--adapter http`

`Main.kt` gains `--adapter scripted|http` (default `scripted`). `http` builds `OpenAiChatAdapter`
from the three environment variables with a caller-owned CIO client (closed by the CLI at exit);
missing variables → usage error, exit 2, message naming the variables. `ScenarioAdapters` for `http`
returns the same adapter for every scenario; driver violations do not apply (no scripted driver), so
`driverViolations` stays empty. This is the evaluation path for 2.2, not a CI gate.

## 7. Swift probe (`spikes/swift-probe`)

- `pizco-core` and `pizco-testing` gain the `macosArm64()` target (they contain no
  platform-specific code; `macosArm64Test` joins the matrix as extra evidence). A Kotlin/Native
  module `spikes/swift-probe/kotlin` with targets `macosArm64` (the executable route, run natively on
  the macOS runner) and `iosSimulatorArm64` (link-only in 2.1) produces a static framework
  `PizcoProbe` whose `binaries.framework { export(project(":pizco-core")); export(project(":pizco-testing")) }`
  (with `api` dependencies) exports the direct API, so a missing export configuration can never be
  mistaken for a Kotlin/Swift limitation. It contains a
  spike-local wrapper — **not** a production facade:
  ```kotlin
  class ProbeSession {                       // wraps Session + ScriptedModelAdapter + one echo-style tool
    fun open(callback: (String?) -> Unit)    // error string or null
    fun send(text: String, callback: (ProbeResult) -> Unit)
    fun close()                              // cancels the wrapper-owned MainScope
  }
  data class ProbeResult(val kind: String, val text: String, val toolCalls: Int)
  ```
  Callbacks run on the main queue via `MainScope()`; the wrapper is the only thing Swift is expected
  to use comfortably.
- A Swift program `spikes/swift-probe/swift/main.swift` (Swift 6) with an **async entry point**
  (`@main struct Probe { static func main() async }`) that bridges each callback with
  `withCheckedContinuation`, races it against a 10-second timeout `Task`, and never blocks the main
  queue (a main-thread `DispatchSemaphore.wait` would deadlock the `MainScope` callbacks). It creates
  `ProbeSession`, awaits `open`, sends "hi", asserts `ProbeResult(kind = "completed", text = "Done!",
  toolCalls = 1)`, calls `close()` on the wrapper (cancels its owned scope), and exits 0 on success,
  1 on assertion failure, 2 on timeout. It also
  references direct exports in a separate compile unit (`Direct.swift`): instantiate `SessionId`,
  read `RunResult` subclasses, attempt to implement `Tool`, touch `Either`/`Flow`-typed members —
  each in an `#if PROBE_DIRECT` block so the executable probe stays green while the direct probe's
  compiler output is captured as evidence.
- `spikes/swift-probe/run.sh`: `./gradlew :spikes:swift-probe:kotlin:linkDebugFrameworkMacosArm64`
  (or the simulator variant) then `swiftc` against the framework, runs the binary, and separately
  compiles `Direct.swift` capturing diagnostics to `spikes/swift-probe/direct-probe.log`. CI runs
  the executable probe on the self-hosted macOS runner; the direct-probe log is committed as the
  observation record.
- Findings ADR (0006): which signatures are unusable or awkward from Swift as observed — expected:
  `context(Raise<…>)` functions do not export; `suspend` functions export as completion handlers only
  with `Throwable` errors; `Either` and Arrow types are opaque; sealed hierarchies lose exhaustiveness;
  `Flow` is opaque; value classes box. Only observed items go in.

## 8. Documentation

- ADR 0006 "First HTTP adapter and Swift probe": protocol choice, `ask_user` encoding and reserved
  name, streaming failure table, fixture format and replay assertions, target-support table (compile
  vs. mock vs. network evidence per target), live smoke gating, Swift observations.
- Rulings: R-59 (`ask_user` adapter-owned synthetic tool), R-60 (streaming failure semantics; no
  adapter-level transport retries in 2.1), R-61 (fixture format, request validation, sanitisation),
  R-62 (Swift probe scope: executable wrapper probe + direct-export observation, no facade), R-63
  (target matrix and evidence labels); R-45 → `implemented`.
- README: module list, HTTP adapter usage snippet (compiled in a test), env variables, `--adapter http`.
- Roadmap: 2.1 row done pending merge; exact commands.

## Acceptance criteria

- Common tests: SSE parsing across chunk boundaries and split UTF-8; assembly of fragmented tool
  arguments; every row of the finish/failure table has a test; `ask_user` mapping, mixing and
  reserved-name rejection; request encoding round-trips a transcript with paired tool results and a
  repair hint; usage null when absent.
- JVM: replay of every committed fixture through the real decoder; a deliberately altered outbound
  context (different tool set, missing tool result) fails the request assertion with a diff; fault
  server cases produce the specified `ModelFailure` codes; cancellation closes the connection.
- Live smoke skipped visibly without configuration; passes against a configured server (maintainer
  runs it; the report records server kind and model).
- Evaluation CLI `--adapter http` errors with exit 2 when unconfigured; with configuration it runs a
  named scenario (not asserted in CI).
- Swift probe executable passes on the macOS runner; `direct-probe.log` committed; ADR 0006 lists
  only observed limitations.
- Malformed-call cases (empty id/name, invalid `ask_user` arguments, extra properties), completion
  preconditions (`[DONE]` without finish reason, duplicate terminal chunk, deltas after finish,
  conflicting finish reasons, usage-only chunk accepted once) and size bounds each have an exact test.
- Replay tests assert `violations.isEmpty()` and all interactions consumed, independent of adapter
  output. Recorder tests cover case-insensitive and custom credential headers and `Set-Cookie`.
- Full matrix (now including `macosArm64Test` for core and testing) green; `examples/` and
  `evaluation` scenario suite unchanged in outcome.

## Out of scope

Anthropic or other protocols; automatic transport retries; a production Swift facade or
XCFramework distribution (M3); browser proxy; local inference; running all dinner scenarios live
(2.2); `completedActions` retention (separate ruling).
