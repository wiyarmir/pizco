# 0009: Android consumer and Maven packaging

- Status: Accepted
- Date: 2026-09-14

## Context

Milestone 3.1 showed that an Apple application can consume Pizco through a Kotlin facade packaged
as an XCFramework ([ADR 0008](0008-swift-facade-and-apple-packaging.md)). Milestone 3.2 asks the
same question of Android, where the answer should be simpler: Android is a Kotlin platform, so an
app can depend on `pizco-core` directly. What had never been shown is that the modules *publish* —
that an ordinary application resolving `es.wiyarmir.pizco:pizco-core` from a Maven repository gets
something that works — and what consuming the core API feels like from a ViewModel with no helper
library in between.

The consumer is therefore two claims at once. The packaging claim: `pizco-core` and
`pizco-model-http` publish Gradle module metadata and Android artifacts that an AGP application
build resolves and runs against, with nothing coming from the source tree. The API claim: an app
owning a `Session` through a ViewModel can supply a host-authored tool, a policy and its own
`SessionStore`, stream events, cancel work mid-flight, resolve an unresolved write from its own
domain evidence, survive activity recreation and recreate its session over the same store — all in
core's vocabulary, with the friction recorded rather than papered over.

Milestone 3 was split on 2026-09-11: 3.1 the Apple consumer, 3.2 this ADR, 3.3 embedded inference
and process-death recovery.

### Research record (observations, not binding)

Toolchain actually used, from `gradle/libs.versions.toml`, `./gradlew --version` and the installed
SDK packages:

| | |
|---|---|
| AGP | 9.4.0 (`com.android.application` for the consumer, `com.android.kotlin.multiplatform.library` for the libraries) |
| Kotlin | 2.4.10, through AGP's built-in Kotlin support in the consumer |
| Gradle / JDK | 9.7.1 and JDK 21, in both builds |
| Consumer SDK levels | `minSdk` 26, `compileSdk` 36, `targetSdk` 36 |
| Compose / lifecycle | `compose-bom` 2026.06.01 (Compose 1.11.4), `androidx.lifecycle` 2.10.0 (R-117) |
| Emulator | Android Emulator 37.1.7, `system-images/android-34/default/arm64-v8a`, AVD `dev34_default_arm64-v8a_Pixel_6` |

What was observed while building it:

| Observation | Where it came from | What it ruled out or shaped |
|---|---|---|
| The AGP KMP library plugin publishes its `android` variant with no extra configuration: `publishAllPublicationsToEvidenceRepository` produced a root publication plus one per target, the root metadata pointing `androidApiElements-published` at the `-android` module | Task 1, on `pizco-core` and `pizco-model-http` | No `publishLibraryVariants`, no `androidLibrary { publishing { … } }`; the two `maven-publish` blocks are the whole packaging change |
| `Project.group`/`version` are `Object` and `Project.uri(Object)` unwraps no `Provider`: assigning the provider published the literal coordinates `provider(?)` | `./gradlew :pizco-core:properties -q` | `.get()` at configuration time on each Gradle property, which is configuration-cache clean |
| No public Gradle 9.7 API names the repository a component was served from, resolved artifacts live in `~/.gradle/caches/modules-2`, and Gradle caches an AAR under its metadata name (`pizco-core.aar`), not the repository file name | Task 2, `ResolvedComponentResult` / `ResolvedArtifactResult` / `ResolvedVariantResult` | Provenance is SHA-256 content equality against the evidence repository's own coordinate directory (R-115) |
| `content { includeGroup(...) }` only *permits* a repository to serve a group; google and mavenCentral stay eligible for it | Task 2's partial-repository negative | `exclusiveContent` for `es.wiyarmir.pizco`, so a missing artifact fails naming the evidence repository and nothing else |
| AGP 9.4 rejects `org.jetbrains.kotlin.android` outright, and without the Kotlin Gradle plugin `kotlin-test` resolves with no framework actual | Task 2, configuration failure then a compile failure | The consumer's plugin set, and `kotlin("test-junit")` (R-118) |
| Compose 1.12.x and lifecycle 2.11.0 declare `minCompileSdk=37` in their AAR metadata | Unzipping `META-INF/com/android/build/gradle/aar-metadata.properties` from the published AARs | The pinned Compose and lifecycle versions at `compileSdk = 36` (R-117) |
| `Session.open()` holds core's run lock for its whole body and `withRunLock` does not queue, so a `send` issued during the initial open comes back `RunResult.Busy` | Six of nine instrumented items failing on the API 34 device; invisible to the JVM suite, whose `StandardTestDispatcher` runs the init launch to completion first | Every admitted operation joins `initialOpen` before touching core (R-119), and a JVM regression test that must use `runCurrent()`, never `advanceUntilIdle()` |
| GMD reports an orphaned emulator on its own AVD as `gpuChoiceBasedOnGpuOptions: Selected GPU option 'auto-no-window' is not valid`; the real message, `Running multiple emulators with the same AVD`, is the next line | Launching the AVD by hand with AGP's flags | `build.sh` observes every visible emulator and refuses to start only against one running on `dev34_default_arm64-v8a_Pixel_6`; it kills nothing, because emulator lifecycle is GMD's (R-148) |
| A warm second evidence run finished in 2 s with `api34DebugAndroidTest` up to date and printed the previous run's counts as if they were its own | Task 5's first warm run | Per-task `--rerun` plus an assertion over Gradle's own output that neither test task was up to date, cached or skipped |
| AGP's managed-device JUnit XML has no `<skipped>` element: an `Assume` skip is a `<failure>` holding `AssumptionViolatedException`, an `@Ignore` an *empty* `<failure>` | Running `LiveSubsetTest` alone on the device, both ways | The skipped-check and the record classify per case by reading the failure text (R-125) |
| A live recreation assertion passed against a server that was never there: a run failing with `model_error` still writes to the store and so still advances the revision | The negative live run at an unreachable `http://10.0.2.2:1/v1` | Every live turn must end `RunResult.Completed`, and reopening must *not* advance the revision (R-126) |

## Decision

### Publications: what is produced, and what is claimed

`maven-publish` on `pizco-core` and `pizco-model-http` (and, since milestone 4.2, `shared-domain` and `pizco-testing`; ADR 0012), at `es.wiyarmir.pizco:<module>` and
version `pizcoVersion`. Each module publishes a root publication (Gradle module metadata over the
targets) and one target publication per target — `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`,
`macosArm64`, `js` (`shared-domain` has no `macosArm64`) — so the root metadata is complete.

Only the **root metadata and the `android` publication are consumed and tested**. The app's Android
classpaths select the Android variants; the JVM unit tests run against the classpath Gradle selects
for Android unit tests, which is the same Android variant, not the published `jvm` one. Apple
is **produced, not evidenced** (JS is evidenced since ADR 0012) — the Apple consumer of 3.1 is an XCFramework, not a
Maven artifact. Since milestone 5 the `jvm` variants are consumed by `examples/jvm` from a local staging repository on every push, and from GitHub Packages from the first release run at the `v0.1.x` checkpoint ([ADR 0014](0014-publication-and-image-input.md)).

`shared-domain` and `pizco-testing` are published since milestone 4.2 (ADR 0012); their JS variants,
and those of `pizco-core` and `pizco-model-http`, are consumed and checksum-verified by the browser
consumer. Apple Maven artifacts remain produced, not evidenced.

Since milestone 5 a tag-only release job publishes the four modules to GitHub Packages, and `examples/jvm` and `examples/android/remote` read them from there; its first run is at the `v0.1.x` checkpoint: see [ADR 0014](0014-publication-and-image-input.md).

One version number governs all of it (R-127). The root `allprojects` block, the published
modules and the consumer's `versionName` all read `pizcoVersion` from the library build's
`gradle.properties`. `Pizco.VERSION` is generated from it
(`:pizco-core:generatePizcoVersion`, M5), and the consumer's `PizcoArtifactTest` asserts
`BuildConfig.VERSION_NAME == Pizco.VERSION` against the resolved artifact.

### The isolation assertion

Evidence never uses `mavenLocal()`. `examples/android/build.sh` publishes into a fresh `mktemp -d`
and builds the consumer with `-PpizcoRepo=<that dir>`; `settings.gradle.kts` then declares that
directory with `exclusiveContent` for `es.wiyarmir.pizco` and does **not** `includeBuild("../..")`.
Without `-PpizcoRepo` the same build includes the library build instead, which is the iteration
mode.

`:app:verifyPizcoResolution` is what turns that arrangement into a claim. It walks five
classpaths — `debugCompileClasspath`, `debugRuntimeClasspath`, `debugUnitTestRuntimeClasspath`,
`debugAndroidTestCompileClasspath`, `debugAndroidTestRuntimeClasspath` — and fails unless the build
was configured with `-PpizcoRepo` (so no substitution is possible), no Pizco component resolves to
a `ProjectComponentIdentifier`, every Pizco module component is at `pizcoVersion`, and the file
Gradle resolved is **byte-identical (SHA-256)** to a file in the evidence repository's own
coordinate directory (R-115). Both coordinates must be present on the first four classpaths;
`debugAndroidTestRuntimeClasspath` is walked but exempt from that presence requirement, because AGP
resolves it to the instrumentation APK's own dependencies only (R-116). The report is written to
`app/build/pizco-resolution.txt` and the record prints it.

Content equality is not by itself a repository assertion. It is conclusive with the other two
facts: no included build is active, and `exclusiveContent` means no other repository may even be
asked for the group — proved negatively by an empty and by a partial evidence repository, both of
which fail listing the evidence repository as the only location searched.

### Direct consumption: no helper library

The app depends on `pizco-core`, on `pizco-model-http` for the live subset and on
`pizco-model-llama` for the embedded device subset (milestone 3.3), and on nothing else of
Pizco's. There is no `pizco-android` artifact, no lifecycle glue and no Compose bindings. Everything
the app needs — the tool, the policy, the store, the ViewModel ownership, the UI state — is written
in the example, and the friction that produced is recorded below as input to any later helper.

### The domain

`ShoppingList` is a **file-backed** repository with a committed-operation ledger, so every test
asserts a domain effect rather than generated text. `add_item` is the WRITE tool; `list_items` the
READ.

One JSON document under `filesDir/shopping/list.json` holds the items and the ledger, and one
coroutine `Mutex` makes "write the document, then publish the new snapshot" a transaction (design
§4.1). The write is temp file, `fsync`, rename; in-memory state is published **only after** it
succeeds, so ledger absence proves `DidNotHappen` and presence proves the effect. Each entry stores
the operation key, the item, the sequence number and the tool's own success output, which is what
lets the screen answer an uncertain write with `Succeeded(entry.output)` from the ledger rather than
a placeholder (R-133). Missing storage starts empty; unreadable storage raises `CorruptRepository`
and nothing is reset. The repository is constructed in the ViewModel's constructor and *loaded* by
`initialOpen`, because a constructor cannot suspend and reading the document is I/O (R-171); it
refuses to commit until that load succeeds.

The `add_item` operation key is `add_item:<request_id>`, a required input field the model mints per
intended addition and reuses on a retry (R-128): a retry deduplicates through core's
`ActionDeduplicated`, an intentional repeat of the same name and quantity carries a new id and
executes. The quantity ceiling of 99 is business validation in `Tool.validate`, deliberately **not**
a schema `maximum` — with the bound in the schema core rejected the call as `SCHEMA_INVALID` before
`validate` ran and the rule's own message never reached the model (R-129). `ShoppingPolicy` requires
confirmation above quantity 10 and never widens the tool set.

### Ownership, admission and recreation

`SessionOwner : ViewModel` creates and owns, in order: the repository, the store, the adapter handle
(adapter plus its close), the tool registry, the policy and the `Session`. `viewModelScope` is the
caller-owned scope.

`send`, `resume`, `recover`, `reconcile` and `recreateSession` share one admission slot: an
`AtomicReference<Job?>` claimed by `compareAndSet(null, job)` on a lazily started job and released
by the job's own completion handler (R-130). It is an atomic rather than a coroutine `Mutex`
because three of the five places that touch the slot cannot suspend — the entry points must answer a
Compose `onClick` synchronously, the completion handler runs on an arbitrary thread, and
`onCleared` cannot launch into the scope it is ending. `Phase.Closed` is terminal; a refusal records
`lastRefusal` and never touches `phase`, because the operation holding the slot is still running and
the screen must keep offering Cancel for it. `Deps` carries a `storeFactory` and a `toolsFactory`
because the app's own store cannot fail and its own tools cannot raise `ToolFailure.Uncertain`,
which two of the consumer items need.

`cancel()` cancels only the job in the slot and joins it — never the scope, which would take the
repository and the store with it. `recreateSession()` is refused while the slot is occupied and
replaces only the `Session`: same id, store, adapter, registry, policy and repository. It does not
reset `initialOpen`, and it need not, because it runs inside the slot and every admitted body has
already joined that open (R-131). `applySettings(config)` is the sixth operation and the same
replacement over a new adapter: it closes the handle in use, builds one from the factory and
rebuilds the `Session` over it, so settings saved in the sheet take effect in the app that is
running rather than in the next one launched (R-143). The adapter handle is therefore an
`AtomicReference` written only inside the slot; `onCleared()` closes the handle then installed
exactly once.

`config` is an `AdapterConfig` — `None`, `Http(HttpConfig)` or `Llama(modelPath, constrained)` —
and `AdapterFactory.create` is `suspend`, because building the embedded adapter loads a GGUF.
`AdapterHandle.close` is `suspend` for the same reason: `LlamaEngine.close()` refuses while a
generation is admitted. The first handle is therefore installed by `initialOpen` rather than by the
constructor, and `onCleared()` — which cannot suspend, and runs after `viewModelScope` is already
cancelled — cancels the operation in the slot, joins it and closes the handle on a small scope of
its own (R-171). Joining first is what makes the close safe: `LlamaAdapter` awaits the native loop's
exit under `NonCancellable`, so by the time the join returns the engine is free.

**The phase after a cancellation and after an open.** Neither has a `RunResult` to map, so both read
core's authoritative `SessionSnapshot`: `RECOVERY_REQUIRED` becomes `Phase.RecoveryRequired` from
the unresolved record, a `pendingConfirmation` becomes `Phase.AwaitingConfirmation`, anything else
`Idle` — except a `RECOVERY_REQUIRED` run naming no unresolved record, which is
`Phase.Failed("recovery_state_mismatch", …)`: there is no key to offer Resolve for, and saying so
beats pretending the barrier is gone (R-140). Core checkpoints a cancelled WRITE under its own
`NonCancellable` cleanup, so the
snapshot is published before `cancelAndJoin()` returns; deriving the phase from it never swallows
the `CancellationException`, which is rethrown as before. Reporting `Idle` after a cancelled write —
as the ViewModel first did — hid the barrier behind a screen that offers Resolve in
`Phase.RecoveryRequired` alone.

**What the screen shows as the answer.** Two fields, never merged (R-149).
`SessionUiState.streamedText` is the operation's streamed transcript — its `TextDelta`s, in order,
across every turn — and `terminalText` is what the operation's terminal result carried:
`Completed.text` or `AwaitingInput.question`, null for a result that says nothing. The screen draws
the transcript in the `streamed` node and the terminal message in an `answer` node, which
`displayAnswer(streamed, terminal)` hides when the terminal text is empty or already equal to the
accumulation, so a fully streamed answer appears exactly once. `RunResult.AwaitingInput` is also its
own `Phase.AwaitingInput(question)`, and the prompt field answers it with an ordinary `send`.
Historical note: R-141 filled an *empty* streamed display from the terminal result instead, which
discarded a question asked after a streamed preamble and any final answer the model did not stream.
`NoModelAdapter` also declares `structuredActions = true`: the capability gates whether core may
offer tool specs at all, and with two tools always registered a `false` there failed every send
`adapter_unsupported` before the adapter was reached (R-142).

On the screen, Cancel is enabled only in `Running` and **Recreate session in `Idle`, `Failed` or
`AwaitingInput`** — not in `Idle` alone. A failed `open()` (an incompatible store format, an I/O
error) leaves the owner in `Failed` with no session to work with, and recreation is the only action
that can get it out; gating recreation on `Idle` would strand the app in the one state it most needs
to leave. Recreating while a question is pending abandons that question: `AwaitingInput` is a
completed turn (core holds no run lock), the recreated session reopens the persisted state, and the
next `send` starts a fresh turn rather than answering the old prompt.

**The `initialOpen` race and its fix.** `Session.open()` holds core's run lock for its whole body,
and `withRunLock` does not queue: it answers `RunResult.Busy` at once. The ViewModel launches the
initial open outside the slot — admitting it would refuse the app's very first `send` — so a user
tapping Send on a freshly launched app raced it and lost. Six of nine instrumented items failed on
the device for this reason, and the JVM suite had never seen it because a `StandardTestDispatcher`
runs the init launch to completion before the test body starts. The fix is in the app, not in the
test: `initialOpen` is a `Job` and every admitted body begins by joining it (R-119). The JVM
regression test that pins it must advance the clock with `runCurrent()`, never `advanceUntilIdle()`,
which would fire core's own wall deadline on the parked store read and close the window under test.

### The store contract

`FileSessionStore(dir)`: one instance per ViewModel; one coroutine `Mutex` around the whole
load / compare / write transaction; all file I/O inside it, on the injected dispatcher; a write goes
to a temp file and is renamed over `sessions/<id>.json`; the state inside the envelope is encoded
and decoded by `SessionStateCodec`, so a missing `formatVersion` means 1, permanently, and migrates.

There is no OS file lock and no same-JVM registry. That is a deliberate narrowing of
`FilePlanRepository`'s three mechanisms (R-55): the example has a natural owner for its store, so
the coroutine-level transaction is the only boundary that exists, and stacking a process-level lock
on it would be the redundant mechanism AGENTS forbids. One store owner per process is the contract,
the `Mutex` is what makes compare-and-set atomic within it, and the atomic rename only protects the
file's integrity against a partial write.

### The evidence split for cancellation, and for recovery versus reconciliation

Cancelling a WRITE leaves core in one state and the host in two (R-133). Persisted, both cases are
identical: the action is `ActionStatus.Uncertain("cancelled during execution")`, `activeRun.phase`
is `RECOVERY_REQUIRED`, and a subsequent `send` is refused `Failed(INVALID_RESUME)` without
re-entering the tool. Only the host's ledger separates them. Cancelled *after* the handler
committed, the repository already holds the item and its entry, and the app answers
`recover(key, Succeeded(output))` — core records the supplied success and resumes generation without
re-executing. Cancelled *before* the commit, the repository holds nothing and the app answers
`recover(key, DidNotHappen(...))`, after which the model's retry of the same `request_id` executes
exactly once. A host never invents `Succeeded`. A cancelled READ leaves no barrier at all.

Recovery and reconciliation are different APIs over different state (R-134). A paused
`RECOVERY_REQUIRED` run survives session recreation — core's `normaliseInterrupted` returns it
untouched — and is resolved by `recover`; `reconcile` on a key still inside `activeRun` returns
`ReconcileFailure.NotUnresolved` and writes nothing. `reconcile` addresses archived records only,
which is what `recover(key, Abort)` produces: the run fails `RECOVERY_ABORTED`, `activeRun` is
cleared, and the `Uncertain` record survives in `completedActions`. A `send` in that window proves
the barrier survived — and the refusal is of the *action*, not the run: `dedupeOrExecute` blocks the
repeated operation with `ActionRejected(UNRESOLVED_WRITE)` before the tool is entered, while the run
itself starts and completes (R-124). Because core's `reconcile` rejects `Abort` with `require()`
rather than a `Left`, the ViewModel guards that one value before it reaches core.

### The emulator pin, and the GMD pitfalls

The device is a Gradle Managed Device pinned in the build (R-135): `device = "Pixel 6"`,
`apiLevel = 34`, `systemImageSource = "aosp"`, `require64Bit = true`, headless. That resolves to
`system-images/android-34/default/arm64-v8a`, the image installed on the maintainer's machine, and
to the AVD `dev34_default_arm64-v8a_Pixel_6`; no ATD image exists for API 34 here and headless
execution does not need one. `:app:api34DebugAndroidTest` is what runs — never
`connectedDebugAndroidTest`.

Three operational facts, each of which cost a diagnosis:

- An emulator left running on the same gradle-managed AVD makes GMD fail with
  `gpuChoiceBasedOnGpuOptions: Selected GPU option 'auto-no-window' is not valid`, a non-fatal
  warning AGP scrapes off the emulator's stderr. The real error is the next line: *Running multiple
  emulators with the same AVD*. **`build.sh` starts no emulator and kills none** (R-148): that
  lifecycle belongs to GMD, which starts its AVD and stops it with the task. All the script does is
  observe — every serial adb lists, with its name resolved as `getprop ro.boot.qemu.avd_name` first
  and `emu avd name` second, because the console answers nothing while a device is booting or
  shutting down — and **refuse to start** when one of those names is exactly
  `dev34_default_arm64-v8a_Pixel_6`, the AVD this configuration's managed device needs;
  `PIZCO_ALLOW_SHARED_EMULATOR=1` proceeds anyway and leaves the conflict to GMD. An unnameable
  emulator is not a conflict: it cannot be shown to be on that AVD. The classification lives in
  `examples/android/emulator-guard.sh` and `examples/android/tests/emulator-guard-test.sh` drives it
  against a fake `adb`, which `build.sh` runs as its first step. Historical note: an earlier
  ownership-by-enumeration rule (R-144) killed every serial that appeared during the run, which
  killed a developer's Android Studio AVD that came up mid-run.
- Both test tasks run with per-task `--rerun`, and the script then asserts over Gradle's own output
  that neither was reported `UP-TO-DATE`, `FROM-CACHE`, `SKIPPED` or `NO-SOURCE`. Without it a warm
  run prints an earlier run's counts as if they were its own.
- AGP's managed-device JUnit XML has no `<skipped>` element, so the record and the live check
  classify each case by reading its `<failure>` text: only an `AssumptionViolatedException` counts
  as a skip, an empty `<failure>` (AGP's `@Ignore` shape) as a failure (R-125).

### The test driver

The instrumented subset is driven by `runBlocking` on the instrumentation thread against the real
`Dispatchers.Main`; `Dispatchers.setMain` and `runTest` are not used (R-122). The subset
synchronises on `CompletableDeferred` gates a tool crosses on the ViewModel's own `Main.immediate`
scope and bounds every await with `withTimeout(10 s)`; inside a `TestScope` those bounds are virtual
time, which the scheduler advances the moment its own coroutines are idle — precisely what a test
parked on a device-side gate looks like, so every bound would fire immediately. Running against the
real looper is also the concurrency the app has: substituting a test dispatcher is exactly what hid
the `initialOpen` race from the JVM suite. The JVM unit tests keep `runTest` with a
`StandardTestDispatcher`, where the matching hazard is `advanceUntilIdle()` firing core's wall
deadline.

### Live verifiability

The endpoint, model and optional key reach the tests **only** as instrumentation arguments forwarded
from `-PpizcoLiveBaseUrl` / `-PpizcoLiveModel` / `-PpizcoLiveApiKey`, never as `BuildConfig` fields,
so an installed build carries no endpoint and no key from a live run (R-59). Cleartext is permitted
only by the debug manifest's network-security config, for `10.0.2.2`; the release manifest names no
config and sets no flag, so a release build cannot talk to plain HTTP. `PIZCO_LIVE=1` fails the run
if any live case was skipped or failed, and the record prints the resolved coordinates, the
revision, the emulator API level and ABI, the model identity and per-suite counts (R-136).

Two negatives prove the gate rather than assuming it: a dry run against a report in which every live
case skipped is refused with exit 1, and a real `PIZCO_LIVE=1` run against an unreachable
`http://10.0.2.2:1/v1` fails all four live cases — none skipping — and exits 1.

### Labels

- **Emulator evidence, never device evidence.** One API level, one ABI, one AOSP image, headless.
  Physical devices are milestone 3.3.
- **Session recreation, not process death.** Item 12 recreates an `Activity` and items 10 and 11
  replace the `Session` over the same store. No process is killed; process-death recovery is 3.3.
- **Live evidence recorded on 2026-09-15.** All four live cases passed against local Ollama
  `qwen3.8:27b-mlx` on the API 34 AOSP arm64-v8a emulator, alongside 23 scripted/UI cases and
  48 JVM unit tests, with zero skips or failures. The first two runs exposed the test assertions
  corrected in R-146 and R-147. Commands, artifact hashes, source revision and all run outcomes are
  in [the maintainer report](../evidence/2026-09-15-android-live.md). Direct Gradle tasks bypassed
  the evidence script's still-reviewed emulator cleanup.

## Contract equivalence with the Apple consumer

The Android subset is the same list of claims as 3.1's, in core's own vocabulary, minus the items
that exist only because the Apple boundary exists (event buffering, the host-call handshake, enum
parity, the acknowledged emitter) and plus the two that exist only on Android (activity recreation,
Compose interaction). Apple items are the numbered sections of ADR 0008's contract table.

| Claim | Android item | Apple item (ADR 0008) |
|---|---|---|
| Host tool round trip, core's idempotency key | 1 | 1 |
| Business validation and repair | 2 | 2 |
| Operation key: retry deduplicates, intentional repeat executes | 3a, 3b | 3 |
| Streamed deltas in core order, terminal result last | 4 | 4 |
| Cancellation of a WRITE, committed before the gate | 5 | 5, 8 |
| Cancellation of a WRITE, before the commit | 5b | 8 |
| Cancellation of a READ, no barrier | 6 | 6, 7 |
| Confirmation: reject then approve | 7 | 9 |
| Recovery of an active pause; historical reconciliation | 8a, 8b, 8c | 10 |
| Store failures: conflict, I/O, incompatible format, concurrent CAS | 9 | 11 |
| Session recreation over the same store, contiguous revisions | 10 | 12 |
| Recreation refused while an operation is active | 11 | 14 |
| Activity recreation keeps the run and executes the tool once | 12 | — (no equivalent) |
| Compose interaction: type, send, stream, cancel enablement | 13 | — (no equivalent) |
| Live subset against a locally served model | 14 | 20 |
| Registration and schema rejection; event buffering; handshake races; enum parity | — (facade concerns) | 13, 15–19 |

## Friction from consuming core directly

Recorded as observations for a later helper artifact. None of it blocked the milestone.

- **`Session.reconcile` uses `require(resolution !is Abort)`** where every other failure of the same
  call is an `Either`. A host forwarding a user's choice must special-case one enum value in code
  instead of handling one more `Left`; `reconcile` is the only session entry point whose contract is
  partly a precondition and partly a value.
- **`PendingConfirmation` carries `arguments: JsonObject`, not the decoded input.** To show
  "Add 20 × milk?" with a typed quantity the app re-reads the raw JSON, though core had decoded and
  validated that same input into an `AddItemInput` moments earlier.
- **`ModelAdapter` says nothing about ownership of injected resources.** `OpenAiChatAdapter`'s KDoc
  says its `HttpClient` is caller-owned and a `LlamaEngine` owns a loaded model; the interface
  offers no general way to learn that, so the app invented an `AdapterHandle(adapter, close)` to
  carry the obligation — and had to make that `close` suspending once one of the resources was a
  native engine.
- **Core has no no-input tool shape.** `Tool<I, O>` requires an `inputSerializer`, so `list_items`
  declares a `@Serializable object NoInput` and an empty object schema. Every host writing a READ
  tool will invent that placeholder.
- **`SessionStore`'s KDoc was silent on the format-version check** and on `PizcoJson` omitting
  `formatVersion` at the default, so a host writing a store from the interface alone would never
  produce `IncompatibleFormat`. Fixed in this PR (R-137). The milestone makes **no** behavioural
  change to core: the only edits under `pizco-core` are that KDoc and the `Pizco.VERSION` literal
  (R-127).
- **`Session.open()` holds the run lock non-queuing**, so an early `send` gets `Busy`. Every host
  that opens asynchronously will need the R-119 pattern; nothing in core's KDoc points at it.
- **A tool-level gate needs `ToolContext`.** The example's `ToolHooks` had to grow core's
  `ToolContext` for the idempotency-key assertion and the gated cancellation items to share one
  suspension point (R-120). App-side, but it is what a testing helper would have to provide.
- **A post-launch injection seam.** `MainActivity` builds its owner in `onCreate`, so an
  instrumented test that must hand it a scripted adapter has to reach the factory *before* the
  activity exists; the app carries a nullable `depsOverride` static for that, asserted null again by
  every teardown (R-123). A published helper could offer something better than a static.

Expected, and confirmed as non-issues: the sealed `RunResult` shape; `EventSink` invoked inline on
the run coroutine; `ValidatedAction.input: Any?` needing a type test in a policy; `Schema.Int`
bounds being `Long` against an `Int` field; `Conflict(current)` being nullable; `either { }` needing
explicit type arguments around a nullable `load`; and Kotlin context parameters — including
interface delegation across a context-parameter member — compiling in the consumer with no opt-in
flag under AGP's built-in Kotlin.

## Consequences

- Pizco has publishable Android artifacts, and one command proves an application build resolves and
  runs against them with nothing from the source tree. The `jvm`, Apple and JS publications exist
  but carry no consumer evidence.
- The example is the working answer to "how do I hold a `Session` on Android": ownership, admission,
  cancellation, recovery and recreation are all written out in an app, not in a library, and the
  places where that hurt are listed above rather than hidden behind a helper nobody reviewed.
- CI runs the whole evidence path — publish, isolate, unit tests, twenty instrumented cases on an
  API 34 emulator — on every push, on the self-hosted runner. The workflow's `Set up Android SDK`
  step installs `platform-tools`, `emulator` and `system-images;android-34;default;arm64-v8a`, so
  the job declares what it needs rather than inheriting it from the machine (R-139). It always
  re-runs
  both test suites by design, so the step is never a fast no-op.
- The consumer trails current AndroidX by about three months of Compose and one lifecycle minor,
  because `compileSdk` stays at 36 (R-117). Raising it is a deliberate amendment, on the roadmap.
- The live run establishes interoperability with one locally served model on the emulator.
  Nothing here establishes process-death recovery, physical-device behavior, embedded inference,
  or repeated-run model reliability. Unconfigured runs still skip the four live cases.

## Commands

Run on the implementer's machine at the head of `m3-2-android-consumer`, all exit 0:

```
./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test \
  macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test
examples/android/build.sh
swift/PizcoSwift/build.sh
spikes/swift-probe/run.sh
git diff --exit-code -- spikes/swift-probe/direct-probe.log
```

and, in the consumer build's iteration mode (the included build, no evidence repository):

```
cd examples/android && ./gradlew :app:testDebugUnitTest
```

`examples/android/build.sh` runs the emulator-guard test, publishes into a fresh repository, prints
every emulator adb can see and refuses to start against one running on this configuration's own AVD
(R-148), runs `:app:verifyPizcoResolution :app:testDebugUnitTest :app:api34DebugAndroidTest` against
that repository alone, asserts both test tasks actually executed, and prints the evidence record:
resolved coordinates with their checksums, the revision, the emulator AVD, API level, ABI and system
image, and executed/skipped/failure counts per suite. Those unconfigured implementation runs
reported the live subset as skipped. The configured maintainer run and its direct Gradle commands
are recorded in [the live evidence report](../evidence/2026-09-15-android-live.md).
