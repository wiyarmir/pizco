# Milestone 3.3 — Embedded inference, process-death recovery, physical devices

Status: design approved in conversation with the maintainer on 2026-09-15; implementation plan
follows under `docs/superpowers/plans/`. Roadmap row **3.3**, strategy step 5 (second half).

## Goal

Run the reference example on two named physical devices with inference embedded in the app
process, through the existing adapter contract; record device measurements; and produce the first
evidence that a session survives death of its process, labelled separately from the session
recreation evidence milestones 3.1 and 3.2 produced. Core gains no mobile concept and no new
mechanism. Everything the engine needs sits in an optional module and in the host applications.

## Exit evidence (roadmap)

"Embedded inference on named devices through `Adapters.host`; process-death recovery evidence;
physical-device runs. Device measurements recorded; process-death recovery claimed only here."

## Decisions taken with the maintainer (2026-09-15)

- **Engine: llama.cpp on both devices**, after an iPhone-first feasibility spike that chooses the
  shared GGUF. One model, one quantization, one template, one action protocol across platforms.
  Apple Foundation Models is not available on the iPhone 13 mini regardless of iOS version.
  Platform-native engines are later, additional integrations.
- **Layout: shared Kotlin protocol, native execution outside it.** `pizco-model-llama` holds the
  request preparation, action envelope, schema-to-grammar conversion and response decoding, with no
  native dependency in common code. Android reaches the engine through JNI; Swift through a
  `PizcoLlama` target over `Adapters.host`; the desktop JVM through the same shim. The Apple facade
  exports the protocol as a narrow string bridge inside the existing `Pizco.xcframework`, with
  deliberate header additions; a second Kotlin framework was rejected because it would duplicate
  core and the Kotlin runtime.
- **llama.cpp applies the pinned chat template.** Kotlin prepares role/content messages and action
  instructions; no second template renderer. What `llama_chat_apply_template` renders for the
  pinned model, how tool results are represented, the generation prefix and Qwen's thinking mode
  are spike findings, pinned identically in both comparison modes.
- **Process-death evidence** comes from a killable app on each platform: the existing Android
  example plus a new minimal SwiftUI example, driven from a separate process, killed externally at
  two precise gates, relaunched over the same files, and asserted against durable domain evidence.
  Scripted inference drives these tests; the model plays no part.
- **Evaluation:** the desktop corpus (20 tasks × 2 modes × 3 repeats) on the Mac with the same GGUF,
  labelled desktop model-quality evidence; four shared scenarios × 2 modes × 3 repeats on each
  phone; measurements defined term by term. Three repeats are initial evidence, not a reliability
  claim. The held-out partition runs after the implementation is frozen and is reported separately.
- **Design review of the spec (PR #10):** four corrections grounded in core's contracts: history
  reconstruction cannot recover a persisted question's finish reason, so all actionless assistant
  history is canonical `respond`; invalid envelopes repair through core's budgeted loop as
  `LENGTH`/`ERROR` completions and `Failed` is reserved for engine failures; a send during
  `RECOVERY_REQUIRED` is `invalid_resume` before generation, which the death test asserts instead of
  `unresolved_write`; lifetime high-water marks are separated from current post-close memory. No
  store product is published; the file store stays app-owned.
- **Conditions attached to the engine decision:** the engine stays optional and outside core;
  engine revision, model checksum, quantization, template, sampling, context and backend are
  pinned; constrained and unconstrained actions are compared with otherwise identical settings;
  grammar compliance is graded apart from tool selection and domain effect; cancellation must stop
  native decoding and release resources, not merely abandon the waiter.

## 1. Sequencing

1. **Spike** `spikes/llama-ios/`: a signed, app-hosted XCTest target run on the iPhone 13 mini,
   consuming the upstream llama.cpp XCFramework at a pinned build (SwiftPM `binaryTarget` with URL
   and checksum). It loads each candidate, prints the rendered prompt for a fixed multi-turn
   conversation (system, user, assistant call, tool result, user), runs one grammar-constrained
   round trip through the envelope, cancels a generation during prompt processing and during
   decoding, and records: fresh-process model load, native first token, decode rate, peak physical
   footprint, footprint after close and after three load-close cycles. Candidates: Qwen3-1.7B
   Q4_K_M, Qwen3-1.7B Q6_K, Qwen3-4B Q4_K_M as the upper-bound experiment. Context 4096. The log is
   committed like `spikes/swift-probe/direct-probe.log`.
2. **Model ruling** (`rulings.md`): GGUF file, SHA-256, quantization, template identity and the
   spike's rendering findings (tool-result representation, generation prefix, thinking mode),
   sampling (temperature, top-p, seed policy), context size, backend per host (Metal on Apple
   hosts, CPU on Android). Nothing below is tested against a model before this ruling exists.
3. **Build order:** protocol module → C shim and JVM binding → evaluation mode and desktop run →
   Android binding, durable repository, app changes, death-test module → iOS app, `PizcoLlama`,
   XCUITest → device scripts and device runs → records.

Hidden complexity discovered in any step upgrades that step's plan task; it does not change the
architecture without a ruling.

## 2. `pizco-model-llama`: the shared protocol

Kotlin Multiplatform module. `commonMain` depends on `pizco-core` and kotlinx.serialization only.
Targets: `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `js` (protocol tests
only). `maven-publish` like `pizco-model-http`. `explicitApi()`.

### 2.1 Action envelope

One action per model turn, an adapter restriction and not a core one. The model's whole output is
one JSON object:

```json
{"action": "respond",  "text": "…"}
{"action": "call",     "tool": "<name>", "arguments": { … }}
{"action": "ask_user", "question": "…"}
```

Decoding: `respond` → `ModelResponse(text, finishReason = STOP)`; `call` →
`ModelResponse("", [ActionRequest(id, tool, arguments)], TOOL_CALLS)` with an adapter-minted
`ActionId`; `ask_user` → `ModelResponse(question, finishReason = ASK_USER)`.

Invalid output is repairable through core's existing, budgeted repair loop, never through an
adapter-local retry. Core repairs only a `Complete` response whose finish reason is `LENGTH` or
`ERROR` (`protocolViolationReason`); a `ModelEvent.Failed` ends the run with `model_error` and no
repair. The adapter therefore maps:

| Output | Emitted | Core behaviour |
|---|---|---|
| Complete, valid envelope | `Complete(response)` | normal |
| Native stop on `maxOutputTokens` before a complete envelope | `Complete(ModelResponse("", finishReason = LENGTH))` | repair, hint `truncated` |
| Complete output that is not exactly one valid envelope (trailing text, unknown `action`, a `call` naming a tool outside the request's tool list, malformed JSON) | `Complete(ModelResponse("", finishReason = ERROR))` and the decode reason on the adapter's diagnostics | repair, within the repair budget |
| Engine failure (busy, context overflow, deadline, native error) | `Failed(ModelFailure(code, …))` | terminal, `model_error` |

Envelope text never becomes a user-visible `TextDelta`. Reports and tests distinguish repairable
envelope violations from terminal engine failures (§6.2). An end-to-end test drives a real core
`Session` with a scripted engine that returns a malformed envelope and asserts `RepairRequested`,
the second request's `repairHint`, and the repair budget's exhaustion path.

### 2.2 Request preparation

```kotlin
public data class ChatMessage(val role: String, val content: String)   // system | user | assistant | tool
public data class PreparedRequest(
  val messages: List<ChatMessage>,
  val grammar: String?,                 // null in unconstrained mode
  val maxOutputTokens: Int?,
  val remaining: Duration?,             // core's deadline as a remaining duration; the binding converts it to a host monotonic deadline
  val unenforced: List<UnenforcedConstraint>,   // see §2.3
)
public object LlamaProtocol {
  public fun prepare(request: ModelRequest, constrained: Boolean): PreparedRequest
  public fun decode(output: String, request: ModelRequest): DecodeResult   // Response(ModelResponse) | Invalid(reason)
}
```

The system message is core's `instructions`, then the envelope rules, then each tool as
`name`, `description` and `Schema.toJsonSchema()` rendered as compact JSON. `repairHint`, when set,
is appended to the system message for that turn only.

History reconstruction, in order of `request.messages`:

| Core message | Rendered |
|---|---|
| `Message.User(text)` | `user`: text |
| `Message.Assistant(text, actions = [])` | `assistant`: the `respond` envelope for `text` — the canonical form for **every** actionless assistant message, questions included (see below) |
| `Message.Assistant(text, actions = [a])` | `assistant`: the `call` envelope for `a` (core guarantees at most one because this adapter emits at most one) |
| `Message.ToolResult(actionId, toolName, outcome)` | `tool`: `{"tool": toolName, "call_id": actionId, "result": <output>}` or `{"tool", "call_id", "error": {"code", "message", "retry"}}` |
| The user's answer to a question | `user`: the answer, exactly as core supplies it |

Core persists an `ASK_USER` response as `Message.Assistant(text, [])` before it finishes the run
(`TurnEngine`), so after a reopen a question and a plain reply with the same text are
indistinguishable in `ModelRequest.messages`. `prepare(request)` is stateless and does not infer
the old finish reason from wording or adapter memory: all actionless assistant history renders as
`respond`, and the system message tells the model that its earlier questions appear in that form.
No persisted metadata is added. A fixture is recorded from an actual ASK_USER → reopen → send
sequence through core.

`call_id` correlates a result to its call: the `ActionId` minted at decode time is the same value
core carries in `Message.Assistant.actions[0].id` and `Message.ToolResult.actionId`. The
`tool` role is the intended representation; if the spike shows the pinned template does not render
it, the ruling names the fallback (a `user`-role message with a fixed prefix), applied by
`LlamaProtocol.prepare` on every host so both comparison modes and all three hosts render one
prompt.

### 2.3 Grammar

`GrammarBuilder.build(tools: List<ToolSpec>): Grammar(text: String, unenforced: List<UnenforcedConstraint>)`
produces GBNF for the envelope. The `call` branch is a disjunction over the allowed tools, each
coupling its literal name to its own arguments grammar; an empty tool set yields an envelope with no
`call` branch. Object grammars emit properties in declaration order, required ones mandatory,
optional ones as optional members, no additional properties; `Nullable` adds a `null` alternative;
`Str` with `enum` becomes a literal disjunction; strings are the JSON string grammar with escapes.

Enforced: kind of every node, object membership and required keys, `enum`, `Nullable`.
Not enforced (listed in `unenforced` and in the module README): `minLength`, `maxLength`,
`minimum`, `maximum`, `minItems`, `maxItems`. Core's `SchemaValidator` remains the authority for
all of them; grammar narrows steering, never safety. Unconstrained mode is the same
`PreparedRequest` with `grammar = null`; nothing else differs.

Tests: each grammar fixture is parsed by llama.cpp's own parser (through the JVM shim) and then
tested against representative outputs it must accept and outputs it must reject (wrong tool name,
missing required key, extra key, wrong type, unescaped quote, empty tool set with a `call`).

### 2.4 Streaming

`LlamaProtocol.Extractor` performs shared incremental extraction of `respond.text`: a small state
machine fed token text, which recognises the prefix `{"action":"respond","text":"` (whitespace
tolerant), decodes JSON escapes and split UTF-8 sequences as they complete, and yields user-visible
deltas only from inside that string. Any other envelope yields nothing until the terminal decode;
no tool is ever dispatched from a partial envelope. The adapter advertises
`ModelCapabilities(structuredActions = true, streaming = true)` only if the extractor's fixture
suite passes on every target; otherwise `streaming = false` is advertised and the record says so.
Native first-token time and first-visible-output time are recorded separately (§6.3).

### 2.5 Fixtures and targets

`pizco-model-llama/fixtures/*.json`: core request → expected prepared messages, grammar text and
unenforced list; raw output → expected decoded response or `Invalid(reason)`; extractor input
token sequences → expected delta sequence. Multi-turn fixtures cover: call then result then final
respond; tool failure with `ADJUST_ARGUMENTS`; ask_user then answer then call; repair turn with
`repairHint`; two consecutive user messages; an empty tool set. The same fixtures run on `jvm`,
`iosSimulatorArm64`, `macosArm64` and `jsNodeTest`.

## 3. Engine bindings

### 3.1 One native implementation

`pizco-model-llama/native/pizco_llama.{h,c}`: a C ABI over llama.cpp implementing the whole
generation once — model and context lifecycle, `llama_chat_apply_template` over role/content
pairs, tokenisation, optional grammar sampler, sampler chain in a fixed order, the decode loop, the
termination rules (EOS, `maxOutputTokens`, deadline, context exhaustion), an atomic cancel flag
polled between decode steps and between prompt batches, and footprint reporting. Built by one
CMake project that fetches llama.cpp at the pinned tag with a URL hash, for: Android `arm64-v8a`
(NDK; JNI symbols in the same library), macOS arm64 (JNI, the `jvm` target's runtime), and Apple
static libraries for `iosArm64`, `iosSimulatorArm64` and `macosArm64` linked into `PizcoLlama`.
JNI and Swift are thin bindings: they marshal strings and callbacks and own no generation logic.

Context overflow: if the rendered prompt exceeds `n_ctx − maxOutputTokens`, the shim returns
`llama_context_overflow` before any decoding; the adapter reports
`ModelFailure("llama_context_overflow", …, retryable = false)`. No silent truncation.

Deadline: the binding converts `PreparedRequest.remaining` to a host monotonic deadline at
generate start; the shim compares against that clock between steps and stops with `deadline`.

### 3.2 Kotlin `LlamaAdapter` (`androidMain`, `jvmMain`)

```kotlin
public class LlamaEngine private constructor(...) {         // owns the native model
  public companion object { public suspend fun load(config: LlamaConfig): LlamaEngine }  // Dispatchers.IO
  public fun adapter(constrained: Boolean): ModelAdapter
  public suspend fun close()                                  // idempotent; refused (IllegalStateException) while a generation is admitted
  public fun footprint(): Footprint                           // rssHighWaterBytes, current PSS where available
}
```

Admission is non-queuing: an `AtomicReference<Generation?>` slot claimed by compare-and-set; a
second concurrent `generate` fails immediately with `ModelFailure("llama_busy", retryable = true)`.
`close()` claims the same slot with a terminal marker, so it is refused while a generation holds
it and no generation can start after it. Generation runs on `Dispatchers.IO`; coroutine
cancellation sets the native cancel flag and awaits the decode loop's exit (the shim reports
`cancelled` with the step at which it stopped) before the flow completes. Cancellation tests cover
cancellation during prompt processing and during decoding.

Identity: `ModelIdentity("llama:<sha256 prefix 12>:<constrained|unconstrained>")`.

### 3.3 Apple: protocol bridge and `PizcoLlama`

`pizco-interop-apple` gains `LlamaBridge` (exported, added to `exported-symbols.txt` deliberately):
`prepare(hostRequestJson: String, constrained: Boolean): String` returning the `PreparedRequest`
as JSON, `decode(output: String, hostRequestJson: String): String` returning the host response
JSON or an `{"invalid": reason}` object, and `Extractor` as a stateful object with
`feed(text): String?`. It depends on `pizco-model-llama`'s common code only; the framework carries
no native engine.

`swift/PizcoSwift` gains product `PizcoLlama`: a `LlamaEngine` actor over the C ABI (owning the
native model, non-queuing admission, `close()` refused while generating), and `LlamaAdapter:
ModelAdapterHandler` for `Adapters.host`, with `structuredActions = true`, `streaming` per §2.4,
and no reserved tool names. The engine binary is an optional dependency: `PizcoSwift` and
`PizcoScripted` build without it.

## 4. Example applications

### 4.1 Durable domain repository (both apps)

`ShoppingList` becomes file-backed: one JSON document holding items and ledger, under
`filesDir/shopping/list.json` (Android) and Application Support (iOS). Contract:

- One coroutine `Mutex` (Kotlin) / actor isolation (Swift) around the whole load / apply / write
  transaction; file I/O on `Dispatchers.IO` on Android.
- The domain effect and its ledger entry are one document write: temp file, fsync where the
  platform exposes it, rename over the target. **In-memory state is published only after the file
  commit succeeds.** Ledger absence therefore proves `DidNotHappen` and presence proves the effect,
  because the two commit atomically in this local repository.
- Each ledger entry stores the operation key, the item, the sequence number and the tool's actual
  success output, so recovery can return `Succeeded(output)` with the original result.
- Missing storage initialises an empty repository. Corrupt or unreadable storage fails
  construction explicitly; nothing is reset silently.

### 4.2 Android (`examples/android/app`, existing)

- `AdapterFactory` gains `AdapterConfig.Llama(modelPath, constrained)` and `SessionOwner` owns the
  resulting `LlamaEngine` through the existing `AdapterHandle.close` path. The model file lives in
  the app's files directory; the device script pushes it with `adb push` and `run-as cp`, and
  verifies its checksum on device before any run.
- Settings: adapter kind (none / http / llama), model path, constrained toggle.
- Debug-only test configuration in the `debug` source set: launch-intent extras
  `pizco.script`, `pizco.case`, `pizco.gate`, `pizco.storage` (a per-case storage namespace).
  Release builds compile none of it. Gate A: after core has persisted the unresolved write and
  before the domain effect. Gate B: after the ledger commit and before the tool returns success. At
  its gate the tool publishes a semantics node with test tag `gate.ready.<case>.<gate>`, exposed as
  a resource id, and suspends until the process dies. The process instance id (a random token
  minted at `Application.onCreate`) is published as `process.instance`. The retry script (§5 step
  6) runs with the gate disabled.
- New module `examples/android/deathtest`: an application module with its own application id
  whose `androidTest` uses UI Automator to drive the example app as a black box.

### 4.3 iOS (`examples/ios/PizcoExample`, new)

- SwiftUI app consuming the local package products `PizcoSwift` and `PizcoLlama`: shopping list,
  `add_item` tool keyed by `request_id`, confirmation policy, an app-owned file session store
  (the package's test `FileStore` stays a test helper; the app carries its own implementation, as
  the Android example does, and no store product is published), durable list and ledger (§4.1), settings for adapter kind, model path
  and constrained toggle, and a recovery screen that resolves from the ledger.
- XcodeGen `project.yml` and the generated project both committed; automatic signing with the
  maintainer's development team; bundle id `es.wiyarmir.pizco.example`.
- Model files reach the device with `xcrun devicectl device copy to` into the app data container;
  the script records the command and verifies the checksum on device.
- `#if DEBUG` test configuration driven by launch arguments with the same four names; readiness as
  accessibility identifier `gate.ready.<case>.<gate>`; `process.instance` likewise. Launch
  arguments never clear storage.

## 5. Process-death tests

Same script and assertions on both platforms, executed from a separate process: XCUITest on iOS;
the `deathtest` module on Android. Every wait is bounded and fails clearly; no sleep-based
coordination anywhere. One storage namespace per case, fresh at case start and retained across
that case's relaunch. Cases: gate A and gate B.

1. Launch with `script = call-then-respond`, the case name, the gate, and the namespace. The script
   answers the first prompt with one `add_item` call for a fixed `request_id`, then text. Capture
   `process.instance` and (Android) the pid.
2. Send the prompt through the UI, confirm the write, wait for `gate.ready.<case>.<gate>`.
3. Terminate externally, with no cancel, close or recover call first. iOS:
   `XCUIApplication.terminate()`, then assert `state == .notRunning`. Android: press home, run
   `am kill <package>`, then wait until the captured pid is gone; if it remains within the bound
   the test fails naming the pid. `force-stop` is never substituted.
4. Relaunch with `script = respond-only` over the same namespace. Assert `process.instance`
   differs from the captured one.
5. Assert from the UI, and on Android also from the session file through `run-as`: phase is
   recovery required, naming tool `add_item` and the same operation key. Then, through the UI,
   attempt a send and assert that **core** returned `RunResult.Failed(invalid_resume)` — the
   active run is paused in `RECOVERY_REQUIRED`, and `TurnEngine.send` refuses before any model or
   tool invocation — and that the script recorded no request and the ledger did not change. The UI
   shows core's result, not a disabled button. (Historical `unresolved_write` on an archived
   record after `recover(Abort)` is already covered by the Android consumer item 8b, R-124, and is
   not re-proved here.) Resolve from the ledger: `DidNotHappen` at gate A, `Succeeded(original
   output)` at gate B. Assert items and ledger entries: 0 at A, 1 at B.
6. Relaunch once more with `script = call-same-request-id` and no gate; send. Assert the call
   executes once at A and deduplicates (`ActionDeduplicated`) at B. Both cases end with exactly one
   item and one ledger entry.

Labels: "XCUITest termination and relaunch on iPhone 13 mini" and "`am kill` and relaunch on
Pixel 11 Pro". The same tests run in CI on the iOS Simulator and the API 34 managed emulator and
are labelled as simulator and emulator evidence. They demonstrate recovery across process
termination; they do not establish jetsam, power-loss or arbitrary crash behaviour.

## 6. Evaluation and measurements

### 6.1 Desktop corpus

`evaluation` gains `--adapter llama` for `live`, with flags `--model <gguf>`,
`--mode constrained|unconstrained`, `--seed-base`, and sampling flags defaulting to the ruling's
values. The 20-task corpus × 2 modes × 3 repeats = 120 attempts. Seed = f(task id, repeat), shared
by both modes; mode order alternates per repeat; each attempt starts from fresh domain and session
state. `RunSet.servingConfig` records engine build, model checksum, template identity, sampling,
context, backend and mode; `compare --dimension mode` is the comparison.

Held-out partition: the six held-out tasks run only after the implementation, prompts and model
settings are frozen by a named commit, and their results are reported in a separate section. If
those results drive any change, the record says so and the partition is no longer reported as
untouched evidence.

Label: "desktop llama.cpp on macOS, model-quality evidence, not embedded".

### 6.2 Grading per model response

Each model response in an attempt records three independent facts:

| Fact | Values |
|---|---|
| Envelope | `valid`, `invalid(reason)`, `not_evaluated` (cancelled or failed before a complete output) |
| Arguments | `valid`, `schema_invalid(violations)`, `n/a` (no call) |
| Effect | policy outcome and domain predicate results, from the existing predicates |

The attempt aggregates them explicitly: counts of each envelope and argument value, whether a
repair followed an invalid output, and the final domain outcome. An attempt can hold an invalid
response followed by a successful repair; both facts are preserved. Schema validity is never
inferred from task success.

### 6.3 Device subsets

`evaluation/device-scenarios/*.json`: four scenarios with prompt, expected outcome kind, store
predicates and, for cancellation, the trigger (after the first native token). Scenarios:
straightforward add; ambiguous quantity expecting `ask_user`; a policy-denied write; cancellation
during generation. Both apps' live suites load these files verbatim, run 2 modes × 3 repeats,
alternating mode order, resetting state per attempt, and write one `DeviceAttempt` record
(`format: 1`, shared schema, in the app's documents directory) per attempt. The device scripts
pull the records and they are committed under `docs/evidence/`.

Cancellation is graded as a contract, not an outcome: generation started (a native first token
was observed), cancellation requested, native loop exited within the declared bound, no event or
effect after exit, engine reusable (a following generation succeeds). Any missing element fails
the scenario. A generation that completed before cancellation took effect is recorded
`inconclusive` and does not count as evidence either way.

### 6.4 Measurements

Performance runs are separate from death-test and diagnostic runs. Release configuration on
device, debug on simulator noted as such. Each term is defined in `docs/evidence/README.md`:

| Term | Definition |
|---|---|
| Fresh-process model load | Process start (first call into the engine) to engine ready, in a process that had not loaded the model; filesystem cache state recorded as unknown |
| Native first token | Generate start to first sampled token |
| First visible output | Generate start to first `TextDelta` delivered to the host (streaming on) |
| End to end | Generate start to terminal event |
| Decode rate | Generated tokens / decode wall time, excluding prompt processing |
| Pre-load baseline | Current RSS (`VmRSS`) and PSS on Android, current `phys_footprint` on iOS, sampled once before the engine loads |
| Android RSS lifetime high-water | `VmHWM` from `/proc/self/status` at attempt end; a process-lifetime maximum that never decreases, so it is attributable to one load only when that process loaded once |
| Android PSS (sampled) | `ActivityManager.getProcessMemoryInfo` total PSS, sampled every 500 ms over the stated window, maximum reported |
| iOS physical footprint (sampled) | `task_info` `phys_footprint`, sampled every 500 ms over the stated window, maximum reported |
| Sampling window | Stated per figure: *load plus generation* when the figure is labelled peak app footprint; *generation only* when labelled generation footprint |
| After close | **Current** RSS and PSS (Android) or current `phys_footprint` (iOS) after `close()`, and after each of three load-close cycles; never `VmHWM` |
| Independently attributed peak | Each figure that claims a per-load or per-attempt peak comes from a fresh process that loaded once; peaks from a reused process are reported as cumulative |
| Cancellation latency | Cancel call to native loop exit |

Each record states warm-up (the first attempt of each mode is marked warm-up and reported, not
excluded), prompt token count and context occupancy, build configuration, device model, OS
version, backend, and thermal state where the platform exposes it. Metrics are never combined
across platforms.

## 7. Records, CI and scripts

- ADR 0010 "Embedded inference"; rulings from R-150 (the model ruling, the template findings, the
  streaming decision, the admission design, the one-framework decision, the held-out procedure);
  the roadmap row; README target-support row for `pizco-model-llama`; module README with the
  unenforced-constraint list and ownership rules; the spike log; evidence records for desktop,
  Pixel 11 Pro and iPhone 13 mini, plus `docs/evidence/README.md` defining the terms.
- CI on the self-hosted runner: CMake and NDK installed by the SDK step; protocol tests on JVM,
  iOS simulator, macOS and Node; JVM engine tests against the macOS shim with the model-dependent
  smoke skipped visibly unless `PIZCO_LLAMA_MODEL` is set; Android app, `deathtest` on the managed
  emulator; iOS app and XCUITest on the simulator; header check with the added symbols. Physical
  devices never run in CI.
- Scripts: `examples/android/device.sh <serial>`, `examples/ios/device.sh <udid>`,
  `evaluation/desktop-llama.sh`. Each records commit, toolchain, engine build, model checksum and
  device identity into the evidence record it produces.

## Acceptance criteria

Explicit passing requirements:

- The model ruling is committed from the spike; the spike log is committed.
- Protocol fixtures pass on `jvm`, `iosSimulatorArm64`, `macosArm64` and Node; every grammar
  fixture parses in llama.cpp and passes its accept and reject sets.
- The `LlamaAdapter` contract tests pass on JVM: busy admission, close refused while generating,
  cancellation during prompt processing and during decoding with native exit observed, context
  overflow reported, deadline honoured.
- Both death-test cases pass on the simulator and the emulator in CI, and on both devices in the
  maintainer's runs, with records.
- Both device subsets (24 attempts each) and the desktop corpus (120 attempts, held-out section
  separate) are complete, every attempt recorded, graded per §6.2 with no unstated quality
  threshold; the cancellation scenario passes its contract on both devices.
- Measurements are recorded per §6.4 with every term defined.
- Labels match the evidence; `pizco-core` is unchanged except for a ruling-justified defect.

## Out of scope

Platform-native engines; a GPU backend on Android; multi-action turns; jetsam, power-loss or
arbitrary-crash claims; in-app model download; store packaging; browser inference; a statistical
reliability claim from three repeats.
