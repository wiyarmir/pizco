# Pizco

An embeddable agent runtime for Kotlin Multiplatform.

Give a model a small set of actions from your application. Pizco runs the model–tool loop,
validates calls, enforces your execution policy, and returns control when it needs user input
or approval. Your application owns the tools, state, and UI.

Built in the spirit of [Pi](https://github.com/earendil-works/pi), with Android and iOS as the
first delivery targets and a shared Kotlin core for JVM and JavaScript too.

**Early alpha, milestone 4.4.** The core runtime, the deterministic testing tools, a reference
application with a scenario runner that grades runs from application state, a remote model adapter
(OpenAI-compatible chat completions), embedded llama.cpp inference, and Swift, Android and Kotlin/JS
browser consumers are implemented. Two held-out 100-task corpora have been run on the desktop: the
small embedded candidate (Qwen3-1.7B Q4_K_M) completed none of its 1,200 attempts on either, so it
is unsuitable under the tested contract and budgets. See the [roadmap](docs/roadmap.md).

## What it does

For a dinner planner, you might expose `search_recipes`, `get_recipe`, and `save_plan`. The model
chooses among those actions; Kotlin code checks the arguments and performs the work. Your policy
can require approval before saving or disable saving altogether.

Pizco provides:

- **Typed tools** with explicit argument schemas and domain validation.
- **Execution policies** that control which tools are available and when approval is required.
- **Bounded runs** with limits on turns, tool calls, payloads, and elapsed time.
- **Stateful sessions** with tool results, confirmation, and recovery for writes whose outcome
  is uncertain. The transcript is soft-bounded by `SessionConfig.maxTranscriptMessages` (default
  200, minimum 4): unresolved tool calls are always kept, trimmed messages are counted in
  `droppedMessages`, and context selectors that build model requests see this retained history.
- **Image input** in user messages, by reference: the host keeps the images, and the session
  reads them through a bounded `ImageSource` at send and before each model request, within
  ceilings a host may lower (4 per message, 5 MiB each, 8 and 20 MiB per request) and only for
  adapters that declare image input.
- **Deterministic testing tools** to script model responses and exercise failures and cancellation.

The aim is to make small, focused AI features practical, including those powered by local models.
Real-model reliability is for each host to evaluate with its chosen model (R-444); the runtime's
on-device performance still needs measuring.

## Try it

The main modules, example consumers and spike:

| Module | Purpose |
| --- | --- |
| `pizco-core` | Sessions, tools, policies, and the model-adapter contract |
| `pizco-testing` | Scripted model responses and runtime test fixtures |
| `pizco-model-http` | OpenAI-compatible chat completions over an injected Ktor client, with a fixture recorder and replayer (JVM) |
| `examples/shared-domain` | The dinner-planner reference domain: recipe catalogue, four tools, plan repositories with a committed-operation ledger |
| `evaluation` | JSON scenarios and live tasks, Kotlin grading predicates, scripted drivers, and the runner, `live` and `compare` CLI modes (JVM only) |
| `pizco-model-llama` | Embedded llama.cpp inference behind the `ModelAdapter` contract, with the shared action protocol in `commonMain` |
| `pizco-interop-apple` | Export-safe Kotlin facade over `pizco-core`, packaged as a release XCFramework for `swift/PizcoSwift` |
| `examples/android`, `examples/ios`, `examples/browser` | Standalone consumer applications for Android (Compose), iOS (SwiftUI) and the browser (Kotlin/JS) |
| `spikes/swift-probe` | A Kotlin/Native framework and a Swift executable that call the API from Swift and record what does not export |

Start with the [greeting example](docs/getting-started.md): define a tool, register it, and send a
message through a session. It uses `ScriptedModelAdapter`, which emits predefined responses so
you can exercise the runtime without a model or API key.

From a checkout, run the example test:

```sh
./gradlew :pizco-testing:jvmTest --tests '*ReadmeExampleTest'
```

The [getting-started guide](docs/getting-started.md) shows the current API, including the results
your application must handle when a session pauses or fails.

## Remote model adapter

`pizco-model-http` speaks OpenAI-compatible chat completions — hosted providers and locally served
models (llama.cpp server, Ollama, vLLM) alike. The Ktor `HttpClient` is yours: the adapter never
closes it, never installs a plugin, and never picks an engine for you.

```kotlin
val client = HttpClient(CIO)

val adapter =
  OpenAiChatAdapter(
    client,
    OpenAiChatConfig(
      baseUrl = "https://api.openai.com/v1",
      model = "gpt-4o-mini",
      apiKey = "sk-test",
    ),
  )

val session =
  Session(
    SessionId("dinner"),
    SessionConfig(
      adapter = adapter,
      tools = ToolRegistry.build {},
      instructions = "You help plan dinners.",
    ),
  )
session.open().getOrElse { failure -> error("could not open session: $failure") }

val result = session.send("What should I cook tonight?")
```

That snippet is compiled and run by `ReadmeHttpExampleTest`, which serves one canned reply through
Ktor's `MockEngine` instead of `CIO`:

```sh
./gradlew :pizco-model-http:jvmTest --tests '*ReadmeHttpExampleTest'
```

The model asks the user a question through an adapter-owned synthetic `ask_user` tool, which arrives
as `RunResult.AwaitingInput`; `ask_user` is therefore a reserved tool name, and registering a domain
tool with it fails the request before any network call.

The JVM live smoke and the evaluation CLI both read the same environment variables. Without them the
smoke is reported as skipped, never as passed, and the CLI exits 2 naming them:

```sh
export PIZCO_HTTP_BASE_URL=http://localhost:8080/v1
export PIZCO_HTTP_MODEL=<model id>
export PIZCO_HTTP_API_KEY=<key>          # optional; local servers usually need none

./gradlew :pizco-model-http:jvmTest --tests '*LiveSmokeTest'
./gradlew :evaluation:run --args="--scenarios evaluation/scenarios --adapter http"
```

The Swift probe links a Kotlin/Native framework, runs a Swift executable against it, and rewrites
`spikes/swift-probe/direct-probe.log` with what the direct exports look like from Swift:

```sh
spikes/swift-probe/run.sh
```

Compiling and passing mock-based tests on a target is not evidence that the target can talk to a
network: `pizco-model-http` builds and runs its protocol tests on every target, but its network
tests (a local fault server) run on the JVM only. The credential-gated live smoke has one recorded
run: on 2026-09-10 it passed against local Ollama (`qwen3.8:27b-mlx`).
[ADR 0006](docs/decisions/0006-http-adapter-and-swift-probe.md) has the per-target table.

## Reference application and scenarios

`examples/shared-domain` is a dinner planner built the way an application would use Pizco: a Kotlin
recipe catalogue, a plan repository that commits the plan and a ledger entry in one atomic step, and
four tools (`search_recipes`, `get_recipe`, `save_plan`, `get_plan`) behind a policy that can allow,
confirm, or deny saving.

`evaluation` runs eleven scenarios against it with the scripted adapter and grades each one from the
repository and the ledger — never from what the model said it did. A model that saves the wrong plan
and announces success fails; so does one that announces success without saving.

```sh
./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"
```

The runner exits 0 only when every scenario passed. `--only <id>` narrows the set and
`--report <file>` writes the reports as JSON. The design and the grading rules are in
[ADR 0005](docs/decisions/0005-reference-application-and-scenario-runner.md); the full specification
is in [the milestone 2 design](docs/superpowers/specs/2026-09-09-m2-reference-app-design.md).

## Live task set

`evaluation/tasks/` holds twenty reviewed live tasks — six straightforward, four ambiguous, three
missing-recipe, three changed-preference, two denied-write and two lost-acknowledgement — graded by
the same repository-and-ledger predicates plus three evidence predicates over the run trace. Six of
them are held out and frozen; `evaluation/tasks/HELD_OUT.md` lists them and names the freezing
commit. The design, the measures and their labels are in
[ADR 0007](docs/decisions/0007-initial-live-task-set.md).

Two CLI modes drive them. `live` runs one model under one variant over the corpus and writes a run
set; `compare` reads two or more run sets and writes a comparison document.

The `baseline` variant is a deterministic planner and reaches no model server, so it needs no
environment at all:

```sh
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --variant baseline --repeats 1 --out reports/baseline"
cp -R reports/baseline reports/baseline-copy
./gradlew :evaluation:run --args="compare --dimension variant --sets reports/baseline reports/baseline-copy --out reports/COMPARE.md"
```

That sequence was run over the real corpus while this section was written: the baseline set is
twenty attempts, eight of them model outcomes and all eight passed, and the comparison of the set
against a copy of itself exits 0 over the six non-held-out baseline tasks (held-out results are a
section of their own). Comparing a set with a copy of itself is only a smoke check of the plumbing;
a real comparison names two different run sets.

A run set directory holds one JSON file per attempt, `runset.json` and a generated `SUMMARY.md`.
**`runset.json` carries the raw attempt records only; every aggregate is derived at render time.**
Tasks the baseline does not apply to (ambiguous, changed-preference, missing-recipe and denied-write)
are recorded as `UNSUPPORTED_CAPABILITY` with the reason "not applicable", never as failures.

`live` against a model reads `PIZCO_HTTP_BASE_URL` and `PIZCO_HTTP_MODEL` (and the optional
`PIZCO_HTTP_API_KEY`), and `PIZCO_HTTP_MODEL` must equal `--model`. Unconfigured, it exits 2 naming
the variables:

```sh
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model x --variant all --out reports/x"
```

(The application exits 2; `gradlew` reports its own failure exit 1 around it.)

The first model and baseline report sets are committed in [evaluation/reports](evaluation/reports/README.md),
including failed attempts and explicitly incompatible variant comparisons. CI never runs a live set.
The run procedure is:

```sh
export PIZCO_HTTP_BASE_URL=http://localhost:11434/v1
export PIZCO_HTTP_MODEL=<model id>       # must equal --model below
export PIZCO_HTTP_API_KEY=<key>          # optional; local servers usually need none

./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model <model id> --variant all --repeats 3 --out evaluation/reports/<yyyy-mm-dd>-<model>-all"
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model <model id> --variant state-dependent --repeats 3 --out evaluation/reports/<yyyy-mm-dd>-<model>-state-dependent"
```

`compare` exits 0 when the run sets are comparable, 1 when they differ outside the selected
dimension (nothing is written unless `--allow-incompatible` asked for the labelled document), and 2
for a usage error. Three repeats show counts and spread only; they support no statistical claim.

## Platforms

`pizco-core`, `pizco-testing`, `pizco-model-http` and `examples/shared-domain` share the same
target matrix, except that macOS is carried by the first three only (`evaluation` is a JVM-only
harness):

| Target | Current verification |
| --- | --- |
| JVM | Tests |
| Android | Host tests |
| iOS | Simulator tests and device compilation |
| macOS | Tests (arm64), for core, testing and the HTTP adapter |
| JavaScript | Node tests, and headless-Chrome tests for core, testing, the HTTP adapter and the shared domain |

`pizco-model-llama`, the optional embedded-inference module, has a target matrix of its own,
because the protocol is portable and the engine is not:

| Target | Protocol | Engine |
| --- | --- | --- |
| JVM | Tests | Yes — the C shim built for macOS arm64, loaded through JNI |
| Android | Host tests | Yes — the same shim for `arm64-v8a`, in the AAR |
| iOS / macOS | Tests on `iosSimulatorArm64` and `macosArm64`, through `LlamaBridge` from Swift | Yes on device and on the Mac, through the `PizcoLlama` SwiftPM product. The pinned llama.cpp build ships no iOS Simulator slice, so the simulator gets the protocol only |
| JavaScript | Node tests | No |

Android application integration is covered separately by the packaged-artifact consumer below.
Browser execution is covered by the [browser consumer](#browser-consumption). Process-death recovery is covered by the two example
applications below, on emulators, simulators and physical phones. Their dated records distinguish
recovery checks from embedded inference acceptance. Wasm is deferred.

## Swift consumption

`pizco-interop-apple` is a Kotlin module that presents export-safe shapes over `pizco-core` and
ships as a release static **XCFramework** (`iosArm64`, `iosSimulatorArm64`, `macosArm64`;
deployment targets iOS 17.0 and macOS 14.0). `swift/PizcoSwift` is a SwiftPM package on top of it:
an `actor Session`, a pull `AsyncSequence` of run events, and Swift protocols for a host-authored
tool, store, policy and model adapter. See
[ADR 0008](docs/decisions/0008-swift-facade-and-apple-packaging.md).

**Images from Swift.** A run's user message can hold ordered `UserPart`s: `.text(String)` and
`.image(ImageRef)`. The adapter declares what it accepts with an `ImageInput`, passed as the
trailing `imageInput:` of `ModelAdapter.host` or `ModelAdapter.http`. With none, an image is
refused at send with `unsupported_input`. The session reads the bytes from your `ImageSource`,
which uses a pull shape:

- `open(id:) async throws -> (any ImageReader)?` returns nil when you no longer have the image;
- `read(maxBytes:) async throws -> Data?` returns at least one and at most `maxBytes` bytes, or nil
  at the end;
- `close() async` is called exactly once per opened reader.

The runtime asks for at most 65 536 bytes per read. Returning more than `maxBytes`, or an empty
`Data`, fails the run with `image_unavailable`. A cancelled run cancels the read's task, and
`close()` follows once that read has returned. A negative `ImageInput` limit is refused by
`ModelAdapter.http`, which throws `CreateFailure.adapter`; `ModelAdapter.host` cannot report it,
reads it as 0, and every image of an accepted media type sent through it then fails
`image_limit_exceeded` (R-492).

The example below is
[`ImageDocExampleTests`](swift/PizcoSwift/Tests/PizcoSwiftTests/ImageDocExampleTests.swift), which
`swift/PizcoSwift/build.sh` compiles and runs; it uses the scripted adapter from `PizcoScripted`:

```swift
/// Serves images from memory, in reads of at most `maxBytes`.
struct MemoryImageSource: ImageSource {
  let images: [String: Data]

  func open(id: String) async throws -> (any ImageReader)? {
    guard let data = images[id] else { return nil }
    return MemoryImageReader(data: data)
  }
}

actor MemoryImageReader: ImageReader {
  private let data: Data
  private var position = 0

  init(data: Data) { self.data = data }

  func read(maxBytes: Int) async throws -> Data? {
    guard position < data.count else { return nil }
    let end = min(data.count, position + maxBytes)
    defer { position = end }
    return data.subdata(in: position..<end)
  }

  func close() async {}
}

// The image your app holds, and its reference: the compressed file's size and SHA-256.
let photo = Data((0..<16).map { UInt8($0) })
let ref = ImageRef(
  id: "photo-1", mediaType: "image/png", byteCount: Int64(photo.count),
  sha256: SHA256.hash(data: photo).map { String(format: "%02x", $0) }.joined())

// The adapter declares the image input its model accepts.
let scripted = ScriptedAdapter([.respond(text: "A photo.")])
let adapter = ModelAdapter.host(
  scripted, identity: "scripted",
  imageInput: ImageInput(
    mediaTypes: ["image/png"], maxImagesPerRequest: 1, maxBytesPerImage: 5_242_880,
    maxBytesPerRequest: 5_242_880))

let session = try Session(
  config: SessionConfig(instructions: "Describe images."),
  adapter: adapter,
  imageSource: MemoryImageSource(images: ["photo-1": photo]))

let outcome = await session.run(
  parts: [.text("What is in this photo?"), .image(ref)], sink: { _ in })
```

The test then checks that the run completed with `A photo.`, that the model was called once, and
that the request carried the photo's bytes.

A Swift-authored adapter receives `HostModelRequest` format 2. Its `images` carry the bytes of
every image the messages reference. The facade's limits, failure codes and contract are those of
[ADR 0014](docs/decisions/0014-publication-and-image-input.md#bridges).

A fourth product, `PizcoLlama`, adds embedded llama.cpp inference: an `actor LlamaEngine` over the
`pizco-model-llama` C shim and an adapter that speaks the shared action protocol through the
framework's `LlamaBridge`. It links the upstream llama.cpp XCFramework at the pinned build, which
has no iOS Simulator slice, so it builds for the device and the Mac only; `PizcoSwift` and
`PizcoScripted` link no engine and build everywhere. Build its binaries with:

```bash
./gradlew :pizco-model-llama:buildNativeApple
```

Build the framework and check its exported surface:

```bash
./gradlew :pizco-interop-apple:assemblePizcoReleaseXCFramework :pizco-interop-apple:headerCheck
```

`headerCheck` parses the generated `Pizco.h` and fails if it declares anything outside the reviewed
allow-list in `pizco-interop-apple/exported-symbols.txt`, or if a signature names a core, Arrow,
coroutines or serialization type, or uses a generic.

Run the Swift consumer suite. The script assembles the XCFramework first, then runs `xcodebuild
test` on macOS and on the first eligible iPhone simulator, printing the toolchain versions, a
product-based proof that the tests linked the freshly built framework, and each destination's
skipped count:

```bash
swift/PizcoSwift/build.sh
```

The engine contract suite needs the pinned GGUF and is skipped, visibly, without it:

```bash
PIZCO_LLAMA_MODEL=~/models/Qwen3-1.7B-Q4_K_M.gguf swift/PizcoSwift/build.sh
```

Package a release (zip, `swift package compute-checksum`, and a `Package.swift` template). It
uploads nothing and tags nothing; publishing is a maintainer action:

```bash
swift/PizcoSwift/release.sh
```

**What the consumer proves.** Thirty-six tests per destination, against the packaged artifact
through SwiftPM under strict concurrency with warnings as errors: a Swift-authored tool round trip
with core's idempotency key, business validation and repair, operation-key deduplication, streamed
deltas in core order, cancellation initiated from Swift and from Kotlin, cancel-before-start, a
late commit after cancellation leaving the unresolved-write barrier in place, confirmation approve
and reject, recovery and reconciliation, the four store failure kinds with a concurrent
compare-and-set, session recreation over a Swift file store with a contiguous revision chain,
registration and schema rejection, close races, a stalled and an abandoning consumer, a full event
buffer with nobody reading, the acknowledged-emitter contract, enum parity, and push delivery
through a Swift `EventSink`.

**What it does not prove.** It is **session recreation, not process death** — the tests drop the
`Session` object and rebuild it over the same store; no process is killed, and process-death
recovery is milestone 3.3. It is **iOS Simulator and macOS evidence, never device evidence**. And
it uses a scripted in-Swift model adapter, so it says nothing about a real model.

**Live subset (maintainer procedure).** Four of the thirty-six tests talk to a locally served model
and report themselves as *skipped* — never as passed — unless the environment is set. CI never sets
it. On macOS the six model-gated `PizcoLlama` engine contract tests skip the same way without
`PIZCO_LLAMA_MODEL`, which is why the script reports ten skips there and four on the simulator. The maintainer ran it on 2026-09-14 against local Ollama (`qwen3.8:27b-mlx`) on macOS and on the
iPhone 16 / iOS 18.4 Simulator, with the command recorded in
[docs/evidence/2026-09-14-apple-live.md](docs/evidence/2026-09-14-apple-live.md):

```bash
PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 PIZCO_HTTP_MODEL=qwen3.8:27b-mlx \
  TEST_RUNNER_PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1 TEST_RUNNER_PIZCO_HTTP_MODEL=qwen3.8:27b-mlx \
  bash swift/PizcoSwift/build.sh
```

`PIZCO_HTTP_API_KEY` is optional. The result is labelled by target in ADR 0008: macOS and iOS
Simulator evidence, never device evidence.

## Android consumption

`examples/android` is a standalone Gradle build — its own settings, wrapper and properties — holding
a small Compose application that uses `pizco-core` directly. There is no helper library: the app
writes its own tool, policy, `SessionStore` and ViewModel ownership over the core API, and the
friction that produced is recorded in
[ADR 0009](docs/decisions/0009-android-consumer-and-maven-packaging.md).

The build has two modes. In **iteration mode** it includes the library build, so a change to
`pizco-core` is picked up immediately:

```bash
cd examples/android && ./gradlew :app:testDebugUnitTest
```

In **evidence mode** it resolves `es.wiyarmir.pizco:pizco-core` and `…:pizco-model-http` from a
fresh, build-local Maven repository and nothing else — never `mavenLocal()`, never the source tree.
That is what the evidence script does, end to end:

```bash
examples/android/build.sh
```

It publishes `pizco-core`, `pizco-model-http` and `pizco-model-llama` into a `mktemp -d`
repository, refuses to start against an emulator already running on the managed device's own AVD,
then runs `:app:verifyPizcoResolution :app:testDebugUnitTest :app:api34DebugAndroidTest` and the
`deathtest` module's `:deathtest:api34DebugAndroidTest` against that repository alone and prints the
record: the resolved coordinates with the SHA-256 that matched
each published file, the revision, the emulator AVD, API level, ABI and system image, and
executed / skipped / failure counts per suite. `verifyPizcoResolution` fails if any Pizco component
resolves to a project instead of a module, is at the wrong version, or is not byte-identical to a
file in the evidence repository. CI runs this step.

**What the consumer proves.** Twenty-three instrumented cases on a headless Pixel 6 / API 34 AOSP
arm64-v8a Gradle Managed Device, two process-death cases from the separate `deathtest` module (see
"Embedded inference" below), plus 94 JVM unit tests for the domain, the durable store and ledger,
the admission slot, the adapter factory and the device scenarios: a host-authored tool round trip carrying core's idempotency key,
business validation and repair, operation-key deduplication against an intentional repeat, streamed
deltas in core order, cancellation of a WRITE both after and before its commit with the unresolved-
write barrier and its two recoveries, a cancelled READ leaving no barrier, confirmation rejected
then approved, an active recovery pause surviving session recreation against historical
reconciliation after an abort, four store failure kinds including a concurrent compare-and-set on
the real file store, session recreation over the same store with contiguous revisions, recreation
refused while an operation runs, activity recreation keeping the same run and executing the tool
once, and a Compose interaction from typing to streamed text.

**What it does not prove.** It is **emulator evidence, never device evidence** — one API level, one
ABI, one AOSP image. The consumer subset itself is **session recreation, not process death**: it
drops the `Session` and recreates the `Activity` without killing anything; the process-death claim
belongs to the `deathtest` cases alone. The deterministic subset uses a scripted adapter, so it says
nothing about a real model.

**Live subset (maintainer procedure).** Four instrumented cases talk to a locally served model
through the OkHttp adapter and report themselves as *skipped* — never as passed — unless the
endpoint and model are supplied. CI never supplies them. The maintainer ran them on 2026-09-15
against local Ollama `qwen3.8:27b-mlx` on the API 34 AOSP arm64-v8a emulator: all four live cases
passed alongside the scripted cases, with the exact Gradle invocation, artifact hashes, source
revision and every run outcome recorded in
[docs/evidence/2026-09-15-android-live.md](docs/evidence/2026-09-15-android-live.md). That run
invoked the Gradle tasks directly. The script form below runs the same tasks under the emulator
guard and fails if any live case was skipped; it has not itself been run against a server in this PR:

```bash
PIZCO_LIVE=1 PIZCO_LIVE_BASE_URL=http://10.0.2.2:11434/v1 PIZCO_LIVE_MODEL=<model> \
  examples/android/build.sh
```

`PIZCO_LIVE_API_KEY` is optional and travels only as an instrumentation argument and a request
header — never into `BuildConfig`, never into a log. This is emulator evidence through a local
server, never device evidence, and session recreation, not process death.

## Browser consumption

`examples/browser` is a standalone Gradle build holding a Kotlin/JS browser application that
consumes the published JS artifacts of `pizco-core`, `pizco-model-http`, `pizco-testing` and
`shared-domain`, and persists sessions and domain state in IndexedDB. It establishes nothing about
consuming Pizco from plain JavaScript or TypeScript. The evidence run publishes the four modules
into a fresh repository, checksum-matches what resolves, and runs the unit tests in headless Chrome
and the deterministic Playwright scenarios in bundled Chromium:

```sh
examples/browser/build.sh
```

Requirements and the live path are in the [browser README](examples/browser/README.md); the design
is [ADR 0012](docs/decisions/0012-browser-consumer-and-indexeddb-persistence.md).

## Embedded inference

`pizco-model-llama` is an optional module that runs a llama.cpp model **inside the application
process** through the ordinary `ModelAdapter` contract. Its `commonMain` is the shared action
protocol — one JSON envelope per turn (`respond`, `call`, `ask_user`), history reconstruction,
schema-to-GBNF conversion and incremental extraction of the visible text — with no native dependency
at all; the engine is one C ABI over llama.cpp with thin JNI and Swift bindings above it. The engine
build, model file, checksum, chat template and sampling are pinned in
`pizco-model-llama/pinned.properties`. The physical iPhone 13 mini feasibility spike confirmed
the unchanged 1.7B Q4_K_M pin on 2026-09-30 (R-228); model quality is evaluated separately. See [ADR 0010](docs/decisions/0010-embedded-inference.md) and the
[module README](pizco-model-llama/README.md).

The JVM suites build the shim from source and run the adapter contract against it. The two
model-gated suites need the pinned GGUF and report themselves as *skipped* — never as passed —
without it; CI never supplies one:

```bash
./gradlew :pizco-model-llama:jvmTest
PIZCO_LLAMA_MODEL=~/models/Qwen3-1.7B-Q4_K_M.gguf ./gradlew :pizco-model-llama:jvmTest
```

### Desktop evaluation

The evaluation harness gains `--adapter llama`, which loads the GGUF in-process and grades every
model response on three independent facts: envelope validity, argument validity against the tool
schema, and the domain effect. Constrained and unconstrained generation are the same prepared
request with and without the grammar, so they are comparable:

The [development run record](docs/evidence/2026-09-22-desktop-llama-prompt-tuning.md) contains the
executed command and all 84 attempts.

The script runs one invocation per mode and repeat, alternates the mode order, compares per repeat
with `compare --dimension mode`, and runs the six held-out tasks only when `PIZCO_FROZEN_COMMIT` is
set and equals `HEAD`. Every run set it writes is labelled *desktop llama.cpp on macOS,
model-quality evidence, not embedded*. The latest development run recorded 0 passed, 54 failed
and 30 human review. The [36 held-out attempts](docs/evidence/2026-09-30-desktop-llama-held-out.md)
at frozen commit `71c2f69` recorded 0 passed, 24 failed and 12 human review. Both partitions are
reported separately; the desktop evidence requirement is complete.

### The iOS example

`examples/ios/PizcoExample` is a SwiftUI application over the local `PizcoSwift` and `PizcoLlama`
products: a shopping list with a host-authored `add_item` tool, a confirmation policy, an app-owned
file session store, a durable list and ledger written temp-file-then-rename, and a recovery screen
that resolves a barrier from the ledger. The XcodeGen `project.yml` and the generated project are
both committed, and the project carries no development team.

```bash
examples/ios/build.sh
```

It regenerates the project, asserts the committed one matches, runs the unit tests and **both
process-death XCUITest cases** on the first eligible iPhone simulator, checks that the simulator app
links no llama.cpp symbols, and checks that a release build carries no gate, script name or launch
argument. The embedded device subset is not in that scheme and reports itself as a visible skip.

### The process-death tests

The same script on both platforms, driven from a separate process — UI Automator in
`examples/android/deathtest`, XCUITest on iOS. The app is launched with a script, a case name, a
gate and a storage namespace; at the gate it publishes a readiness node and suspends; the test kills
the process externally (`am kill` re-issued inside a bounded wait for the captured pid, never
`force-stop`; `XCUIApplication.terminate()` on iOS) and relaunches over the same namespace,
asserting a different process instance. It then asserts the recovery barrier naming the tool and the
operation key, that a send returns core's own `RunResult.Failed(invalid_resume)` with the barrier
still standing, the resolution the ledger produced — `DidNotHappen` before the commit,
`Succeeded(original output)` after it — and finally that a repeat of the same call executes once in
the first case and reports `ActionDeduplicated` in the second.

These examples establish **external termination and relaunch** on the labelled emulator,
simulator and physical-phone runs. They do not establish recovery from jetsam, power loss or an
arbitrary crash.

### Physical devices

The device scripts push the GGUF, verify its checksum on the phone, run the death cases and
embedded subset on a debug build, and pull per-attempt records. Both device matrices are debug
correctness runs; release-configuration device performance is not claimed (R-238). Executed commands and results are in the
[Pixel run4](docs/evidence/2026-09-30-pixel-11-pro-llama-run4.md) and
[iPhone record](docs/evidence/2026-10-05-iphone-13-mini-llama.md).

Pixel run4 passes the harness, including all six cancellation/reuse checks; 6 of 18 model-quality
tasks pass. The iPhone matrix completes all 24 attempts with zero harness failures and all six
cancellation/reuse checks passing; 12 of 18 model-quality tasks pass. The difference from Pixel run4 is observed, not explained or attributed (the backends differ, CPU against Metal, and run-to-run variance is already visible on the iPhone's partial matrix over three repeats); outcomes and metrics are not compared across platforms. The iPhone spike confirms
the unchanged 1.7B Q4 pin, and both physical iPhone death cases passed separately. Current outstanding work is in [the roadmap](docs/roadmap.md), and
measurement definitions are in [the evidence guide](docs/evidence/README.md).

## Corpus evaluation

Model quality is measured on frozen, held-out 100-task corpora, graded from application state by
frozen validators, with family-bootstrap intervals and blinded human-review packets. `corpus-v1`
(campaign `eval-1`) and `corpus-v2` (campaign `eval-2`) each ran 2,400 attempts on the macOS
desktop: the candidate Qwen3-1.7B Q4_K_M passed 0 of 1,200 both times, the reference Qwen3.8-27B
Q4_K_M 660 and 442 of 1,200. The corpus design, the campaign runner and the viability gate are in
[ADR 0013](docs/decisions/0013-corpus-evaluation.md); the runs are in the
[eval-1](docs/evidence/2026-11-25-corpus-v1-eval-1.md) and
[eval-2](docs/evidence/2026-11-27-corpus-v2-eval-2.md) records. This is desktop model-quality
evidence, not device evidence.

## Documentation

- [Getting started](docs/getting-started.md) — tool definition, a complete session example, and
  sending an image.
- [Runtime reference](docs/runtime-reference.md) — error codes, deadlines, write deduplication,
  recovery, and images.
- [Tool schemas](docs/schema-subset.md) — supported argument-schema features.
- [Development](docs/development.md) — build, formatting, and CI commands.
- [Testing strategy](docs/testing-strategy.md) — what the tests establish and what remains to measure.
- [Roadmap](docs/roadmap.md) — upcoming work and milestone criteria.
- [Design decisions](docs/decisions/0002-core-execution-contract.md) — execution contract and rationale.
- [ADR 0005](docs/decisions/0005-reference-application-and-scenario-runner.md) — the reference
  application, the scenario format, and how runs are graded.
- [ADR 0006](docs/decisions/0006-http-adapter-and-swift-probe.md) — the HTTP adapter, streaming
  failure semantics, fixtures, and what the API looks like from Swift.
- [ADR 0008](docs/decisions/0008-swift-facade-and-apple-packaging.md) — the Apple facade, its
  export boundary, the event and handshake contracts, and how the Swift package is built.
- [ADR 0009](docs/decisions/0009-android-consumer-and-maven-packaging.md) — the Android consumer,
  the Maven publications and the isolation assertion, ownership and recreation on Android, and the
  friction of consuming core directly.
- [ADR 0010](docs/decisions/0010-embedded-inference.md) — embedded llama.cpp inference: the shared
  action protocol, the engine boundary, admission and cancellation, the death-test design, the
  evaluation design, and what the evidence does and does not establish.
- [ADR 0007](docs/decisions/0007-initial-live-task-set.md) — the initial live task set and the
  `live` and `compare` runner modes.
- [ADR 0011](docs/decisions/0011-generated-sequences-and-reference-model.md) — generated operation
  sequences checked against an independent reference model.
- [ADR 0012](docs/decisions/0012-browser-consumer-and-indexeddb-persistence.md) — the Kotlin/JS
  browser consumer and IndexedDB persistence.
- [ADR 0013](docs/decisions/0013-corpus-evaluation.md) — the held-out corpora, the campaign runner
  and the viability gate; the search contract itself is in ADR 0005.
- [ADR 0014](docs/decisions/0014-publication-and-image-input.md) — publication to GitHub Packages,
  the release job and its verified consumers, and image input: references, the bounded reader,
  limits, session format 2 and history.
- [Evidence records](docs/evidence/README.md) — the measurement terms, the grading vocabulary and
  the labels every record uses.

## Inspiration

[Pi](https://github.com/earendil-works/pi) inspired the separation between the agent loop, tools,
and model integration. Erik Hellman's
[dinner planner assistant](https://github.com/ErikHellman/dinner-planner-assistant) inspired the
approach of exposing a few domain tools and keeping aggregation in application code.
Pizco is an independent implementation, with its own Kotlin API.

## License

[Apache-2.0](LICENSE).
