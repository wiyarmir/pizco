# 0006: First HTTP adapter and Swift probe

- Status: Accepted
- Date: 2026-09-10

## Context

Milestones 1 and 2 proved the runtime and the grading harness against scripted models. Nothing in
the repository had ever spoken to a real provider, and nothing had ever been read from Swift. Two
questions were therefore still open, and both of them shape the public API:

1. What does a real streaming protocol force on the `ModelAdapter` contract — in particular, how a
   model asks the user a question, and what an interrupted stream must mean.
2. What the exported Kotlin API actually looks like from Swift, before it grows further.

Milestone 2.1 answers both. It adds `pizco-model-http` (OpenAI-compatible chat completions over an
injected Ktor client, R-39), a fixture recorder and replayer that validate the *outbound* request,
a local fault server, an environment-gated live smoke, `--adapter http` in the evaluation CLI, and
an executable Swift probe whose compiler diagnostics are committed as an observation record.

The full specification is
[the milestone 2.1 design](../superpowers/specs/2026-09-10-m2-1-http-adapter-and-swift-probe-design.md).

## Decisions

### The protocol is OpenAI-compatible chat completions (R-39)

One wire format serves hosted providers and locally served small models alike (llama.cpp server,
Ollama, vLLM), which is what milestone 2.2's comparison needs. Anthropic and others are later
adapters behind the same `ModelAdapter` contract, not a generalisation of this one.

The `HttpClient` is injected and caller-owned: the adapter never closes it, never installs a plugin
and never reconfigures it. `commonMain` depends on `ktor-client-core` only — the engine is the
host's choice, `MockEngine` in common tests and CIO in the JVM ones.

The one thing the adapter does assert is on the request, not the client: it sets
`expectSuccess = false` on its own `HttpRequestBuilder`. Status handling belongs to the adapter — it
reads the error body under its own bound and produces `http_<status>` with the right `retryable`
(see the failure table below). A caller-owned client configured with `expectSuccess = true` would
otherwise make Ktor throw `ClientRequestException`/`ServerResponseException` before `execute`'s
block ever runs, and every status would arrive at the adapter's transport boundary as an opaque,
retryable `transport` failure — a 400 included. Setting it per request keeps the shared client's
configuration untouched for everything else the host does with it.

Every exception boundary in the adapter is Arrow's `catch` (ADR 0003, rule (d)), not a hand-written
`catch (e: CancellationException) { throw e }` before a broad `catch (e: Exception)`. The
hand-written filter named one fatal type and therefore swallowed the rest: an `InterruptedException`
from an injected engine became a retryable `transport` failure instead of propagating. Arrow's
filter covers `CancellationException`, `InterruptedException`, `LinkageError` and
`VirtualMachineError`, is multiplatform, and cannot drift.

### Asking the user is an adapter-owned synthetic tool (R-59)

The chat-completions wire format has no "the model wants to ask something" signal, and inferring one
from prose would make every host's control flow depend on wording. So the adapter advertises a
synthetic `ask_user` tool (`{ question: string }`, required) alongside the domain tools, always —
including when the request carries no tools at all, so a model can ask instead of guessing. A call
to it becomes `Complete(question, actions = [], FinishReason.ASK_USER)`; ordinary text is `STOP`.

The name (`OpenAiChatConfig.askUserToolName`, default `ask_user`) is **reserved**: a request whose
`tools` contain it fails with `Failed(ModelFailure("reserved_tool_name", retryable = false))`
*before any network call*, because the alternative is a silently shadowed domain tool.

The synthetic tool bypasses the core registry, so the adapter validates its arguments itself, as
strictly as `additionalProperties: false` would: exactly `{ "question": <string> }`, non-blank after
trimming, at most 2 000 characters, no extra keys. Anything else is `Complete(text, [], ERROR)` and
the engine repairs. `ask_user` mixed with any other call, or repeated, is likewise `ERROR`: a
protocol-invalid response is never turned into a half-honoured one.

### Request encoding

`instructions` becomes a leading `system` message; `Message.User` → `user`; `Message.Assistant` →
`assistant` with `content` (JSON `null` when the text is empty) and `tool_calls[]` carrying
canonical-JSON `arguments`; `Message.ToolResult` → `tool` with `tool_call_id` and a JSON string
`{"ok":true,"output":…}` or `{"ok":false,"code":…,"message":…,"retry":…}`. A `repairHint` is
appended as a trailing `system` message, `"Your previous response was invalid: <hint>. Respond
again."`.

Every `ToolSpec` is rendered through the same JSON-Schema renderer as the synthetic tool, so domain
and synthetic tools cannot drift apart. Flags are fixed: `stream: true`,
`stream_options: { include_usage: true }`, `tool_choice: "auto"`, `parallel_tool_calls: false`;
`max_tokens` only when `limits.maxOutputTokens` is set, `temperature` and `seed` only when
configured.

Credentials appear only in headers. A caller-supplied `Authorization` in `extraHeaders` **overrides**
the adapter's bearer rather than being sent alongside it (Ktor's `header()` appends; the adapter
assigns).

### Decoding is two layers, and streaming failures are binding (R-60)

`SseParser` (bytes → events) buffers partial lines and split UTF-8 sequences and is byte-chunk
agnostic; `ChatStreamAssembler` (events → `ModelEvent`) is a state machine over chunk JSON. Both are
pure Kotlin and independently tested, which is why every row below has a test that does not need a
socket.

| Situation | Result |
|---|---|
| `finish_reason = stop`, no tool calls | `Complete(text, actions = [], STOP)` |
| `finish_reason = tool_calls` (or `stop` with tool calls present), every call well-formed | one domain call → `Complete(text, [ActionRequest(id, name, args)], TOOL_CALLS)`; one `ask_user` call → `Complete(question, [], ASK_USER)`; several domain calls → `Complete(text, all calls, TOOL_CALLS)` (the engine rejects the batch and repairs); `ask_user` mixed with any other call, or repeated → `Complete(text, [], ERROR)` |
| A tool call with an empty or missing `id`, or an empty or missing `function.name` | `Complete(text, [], ERROR)` — no `ActionRequest` is constructed |
| `ask_user` arguments not exactly `{ "question": <non-blank string> }` (missing key, non-string, blank after trim, longer than 2 000 characters, or any extra property) | `Complete(text, [], ERROR)` — never `ASK_USER`, never a thrown decoder exception |
| Any tool call whose accumulated arguments are not a complete JSON object (truncated, malformed) | `Complete(text, [], ERROR)` — never an executable call from incomplete arguments |
| `finish_reason = length` | `Complete(text, [], LENGTH)` (tool-call fragments discarded) |
| `finish_reason = content_filter` or unknown | `Complete(text, [], ERROR)` |
| Body ends without `[DONE]` and without any `finish_reason` (premature EOF) | `Failed(ModelFailure("stream_truncated", retryable = true))` |
| `[DONE]` arrives with no `finish_reason` seen | `Failed(ModelFailure("stream_malformed", retryable = false))` — the server ended a stream it never finished |
| Second `finish_reason`, duplicate terminal chunk, or content/tool deltas after `finish_reason` | `Failed(ModelFailure("stream_malformed", retryable = false))`; nothing buffered is released |
| A single SSE event larger than `maxEventBytes` (default 1 MiB) or accumulated tool-call arguments larger than `maxToolArgumentBytes` (default 256 KiB) | `Failed(ModelFailure("stream_too_large", retryable = false))`; the request is cancelled. Neither the wall deadline nor `max_tokens` bounds memory against a misbehaving endpoint, so the adapter does |
| Malformed SSE event or chunk JSON | `Failed(ModelFailure("stream_malformed", retryable = false))` naming the offending payload |
| HTTP status ≥ 400 before the stream | `Failed(ModelFailure("http_<status>", retryable = status == 429 \|\| status >= 500))` with the response body's `error.message` when parseable. At most `maxEventBytes` of the error body is read — it is provider-controlled and unbounded, and a body cut short by that bound no longer parses, so the message falls back to the status line |
| Connection failure, timeout (`requestTimeout` or `limits.deadline`) | `Failed(ModelFailure("transport", retryable = true))` / `("timeout", retryable = true)` |
| Coroutine cancellation while streaming | the request is cancelled with the flow collector; no event is emitted after cancellation; the flow rethrows `CancellationException` |
| Text deltas already emitted, then a failure | the terminal event is still the `Failed` above; the adapter performs no transport retry once any event was emitted, and none before either |

`Complete` and `Failed` are mutually exclusive and terminal; the flow completes normally after
either. `usage` is `null` when the server sends no usage chunk (unknown, never zero).

Building it settled seven more cases, all of them part of R-60:

- **An incomplete trailing SSE event is discarded**, per the SSE specification ("if the file ends in
  the middle of an event … the incomplete event is not dispatched"). The parser used to flush the
  partial line, so a connection cut inside an event surfaced as `stream_malformed` — a permanent
  fault — when it is a retryable `stream_truncated`.
- **A post-finish choice with an empty delta is tolerated**, `"content": ""` included, matching the
  in-stream rule that only a non-empty `content` produces a `TextDelta`. Everything else after the
  finish reason is `stream_malformed`, and that enumeration is closed: a content or tool delta, a
  second finish reason, a duplicate terminal chunk, a second usage payload.
- **`finish_reason = tool_calls` with no calls is `ERROR`** — the server announced calls and sent
  none — while `stop` with no calls is `STOP`.
- **An unknown finish reason still counts as a finish**, so the completion precondition holds and
  the value maps to `ERROR` rather than leaving the stream unterminated.
- **Empty `arguments` (`""`) is read as `{}`.** Anything else that is not a JSON object — an array,
  a scalar, truncated text — is `ERROR`.
- **A mid-stream disconnect of a chunked body surfaces as `stream_truncated`, not `transport`.**
  Measured against a real CIO engine: whenever the client notices at all, it notices a body that
  simply stopped. Worth knowing before anyone writes a retry policy that keys off `transport`.
- **The terminal event is recorded and sent exactly once, outside the timeout scope.** Sending it
  inside `withTimeoutOrNull` produced either two terminal events (deadline lands after delivery) or
  none (deadline cuts the rendezvous `send` before delivery), depending on which side of the window
  it fell. A `TextDelta` may still be dropped by the deadline; deltas are advisory and the terminal
  `Failed("timeout")` always follows.

`generate` is a rendezvous `channelFlow`, not a plain `flow`: on Kotlin/JS Ktor runs the response
block on the engine's own dispatcher, so a plain `flow` rejects every emission with "Flow invariant
is violated". The rendezvous capacity keeps a plain flow's backpressure, so a collector that stops
listening still stops the reader at the first event it does not take.

There are **no adapter-level transport retries in 2.1**. A host that wants them wraps the adapter.

### Fixtures record below `ModelEvent`, and the outbound request is asserted (R-61)

A fixture is `Fixture { name, recordedAt, adapter, server{kind, model}, synthetic, interactions[] }`
where each `Interaction` is a `RecordedRequest` (method, path, headers, canonical-JSON body) and a
`RecordedResponse` (status, headers, `bodyBase64`, `chunkBoundaries`), plus an `expected` sidecar
(`finishReason` / `toolNames` / `failureCode`) so a replay test asserts an outcome the fixture
itself declares.

- **Sanitisation is case-insensitive and applies in both directions.** Removed from requests:
  `authorization`, `proxy-authorization`, `cookie`, `api-key`, `x-api-key`, `openai-organization`,
  `openai-project` and every caller-named header (in practice every `extraHeaders` key). Removed
  from responses: `set-cookie` and the same caller-named list. Body fields may be masked; the
  default is none, because a chat body carries only the conversation.
- **The replay engine records rather than throws.** A thrown mismatch would reach the adapter as a
  `ModelFailure` and could be swallowed by a test that expects a failure, so the engine serves the
  recorded response *even on a mismatch* and records the diff in `violations` alongside `consumed`.
  Replay tests assert `violations.isEmpty()` and `consumed == interactions.size` independently of
  what the adapter emitted — the same false-pass guard the scripted drivers use (R-47).
- **The matcher compares canonical JSON including message `content`**, which is stricter than the
  specification's enumeration of fields. Deliberate: the point of the assertion is that an obsolete
  conversation cannot be replayed, and a changed prompt is exactly that.
- **The synthetic fixtures were authored by the real encoder**, not by hand, so a committed fixture
  can never encode a request shape the adapter does not produce. Live recordings replace them under
  the same names when one exists.
- **Both engines extend `HttpClientEngineBase`.** `HttpClientEngine by delegate` looks equivalent
  and is not: `install(client)`'s default body wires the send pipeline to the engine it runs on —
  the delegate — so the wrapper's `execute` would never be called.
- **`fixtures/` is a declared task input** of `jvmTest`. Without that, editing a fixture left the
  suite `UP-TO-DATE` and the edit was never tested.
- **The recorder tees; it does not buffer to EOF.** Each chunk the delegate produces is appended to
  the capture and written straight on to the consumer *before the next read*, so the tee is never
  more than one buffer ahead and the consumer's backpressure is still the server's backpressure. A
  buffering recorder would have been wrong three ways at once: a provider that sends its finish
  chunk and `[DONE]` and then holds the connection open would stall the turn until the adapter's own
  deadline; incremental deltas would all arrive at once, so a recording run could not reproduce the
  streaming behaviour it exists to record; and the whole body would sit in memory with the parser's
  own bounds bypassed.
- **A capture ends with the consumer, not only with the body.** `RecordedResponse.complete` says
  which: `true` when the delegate closed the body, `false` when the consumer stopped first — it read
  its own terminal event, or was cancelled — while the body was still open. The tee then cancels the
  delegate channel under the request's own call context rather than leaving it draining. A partial
  capture is kept and written to the fixture, because a reviewer needs to know the recording is a
  prefix; replaying one ends the body where the capture stopped, which is exactly what the consumer
  saw. Because the capture outlives the call that made it, `FixtureRecorder.awaitCaptures()` is what
  a caller awaits before reading `interactions` or calling `toFixture` (the live smoke does, after
  closing the client — closing the client is what ends a body the consumer stopped reading).
- **Interactions are in request order.** A capture finishing is not ordered against the next
  request, so a turn whose body outlives the next turn's would otherwise be recorded second — and a
  fixture is replayed positionally, so the swap would surface as a violation diff. The recorder
  reserves the interaction's slot when `execute` is entered and the tee fills it whenever it ends. A
  slot whose tee has not finished is emitted as a placeholder: the request as sent, and an empty
  `complete = false` response. It is deliberately not a half-read body — reading a capture while its
  tee is still writing it would need a lock over coroutine-visible state, which the concurrency
  rules rule out; `awaitCaptures()` is the answer instead.
- **The capture is bounded** at `maxCaptureBytes` (4 MiB by default). Past the bound the recorder
  keeps forwarding — the consumer is never throttled by the recorder's memory budget — and marks the
  interaction `truncatedCapture`. `chunkBoundaries` index the capture, so they stop where it does.

### Faults are proven against a real socket; live runs are gated

`FaultServerTest` starts an embedded Ktor CIO server per test, bound to `127.0.0.1` on port 0 (a
wildcard bind raises the macOS "accept incoming connections" prompt, which would block an unattended
runner). Eleven cases assert the exact `ModelFailure` codes above — 429 with an error body, 500
without one, a body cut between and inside SSE events, a stalling server, malformed SSE, a duplicate
terminal chunk, a body ending without `[DONE]` with and without a finish reason, a slow drip — plus
that cancelling the collector closes the connection (the server observes the disconnect).

`LiveSmokeTest` reads `PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_MODEL` and the optional
`PIZCO_HTTP_API_KEY`. Missing configuration makes a JUnit assumption fail, which is reported as
**skipped** — never as passed. Configured, it asserts a `PONG` text round trip with at least one
`TextDelta` before the terminal event, and an `add(2,3)` tool round trip whose second turn says `5`.
Setting `PIZCO_HTTP_RECORD_DIR` writes a sanitised fixture of the run, from the `finally` so a
failing run — the one worth having — still leaves its recording; committing one is a manual,
reviewed step.

The evaluation CLI gains `--adapter scripted|http` (default `scripted`). `http` builds one
`OpenAiChatAdapter` over a CIO client that the CLI closes at exit; missing variables are a usage
error naming all three, exit 2. `driverViolations` stays empty for that adapter — there is no
scripted driver to violate anything. This is the evaluation path for milestone 2.2, not a CI gate.

### Evidence is labelled per target (R-63)

Compiling and passing mock-based tests on a target is not evidence that the target can talk to a
network, and the two are not written as if they were.

| Target | Compiles | Mock and parse tests | Network tests | Live model |
|---|---|---|---|---|
| JVM | yes | yes | yes — fault server over CIO | passed locally: Ollama, `qwen3.8:27b-mlx` |
| Android (host) | yes | yes | no | no |
| iOS (`iosArm64` compile, `iosSimulatorArm64` tests) | yes | yes | no | no |
| macOS (`macosArm64`) | yes | yes | no | no |
| JS (Node) | yes | yes | no | no |
| macOS facade consumer (`macosArm64`, ADR 0008) | yes | yes — 32 scripted consumer tests against the packaged XCFramework | yes — Ktor Darwin, local HTTP | passed: four live tests against Ollama `qwen3.8:27b-mlx` |
| iOS Simulator facade consumer (`iosSimulatorArm64`, ADR 0008) | yes | yes — the same 32 scripted tests on iPhone 16 / iOS 18.4 | yes — Ktor Darwin, local HTTP | passed: the same four live tests |
| Android emulator consumer (API 34 arm64-v8a, ADR 0009) | yes | yes — 23 scripted/UI cases against published artifacts, plus 48 JVM unit tests | yes — OkHttp, local HTTP | passed: four live tests against Ollama `qwen3.8:27b-mlx` (2026-09-15) |

The facade rows record milestone 3.1's packaged consumer evidence. The 2026-09-14 maintainer
run passed all 36 tests per destination with zero skips. Model identity, commands and result
excerpts are in [the evidence report](../evidence/2026-09-14-apple-live.md).
The Android row records milestone 3.2's packaged consumer evidence (ADR 0009): all four live
cases passed on the API 34 arm64-v8a emulator with zero skips on 2026-09-15. See the
[Android maintainer report](../evidence/2026-09-15-android-live.md) for commands and results.

These are local-server compatibility checks on macOS, iOS Simulator and Android emulator, not physical-device or embedded
inference evidence. The HTTP module's fault-server suite remains JVM-only. Embedded inference is a
different adapter and states its own evidence in
[ADR 0010](0010-embedded-inference.md); it adds no row here, and no row here covers a physical
device.

`macosArm64` was added to `pizco-core` and `pizco-testing` for this milestone (neither had
platform-specific code, so it was one line each) — the Swift probe needs it, and it joins the
matrix as extra evidence. The JS test task uses a 15-second Mocha per-test timeout, because this
module's two timing tests deliberately run on the real clock and Mocha's 2-second default is not a
statement about the code.

### The Swift probe is executable, and reports only what it observed (R-62)

`spikes/swift-probe` is a spike, not a product: a Kotlin/Native static framework `PizcoProbe`
exporting `pizco-core` and `pizco-testing` (and `arrow-core` and `kotlinx-coroutines-core`, without
which `Either` and `StateFlow` would be absent from the header and a missing export could be
mistaken for a language limitation), a spike-local `ProbeSession` wrapper with `open`/`send`/`close`,
and a Swift 6 executable that asserts a deterministic scripted result. `Direct.swift` is type-checked
separately and *not* expected to compile: its diagnostics are the artefact, committed as
`spikes/swift-probe/direct-probe.log`. There is no production facade — that is milestone 3.

Two build settings are load-bearing. The framework is linked in **release**: a debug Kotlin/Native
binary keeps unreferenced cinterop stubs, including a `platform.darwin` binding for a libSystem
symbol present in the Xcode 26.4 SDK but not in the running macOS 26.3 dyld cache, so the debug
executable dies at load with `Symbol not found: _mach_memory_info_redacted`. And `swiftc` needs
`-parse-as-library`, because a file named `main.swift` is otherwise top-level code and `@main` is
rejected. Both recur on any machine whose SDK is newer than its OS.

The executable probe also showed that exported Kotlin classes are **not `Sendable`**, so a
`ProbeResult` cannot travel through a `CheckedContinuation` or an `@Sendable` task-group closure
(`capture of 'session' with non-Sendable type 'ProbeSession' in a '@Sendable' closure`). The probe
keeps strict concurrency on and uses a `@MainActor` one-shot slot with a `CheckedContinuation<Void,
Never>` instead.

Observed from Swift, each line quoted from `direct-probe.log`:

| Construct | Diagnostic |
|---|---|
| Value class `SessionId("probe")` | `error: cannot find 'SessionId' in scope` |
| Default arguments (`ScriptedModelAdapter(steps)`) | `error: missing arguments for parameters 'identity', 'capabilities' in call` |
| Default arguments (`session.send("hi")`) | `error: missing argument for parameter 'events' in call` |
| `switch` over the seven `RunResult` subclasses | `error: switch must be exhaustive` |
| `for await` over `StateFlow` | `error: for-in loop requires 'any StateFlow' to conform to 'AsyncSequence'` |
| `StateFlow.value` | `error: cannot convert return expression of type 'Any?' to return type 'SessionSnapshot?'` |
| `fun interface` as a SAM (`EventSink { … }`) | `error: 'any EventSink' cannot be constructed because it has no accessible initializers` |
| Implementing `Tool` in Swift | `error: type 'SwiftTool' does not conform to protocol 'Tool'` |
| Calling `Tool.execute` (a context parameter) | `error: value of type 'any Tool' has no member 'execute'` |

What that adds up to: value classes do not export at all, so every signature taking one takes an
untyped `id`. Kotlin default arguments do not export — every parameter must be supplied. Sealed
hierarchies export as protocols, so a `switch` over their subclasses is never exhaustive. `Flow` and
`StateFlow` are opaque: not an `AsyncSequence`, and `value` is `Any?`. A `fun interface` is a plain
protocol, with no closure conversion. Generics erase — the notes under the `Tool` failure read
`protocol requires function 'validate(input:)' with type '(Any?) -> any ValidationResult'` — so a
Swift tool would be written against `Any?`. A function with a Kotlin context parameter does not
export at all: `Tool.execute` is simply absent from the exported protocol, which is why calling it
fails with "has no member". `suspend` functions do export, as `async throws`.

One thing came out better than expected: `Either` is usable. `try await session.open()`,
`.getOrNull()` and `.leftOrNull() as? StoreFailureConflict` all type-check; its generic arguments
erase to `Any`, which is why the left side needs a cast.

## Consequences

- Hosts get a real remote adapter with no engine imposed on them, and a question-asking model
  without a prose heuristic — at the cost of one reserved tool name.
- Every recorded provider interaction replays offline through the real decoder, and a drifted
  outbound context fails with a diff rather than passing quietly. On 2026-09-10 the live smoke
  passed against local Ollama with `qwen3.8:27b-mlx` (MLX nvfp4): streamed PONG, an `add(2, 3)`
  call, and a final answer of 5 after the tool result. `ollama-add-round-trip.json` preserves all
  three complete responses with `synthetic: false`; offline replay passes under all four
  chunkings. The five synthetic fixtures retain deterministic protocol and UTF-8 coverage.
  This proves adapter interoperability with that local server, not dinner-task quality or
  small-model reliability; those remain milestone 2.2 work.
- Network evidence covers JVM, the Swift facade on macOS and iOS Simulator, and the Android
  consumer on an API 34 emulator. Node and physical devices still have no live-network evidence.
- No transport retries means a flaky endpoint surfaces as a retryable `ModelFailure` on every turn.
  That is deliberate: a retry policy belongs where the budget and the deadline live.
- The Swift observations are the input to the milestone 3 facade: value classes, default arguments,
  sealed exhaustiveness, `Flow` and context parameters each need a deliberate export shape. Nothing
  in the runtime was changed to accommodate Swift in 2.1.
- `pizco-core` and `pizco-testing` now carry `macosArm64`, so the matrix — and CI — is one target
  wider.

## Commands

```sh
./gradlew :pizco-model-http:jvmTest
./gradlew macosArm64Test
spikes/swift-probe/run.sh
```

The probe script links the release framework, runs the executable probe (exit 0 pass, 1 assertion
failure, 2 timeout), then type-checks `Direct.swift` and rewrites `direct-probe.log`, whose first line names the
toolchain that rendered it (R-233).

The evaluation CLI with no HTTP configuration is a usage error, exit 2:

```sh
./gradlew :evaluation:run --args="--scenarios evaluation/scenarios --adapter http"
```

```
--adapter http needs PIZCO_HTTP_BASE_URL and PIZCO_HTTP_MODEL (PIZCO_HTTP_API_KEY is optional)
```

Configured, the same command and the live smoke read:

```sh
export PIZCO_HTTP_BASE_URL=http://localhost:8080/v1
export PIZCO_HTTP_MODEL=<model id>
export PIZCO_HTTP_API_KEY=<key>          # optional; local servers usually need none
export PIZCO_HTTP_RECORD_DIR=build/live  # optional; writes a sanitised fixture of the run
```
