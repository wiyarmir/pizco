# 0010: Embedded inference

- Status: Accepted
- Date: 2026-09-15

## Context

Milestones 3.1 and 3.2 showed that an Apple application and an Android application can consume
`pizco-core` ([ADR 0008](0008-swift-facade-and-apple-packaging.md),
[ADR 0009](0009-android-consumer-and-maven-packaging.md)), each against a model served over HTTP on
the same machine, on a simulator and on an emulator. Two claims were left explicitly unproven and
labelled as such in both ADRs: that a model can run **inside the application process** on a phone
through the existing `ModelAdapter` contract, and that a session survives the **death of that
process** rather than the mere destruction of a `Session` object.

Milestone 3.3 is those two claims. It adds no mobile concept to core and no new mechanism: the
engine lives in an optional module and in the host applications, and everything it needs from core
is what an HTTP adapter already needs. The binding design is
`docs/superpowers/specs/2026-09-15-m3-3-embedded-inference-design.md`; the rulings taken while
building it are R-150…R-238 in [rulings.md](rulings.md).

The milestone has simulator, emulator, desktop development and held-out, and physical-device
records in [docs/evidence](../evidence/README.md). The 2026-09-30 iPhone feasibility spike confirms
the unchanged model pin (R-228); both physical device matrices, both platforms' physical death cases
and the frozen held-out corpus are recorded (R-237); release-configuration device performance is
deferred, not claimed (R-238).

## Decision

### The engine: one llama.cpp, one model, on both platforms

llama.cpp at the pinned build **b10978**, one GGUF (**Qwen3-1.7B Q4_K_M**), one quantization, one
chat template and one action protocol on iOS, Android and the desktop JVM (R-150). Apple Foundation
Models is not available on the iPhone 13 mini at any iOS version, so a platform-native engine could
not have been the shared one; platform-native engines remain a later, additional integration.

The model ruling is **confirmed** on the physical iPhone 13 mini with iOS 26.7 (R-228).
Both 1.7B candidates completed the template, constrained-output, cancellation and repeated
load-close spike. Q4_K_M remains the smaller pinned model. The 4B candidate was killed during
its test and produced no completed measurement log; a contemporaneous filtered jetsam entry
(`spike-jetsam-summary.json` in the device record) names a `LlamaSpike` process, PID 1272, killed
for `vm-pageshortage`, matched to the 4B test by process name and timestamp.
`pizco-model-llama/pinned.properties` now carries `provisional=false`. Sampled process footprint
excludes clean mapped pages and does not establish a total memory margin or pressure tolerance.

### The layout: a shared Kotlin protocol, native execution outside it

`pizco-model-llama` holds request preparation, the action envelope, schema-to-grammar conversion
and response decoding. Its `commonMain` depends on `pizco-core` and kotlinx.serialization and on no
native code, so the same protocol runs on `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`,
`macosArm64` and `js`, and the same committed fixtures grade it on all of them (R-153, R-154).

Execution is a single C ABI over llama.cpp (`native/pizco_llama.{h,c}`) that implements the whole
generation once — lifecycle, template application, tokenisation, the optional grammar sampler, the
fixed sampler chain, the decode loop, the termination rules, the cancel flag and footprint
reporting. JNI and Swift are thin bindings that marshal strings and callbacks and own no generation
logic (R-161, R-162, R-163). llama.cpp is fetched from source by CMake at the pinned tag with a URL
hash for the JVM/Android slices (R-158); the Apple slices link the upstream XCFramework release that
SwiftPM already links, so one process never holds two differently configured engines (R-184).

### One Kotlin framework, with deliberate header additions

The Apple protocol reaches Swift through `LlamaBridge` inside the existing `Pizco.xcframework`, as
a narrow string bridge that answers in envelopes and mints its own action ids (R-187).
`exported-symbols.txt` grew by exactly three symbols — `PizcoLlamaBridge`, `PizcoLlamaExtractor`
and `PizcoLlamaGradingBridge` (R-187, R-202) — and `:pizco-interop-apple:headerCheck` holds that
boundary (spec §3.3). A **second Kotlin framework** for the llama protocol was rejected: it would duplicate core and the Kotlin runtime in one
application binary. The engine itself is a separate SwiftPM product, `PizcoLlama`, so `PizcoSwift`
and `PizcoScripted` still link no engine.

### The protocol: one action per turn, repaired through core

The model's whole output is one JSON object — `respond`, `call` or `ask_user`. One action per model
turn is an adapter restriction, not a core one. Decoding maps to `ModelResponse` with `STOP`,
`TOOL_CALLS` (one `ActionRequest`) or `ASK_USER`.

Invalid output is repaired through core's existing budgeted loop, never by an adapter-local retry:

| Output | Emitted | Core behaviour |
|---|---|---|
| Complete, valid envelope | `Complete(response)` | normal |
| Native stop on `maxOutputTokens` before the envelope closed | `Complete(ModelResponse("", LENGTH))` | repair, hint `truncated` |
| Anything that is not exactly one valid envelope | `Complete(ModelResponse("", ERROR))` plus the decode reason on the adapter's diagnostics (R-164) | repair, within budget |
| Engine failure (busy, context overflow, deadline, native error) | `Failed(ModelFailure(code, …))` | terminal, `model_error` |

Envelope text never becomes a user-visible `TextDelta`: `LlamaProtocol.Extractor` yields deltas only
from inside `respond.text`, and no tool is ever dispatched from a partial envelope. History
reconstruction is stateless, and **every** actionless assistant message renders as `respond` —
core persists an `ASK_USER` answer as `Message.Assistant(text, [])`, so after a reopen a question
and a plain reply are indistinguishable, and inferring the difference from wording would be a guess
the adapter is not entitled to make. A fixture recorded from a real ASK_USER → reopen → send
sequence holds that rule.

Grammar narrows steering, never safety: it enforces node kind, object membership, required keys,
`enum` and `Nullable`, and lists the six constraints it does not enforce in
`PreparedRequest.unenforced` and in the module README (R-155). `SchemaValidator` in core remains the
authority for all of them. Unconstrained mode is the same `PreparedRequest` with `grammar = null`
and nothing else changed, which is what makes the two modes comparable.

### Admission, cancellation and lifetime

Admission is non-queuing on every host: a single slot claimed by compare-and-set, a second
concurrent generation refused immediately as `llama_busy` (retryable), and `close()` refused while a
generation holds the slot. Coroutine (or Swift task) cancellation raises the shim's atomic flag and
then **awaits the native loop's exit** before the flow completes, so a cancelled run never resumes
while the shim still holds the context. Cancellation is exercised during prompt processing and
during decoding on both the JVM and Swift sides.

### A durable domain repository in both applications

Both example apps hold items and ledger in one JSON document written temp-file → rename, with
in-memory state published only after the file commit. Ledger absence therefore proves
`DidNotHappen` and presence proves the effect, because the two commit together — which is what lets
a recovery screen resolve a barrier from the app's own evidence rather than from a guess.

### The death test

The same script on both platforms, executed from a separate process: a UI Automator `deathtest`
module on Android (R-180), XCUITest on iOS. One storage namespace per case, made fresh once by the
app itself (R-189). Two gates: **A** after core persisted the unresolved write and before the domain
effect (verified against `TurnEngine.executeAction` rather than assumed, R-176), **B** after the
ledger commit and before the tool returned. The process is killed externally — `am kill` re-issued
inside a bounded wait for the captured pid after `pressHome` (R-181), `XCUIApplication.terminate()`
on iOS — never `force-stop`, and the relaunch asserts a different `process.instance`. After the
relaunch the test asserts the recovery barrier naming `add_item` and the same operation key, that a
send returns **core's** `RunResult.Failed(invalid_resume)` with the barrier intact (R-178), the
resolution the ledger produced (`DidNotHappen` at A, `Succeeded(original output)` at B), and then
that a repeat of the same call executes once at A and reports `ActionDeduplicated` at B.

### Evaluation and grading

The desktop corpus is 20 tasks × 2 modes × 3 repeats with the seed shared by both modes of a task
(R-168), run as one invocation per mode and repeat because a run set carries one mode and one engine,
with `compare --dimension mode` per repeat (R-169, R-170). Each model response records three
independent facts — envelope validity, argument validity, and the effect from the existing
predicates — and an attempt aggregates them without inferring one from another: an invalid response
followed by a successful repair preserves both facts. Which events are a response is core's own
answer: an accepted response is its `AssistantMessage`, a repaired one the `RepairRequested` core
emits instead, and an engine failure the run's failed result (R-207). One algorithm in
`pizco-model-llama` grades every harness, the Apple ones through `LlamaGradingBridge` (R-202). The held-out six tasks run only after a named
frozen commit, are reported separately, and `evaluation/desktop-llama.sh` enforces the freeze rather
than trusting it.

The device subsets are four shared scenarios (`evaluation/device-scenarios/`) × 2 modes × 3 repeats,
loaded verbatim by both apps and written out as `DeviceAttempt` records against one shared schema.
Cancellation is graded as a contract — generation started, cancellation requested, native loop
exited within the bound, nothing emitted after exit, engine reusable — and a generation that
finished first is `inconclusive`, never evidence either way. Two things are **not** established by
this contract: a generation that finished before the cancel says nothing about cancellation, and a
probe that ran to the run's wall deadline is a harness bound, not evidence of engine failure — so
`engineReusable` is graded on the probe's own generation existing and decoding, and the record
carries that generation's stop cause and token count beside it (R-225).

### Measurements and labels

Every §6.4 term is defined in [docs/evidence/README.md](../evidence/README.md), including which
figures are lifetime high-water marks and which are current values after `close()`, and the two
platforms' memory metrics are kept apart and never combined. Per-generation statistics come from the
module itself rather than from adapter-visible events (R-174, superseding R-173), so `native first
token`, `tokens generated` and `decode rate` are measured instead of labelled unavailable.

Labels this milestone is entitled to:

- **Physical device, debug build** — on the Pixel 11 Pro (Android 17) for both death cases and the
  embedded matrix ([run4](../evidence/2026-09-30-pixel-11-pro-llama-run4.md)), and on the iPhone 13
  mini (iOS 26.7) for both death cases ([2026-09-30](../evidence/2026-09-30-iphone-13-mini-llama.md))
  and the embedded matrix ([2026-10-05](../evidence/2026-10-05-iphone-13-mini-llama.md)). These are
  correctness runs; no release-configuration performance figure is claimed (R-238).
- **Physical-device feasibility** for the iPhone spike, which confirms R-150 (R-228). The earlier
  macOS run of the same spike is **macOS feasibility, not a phone** (`spike.log` at 39dd015).
- **iOS Simulator and Android emulator evidence** for the death tests and both example apps.
- **Desktop llama.cpp on macOS, model-quality evidence, not embedded** for anything
  `evaluation/desktop-llama.sh` produces; the label is written into every llama run set.

## Diagnosis record

Each row cost a diagnosis; none was worked around.

| Observation | Diagnosis | Resolution |
|---|---|---|
| The gate-B death case passed while running the *first* launch's script | `am start` against a task that already holds the activity relaunches it from the intent that created the task, and `Intent.filterEquals` ignores extras, so the new extras were dropped silently | `FLAG_ACTIVITY_NEW_TASK \| FLAG_ACTIVITY_CLEAR_TASK`, plus a standing `launch.config` node the launcher asserts, so a dropped configuration can never be silent again (R-177) |
| The Resolve button vanished after the refused send, making design §5 step 5 unimplementable | The app mapped `RunResult.Failed(invalid_resume)` to `Phase.Failed`; `invalid_resume` is the one result that describes no run — core returns it *before* generating and changes nothing — so mapping it to a phase erased a barrier core still held | The phase comes from core's snapshot; the result code reaches the screen as `SessionUiState.lastResultCode`. Two facts, two fields (R-178) |
| `externalNativeBuild { cmake { … } }` does not exist on AGP 9.4.0's KMP Android extension | Verified with `javap` over `gradle-api-9.4.0.jar`: the extension declares neither `externalNativeBuild` nor `ndkVersion` | One `CMakeBuild` task in `buildSrc` builds both JNI libraries and `jniLibs.addGeneratedSourceDirectory` feeds the AAR; the library is stripped explicitly because AGP strips only what it built (53 MB → 5.8 MB) (R-159, R-160) |
| `PizcoLlama` cannot build for the iOS Simulator | The pinned b10978 XCFramework ships `ios-arm64` and `macos-arm64_x86_64` only — there is no simulator slice, and SwiftPM platform conditions have no simulator granularity | A committed `PizcoSwift-Simulator` scheme excludes the product (R-185), and the iOS example carries two application targets over one source directory (R-191). Simulator coverage is therefore the app without an engine |
| A generation stopped mid-envelope and reported a clean EOS stop | `pl_gen_step` returns a zero-length piece for a sampled non-EOG token that renders as nothing; the JNI collapsed status and length, and the Kotlin loop read 0 as "finished" | Status and length separated by a negative sentinel (`PL_STEP_FINISHED`), with a test that scripts an empty piece between two halves of an envelope |
| The spike's first sizing numbers looked comfortable | `phys_footprint` does not count clean file-backed pages and llama.cpp mmaps the weights; one candidate's baseline differed by ~50 MiB from the others' with no explanation | The log prints `llama_model_size` beside the footprint and states that a host counting mapped weights must add them; the ruling reports the conservative reading and says the margin is not established |
| The common fixture suite must run where there is no file system | `js` and Kotlin/Native `commonTest` cannot read the source tree, but `pizco-model-http`'s replay suite (its model) is `jvmTest`-only | Fixtures stay committed JSON; a Gradle task embeds them verbatim into one generated `commonTest` source, and the authoring tests keep reading the files directly (R-154) |
| The engine contract suite reported SKIPPED with `PIZCO_LLAMA_MODEL` exported | `xcodebuild` does not hand its own environment to the test process; only `TEST_RUNNER_`-prefixed variables reach it | `swift/PizcoSwift/build.sh` forwards the gates with that prefix, which also switched on the HTTP live subset that had never been reachable through the script (R-188) |
| A llama run set stated no evidence label | `DESKTOP_LLAMA_LABEL` was declared and never passed to the runner | `LiveRunner` takes an `evidenceLabel`, every attempt carries `evidence: <label>` and the summary prints it; an HTTP run set claims none |

## What is and is not established

Established:

- The shared protocol is graded by the same 26 committed fixtures on `jvm`, `iosSimulatorArm64`,
  `macosArm64` and Node, and through `LlamaBridge` from Swift on macOS and the iOS Simulator.
- Every grammar fixture parses in llama.cpp's own GBNF parser and passes its accept and reject sets
  (R-167); re-run at head with the pinned model on 2026-10-05
  ([macOS host record](../evidence/2026-10-05-macos-llama-jvm.md), agent run pending acceptance),
  together with the five real-shim `LlamaSmokeTest` cases. The JVM adapter-contract classes run
  over a fake native layer, as that record states.
- Against the real shim and the pinned model, the JVM `LlamaSmokeTest` holds four elements: a
  constrained round trip, cancellation mid-decode with the native exit observed and the slot
  released, a wall-deadline stop that leaves the engine reusable, and close releasing what the
  generation held. Busy admission, close refused while generating, prompt-time cancellation and
  context overflow are proved on the JVM only over the fake native layer
  (`LlamaAdapterContractTest`, `LlamaEngineLifecycleTest`). The Swift `EngineContractTests` hold
  all six against the real shim on macOS ([2026-10-05 summary](../evidence/2026-10-05-iphone-13-mini/macos-tests-summary.json)).
- Both death-test cases pass **on the API 34 emulator and on the iPhone 16 / iOS 18.4 Simulator**,
  with a negative check on each platform proving the assertion bites (a foreground `am kill` that
  never lands; a wrong namespace that leaves the phase `Idle`).
- On the physical Pixel 11 Pro, [run4](../evidence/2026-09-30-pixel-11-pro-llama-run4.md) completed
  all 24 attempts with zero harness failures, all six cancellation/reuse checks and both death cases
  passing (R-225, R-232).
- Both physical iPhone death cases passed on 2026-09-30 after UI Automation was enabled;
  see the [device record](../evidence/2026-09-30-iphone-13-mini-llama.md). The embedded matrix
  completed on October 5 after fixing hashing buffer retention and cancellation observation
  (R-235…R-237): [24-attempt record](../evidence/2026-10-05-iphone-13-mini-llama.md), zero harness
  failures, all six cancellation/reuse checks passing.
- The macOS spike establishes the template, the tool role, the thinking prefix, grammar acceptance
  and cancellation behaviour for all three candidates; its log is `spikes/llama-ios/spike.log` at
  revision 39dd015 (the file now holds the iPhone run, R-228).

- The desktop corpus is complete: 84 development attempts and the
  [36 held-out attempts](../evidence/2026-09-30-desktop-llama-held-out.md) at frozen commit
  `71c2f69` (R-234), with each partition separately reported and three compatible mode
  comparisons per partition. Held-out results are 0 passed, 24 failed and 12 human review.

Not established:

- General device reliability, memory headroom under arbitrary system pressure, and jetsam or
  power-loss recovery are not established by these finite debug runs.
- Successful planning by the pinned small model is not established. Neither desktop partition (development
  or held-out) recorded a passed task; valid action envelopes did not imply success. The device passes
  over three repeats establish no planning reliability.
- Release-configuration device performance is not claimed; both device matrices are debug correctness
  runs (R-238).
- Process death here is an external kill and a relaunch. It says nothing about jetsam, power loss or
  an arbitrary crash, and three repeats support no statistical reliability claim.

## Friction, carried to the roadmap

- Two admission mechanisms guard one generation — the Kotlin/Swift slot and the shim's own busy
  flag — and no ruling says which is authoritative.
- `pl_grammar_accepts` does not check that the grammar reached an accepting state, so it answers a
  weaker question than its name suggests.
- `EffectGrade.predicateRefs` repeats the attempt's predicate names on every response that
  dispatched an effect, including failed dispatches.
- `compare --dimension mode` is not self-enforcing: nothing stops a caller comparing two sets that
  differ in more than the mode except the manifest gate's field list.
- Neither example fsyncs the containing directory after the rename, so the commit is atomic within a
  running system but makes no power-loss claim (and none is made).
- `DeviceAttempt`'s cancellation window and the PSS window both include `close()`, which is
  documented in the schema but weakens per-generation attribution.
- The iOS app links `PizcoScripted` in every configuration; no gate code or launch argument survives
  into the release binary (`build.sh` asserts it), but inert class metadata does.

## Consequences

- Pizco has an optional, publishable embedded-inference module that three hosts share, and core is
  unchanged by it: no mobile concept, no new mechanism, no engine dependency anywhere in
  `pizco-core`.
- CI on the self-hosted runner builds the native shim for macOS and Android, runs the protocol
  fixtures on four targets, runs the model-gated JVM suites as visible skips, and runs both example
  applications including the two death cases on the emulator and the simulator. Physical devices
  never run in CI.
- Milestone maintainer evidence is complete (R-237): both device matrices, the iPhone spike,
  physical death cases and the 120-attempt desktop corpus are recorded separately. The Swift
  loader bounds temporary hashing buffers per chunk; the iOS harness observes native completion
  through adapter return, independently of core's advisory host cancellation (R-235, R-236).

## Commands

Run at the head of `m3-3-embedded-inference` on the implementer's machine, all exit 0:

```
./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test \
  macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test
examples/android/build.sh
swift/PizcoSwift/build.sh
examples/ios/build.sh
spikes/swift-probe/run.sh
git diff --exit-code -- spikes/swift-probe/direct-probe.log
```

The model-gated suites (`:pizco-model-llama:jvmTest`'s `LlamaSmokeTest` and `NativeGrammarTest`,
`PizcoLlamaTests`' engine contract) report themselves as skipped without `PIZCO_LLAMA_MODEL`. With
it set to the pinned GGUF they were run during the build and passed; CI never sets it.

The four maintainer commands — `spikes/llama-ios/run.sh`, both `device.sh` scripts and
`evaluation/desktop-llama.sh` — ran, and each dated record under
[docs/evidence](../evidence/README.md) carries its invocation. The 2026-10-05 iPhone matrix itself
ran the device scheme's `xcodebuild test-without-building` directly rather than through
`examples/ios/device.sh`, as its record states. Not claimed by any of them: release-configuration device performance
(R-238); reliability, which three repeats cannot establish; recovery from jetsam or power loss; and
any model-quality target.

Operator statements (R-213): the maintainer's own records for Pixel run4, the 2026-09-30 iPhone
run, the 2026-09-18 and 2026-09-22 development corpora and the held-out corpus carry an appended
operator line naming the maintainer as the author of the commit that added them. The
[2026-10-05 iPhone record](../evidence/2026-10-05-iphone-13-mini-llama.md) carries no operator
statement; it says so itself, and none is inferred for it.
