# Milestone 3.2 — Android consumer and Maven packaging

Status: draft for design review · 2026-09-14 · branch `m3-2-android-consumer` · PR #9

## Goal

Show that an ordinary Android application consumes Pizco as published Kotlin artifacts: a small
Compose app owns a `Session` through a ViewModel, supplies a host-authored tool, a policy and an
app-owned `SessionStore`, streams events, cancels the active operation, survives activity
recreation, and recreates its session over the same store. Prove it with instrumented tests that
run against artifacts resolved from a fresh, build-local Maven repository on an API 34 emulator,
with a scripted adapter in CI and the HTTP adapter against a local server when requested.

Milestone 3 split (2026-09-11): 3.1 Apple consumer (done, ADR 0008); 3.2 this spec; 3.3 embedded
inference on named devices and process-death recovery.

## Exit evidence (roadmap)

Packaged-artifact Android consumer passes the consumer subset on an API 34 emulator with every
Pizco dependency resolved from published modules; the live subset ran against a local server on
the emulator and is labelled emulator evidence, never device evidence.

## Decisions taken with the maintainer (2026-09-14)

- Packaging: the consumer is a standalone Gradle build that includes the library build for
  iteration and resolves published coordinates for evidence. Evidence uses a **fresh build-local
  Maven repository**, never `mavenLocal()` (a developer convenience only), and asserts that no
  Pizco project substitution is active.
- Consumer form: a minimal Compose app plus instrumented tests; the tests are the consumer subset.
- API layer: the app uses `pizco-core` directly; no helper library. Friction is recorded as findings.
- Published set: `pizco-core` and `pizco-model-http` only. `shared-domain` and `pizco-testing`
  stay internal; the app carries its own domain and its own scripted adapter for tests.
- Adapters: scripted in CI; HTTP over the OkHttp engine against local Ollama when requested.
- minSdk 26; emulator API 34, AOSP (`default`) system image, arm64-v8a — the image installed on the
  maintainer's machine. No ATD image is available for API 34 on this host; headless execution does
  not need one. Compose interaction tests only; no hardware-rendered screenshot evidence.
- Review adjustments (applied throughout): isolated Maven evidence with explicit publications;
  an operation-key design that survives retries but distinguishes intentional repeats; precise
  ownership (ViewModel owns session, repository, store and HTTP client; Cancel cancels the active
  operation's child job; activity recreation retains the owners; session recreation replaces only
  the `Session` after active work finished or was cancelled and joined; the repository is retained
  across recreation); a narrow file-store contract (one shared instance, one coroutine `Mutex`
  around the whole read/compare/write transaction, file I/O on `Dispatchers.IO`, atomic
  replacement for file updates, no OS locks or registry); a pinned, available emulator image;
  gated rather than sleeping cancellation tests asserting caller behaviour, persisted
  unresolved-write state, subsequent write blocking and recovery separately, in core's own
  vocabulary; verifiable live execution (explicit instrumentation-argument forwarding, cleartext
  HTTP in debug only, a requested live run fails if its tests were skipped, recorded coordinates,
  revision, emulator API/ABI, model identity and live-test counts).

## 1. Layout

```
examples/android/                       standalone Gradle build (own settings, wrapper, gradle.properties)
  settings.gradle.kts                   version catalog from ../../gradle/libs.versions.toml; includeBuild("../..") unless -PpizcoRepo is set; then maven { url = pizcoRepo } for group es.wiyarmir.pizco
  build.gradle.kts, gradle.properties   AGP application plugin, Kotlin Android, Compose compiler plugin
  app/                                  applicationId es.wiyarmir.pizco.example, minSdk 26, compileSdk 36
    src/main/kotlin/es/wiyarmir/pizco/example/
      domain/    ShoppingList (repository), AddItemTool, ListItemsTool, ShoppingPolicy
      store/     FileSessionStore
      session/   SessionOwner (ViewModel), SessionUiState, EventCollector
      ui/        SessionScreen (Compose), MainActivity
      config/    HttpConfig (debug-only local settings), AdapterFactory
    src/main/AndroidManifest.xml  (no cleartext); src/debug/AndroidManifest.xml (android:networkSecurityConfig only, permitting cleartext for 10.0.2.2)
    src/androidTest/kotlin/...    ConsumerSubsetTest, ActivityConsumerTest, LiveSubsetTest, FailingStore, Gates, Fixtures
    src/sharedTest/kotlin/...     ScriptedModelAdapter (test copy) and StoredSessions, wired by app/build.gradle.kts into BOTH the test and androidTest source sets
    src/test/kotlin/...           pure-Kotlin unit tests for domain, store, admission and HttpConfig
  build.sh                              evidence run (see §5); prints the record
pizco-core/build.gradle.kts, pizco-model-http/build.gradle.kts   maven-publish (see §2)
gradle.properties                       pizcoGroup=es.wiyarmir.pizco, pizcoVersion=0.1.0
```

The root target matrix is unchanged; the consumer build never touches it.

## 2. Publications (binding)

`maven-publish` on `pizco-core` and `pizco-model-http` only. Each Kotlin Multiplatform module
produces a **root publication** (Gradle module metadata pointing at the targets) and one
**target publication** per target; for these modules that is `jvm`, `android` (the AGP KMP library
plugin's release variant), `iosArm64`, `iosSimulatorArm64`, `macosArm64`, `js`. All of them are
published so the root metadata is complete, but only the **root metadata and the `android`
publication** are *consumed and tested* by this milestone: the app's Android classpaths select the
Android variants. The `jvm`, Apple and JS publications are **produced, not evidenced** (the
`app/src/test` JVM unit tests exercise app code against the Android-variant classpath Gradle
selects for unit tests, not the published `jvm` variant; the Apple consumer is the XCFramework of
3.1). A JVM artifact consumer is a follow-up. Coordinates: `es.wiyarmir.pizco:pizco-core`
and `es.wiyarmir.pizco:pizco-model-http`, version `pizcoVersion`. Publishing task for evidence:
`./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo=<fresh dir>` where the
`evidence` repository is declared from that property; `publishToMavenLocal` remains for developers.

The consumer asserts isolation with a Gradle task `verifyPizcoResolution` in `app`: it walks
`debugCompileClasspath`, `debugRuntimeClasspath`, `debugUnitTestRuntimeClasspath`,
`debugAndroidTestCompileClasspath` and `debugAndroidTestRuntimeClasspath` (every classpath the
evidence run executes against), requires every `es.wiyarmir.pizco:*` component to be a
`ModuleComponentIdentifier` at `pizcoVersion` (never a `ProjectComponentIdentifier`, never a
substituted included build) whose resolved artifact is **byte-identical (SHA-256) to a file in the
evidence repository's coordinate directory** — no public Gradle API names the repository a component
came from, and neither cache paths nor cached file names are informative (R-115). Both coordinates
must be present on the first four classpaths; `debugAndroidTestRuntimeClasspath` is walked but
exempt from that presence requirement, because AGP resolves it to the instrumentation APK's own
dependencies only (R-116). The task writes the resolved list to `build/pizco-resolution.txt`. The
evidence repository is declared with `exclusiveContent` for the group, so no other repository may
serve it. The evidence script fails if this task fails or if `-PpizcoRepo` is unset.

## 3. The app

**Domain.** `ShoppingList` is an in-memory repository owned by the ViewModel (retained across
activity and session recreation) with `items: StateFlow<List<Item>>` and a committed-operation
ledger like the dinner planner's, so tests assert effects, not text. Two tools:

- `add_item` (WRITE): input `{ "name": string, "quantity": integer >= 1, "request_id": string }`.
  **Operation key** = `add_item:<request_id>`. The model is instructed (in the session instructions
  and the tool description) to mint a fresh `request_id` per intended addition and to reuse it when
  retrying the same addition after a failure. A retry with the same `request_id` therefore
  deduplicates (core's `ActionDeduplicated`); a new intended addition of the same name and quantity
  has a new `request_id` and executes. Business validation rejects blank names and quantities over
  99 with `ValidationResult.Invalid`. The scripted adapter in tests mints deterministic ids.
- `list_items` (READ): no input; returns the current items.

**Policy.** `ShoppingPolicy` requires confirmation for `add_item` when `quantity > 10`, allows
otherwise, and never widens the tool set.

**Store.** `FileSessionStore(dir)`: one instance per ViewModel; a coroutine `Mutex` around the whole
load / compare / write transaction; file I/O on `Dispatchers.IO`; state written to a temp file then
atomically renamed over `sessions/<id>.json`, with the revision inside the file. Atomic replacement
protects the file's integrity; the `Mutex` is what makes compare-and-set atomic within this
process. No OS locks, no registry: the example supports one store owner per process by design, and
the KDoc says so. Format-version mismatch → `StoreFailure.IncompatibleFormat`; unreadable file →
`StoreFailure.Io`; revision mismatch → `StoreFailure.Conflict(current)`.

**Ownership.** `SessionOwner : ViewModel` owns, in this order of creation: the `ShoppingList`, the
`FileSessionStore`, the `HttpClient` (when the HTTP adapter is selected), the `ModelAdapter`, and
the `Session`. `viewModelScope` is the caller-owned scope. `send(text)`, `resume(decision)`,
`recover(...)` and `reconcile(...)` are *operations* sharing one admission: a coroutine `Mutex`
guards a single `activeOperation: Job?` slot; an operation is admitted only when the slot is empty
(otherwise the call is refused with a `Busy` UI state and does not touch core), the launched child
job is stored in the slot, and the slot is cleared by the job's completion handler. A second call
therefore cannot replace the active job handle while the first is running. `cancel()` cancels
**the job in the slot only** and joins it; the ViewModel scope, repository, store and client live
on. Activity recreation retains
the ViewModel and therefore every owner and any active operation. `recreateSession()` waits for the
active operation to finish or be cancelled and joined, then replaces only the `Session` (same id,
same store, same adapter, same repository) and calls `open()`; it is refused while an operation is
active. `applySettings(config)` is the same replacement over a *new* adapter: it closes the handle
in use, builds one from the factory, rebuilds the `Session` over the same store, repository,
registry and policy, and opens it — an ordinary admitted operation, so it is refused while a run is
active, and the only way saved settings reach the owner that is running (R-143). `onCleared()`
cancels the active operation, closes the HTTP client, and lets the scope end.

**Events and UI state.** `SessionUiState(streamedText, terminalText, items, phase: Idle|Running|AwaitingConfirmation(prompt, actionKey)|AwaitingInput(question)|RecoveryRequired(actionKey, toolName)|Failed(code, message), revision, lastRunSummary, adapterIdentity)`
in a `StateFlow`. An `EventSink` appends `TextDelta` text, notes `ConfirmationRequired` and
`RunFinished`. **The displayed answer**: the two are kept apart (R-147). `streamedText` is the
operation's streamed transcript; `terminalText` is what the terminal result carried
(`Completed.text`, `AwaitingInput.question`, null otherwise). The screen draws the transcript in the
`streamed` node and the terminal message in an `answer` node, which `displayAnswer(streamed,
terminal)` hides when the terminal text is empty or already equal to the accumulation — so a fully
streamed answer shows once, while a question asked after a streamed preamble, and a final answer the
model did not stream, are shown rather than discarded. An `AwaitingInput` run is its own phase and
the prompt field answers it with an ordinary `send`. The phase after a cancellation and
after every `open()` is derived from core's `SessionSnapshot`, not assumed to be `Idle` (R-140). `SessionScreen` shows the prompt field, streamed text, the answer block, the item list, Cancel while
running, Approve/Reject when awaiting confirmation, Resolve when recovery is required, and
Recreate session when the phase is `Idle`, `Failed` **or** `AwaitingInput` — a failed `open()` leaves no usable
session, and recreation is the only action that recovers from it. Text is never the assertion target in tests.

**Adapter selection.** `AdapterFactory` picks the HTTP adapter when `HttpConfig` has a base URL and
model, else a built-in "no model configured" adapter that answers with a fixed message (the app
still runs — which is why that adapter declares `structuredActions = true`, R-142). `HttpConfig` for the ordinary app comes from `BuildConfig` fields set from Gradle
properties `-PpizcoHttpBaseUrl=... -PpizcoHttpModel=...` at build time (debug builds only) and can
be overridden from an in-app settings sheet stored in `SharedPreferences`; Save writes those
preferences and applies them to the running owner through `applySettings` (R-143). The debug manifest sets
**only** `android:networkSecurityConfig`, whose config permits cleartext for `10.0.2.2` and denies
it everywhere else — no `usesCleartextTraffic` flag; the release manifest names no config at all,
so a release build cannot talk to plain HTTP. Instrumentation arguments
configure **tests only** (§4) and never leak into the app's configuration. `PIZCO_HTTP_API_KEY` is
never baked into `BuildConfig`; it is entered in the settings sheet if a server needs one and sent
only as a header (R-59).

## 4. Consumer subset (instrumented, API 34 AOSP arm64-v8a managed device)

Deterministic tests use the test-source `ScriptedModelAdapter` (a copy of `pizco-testing`'s step
vocabulary: `respond(text, calls)`, `fail`, `malformed`, `hang`, with deterministic `request_id`s)
and `Gates` (`CompletableDeferred`-based latches a tool suspends on) instead of sleeps. Assertions
are on the repository, the store file, core's `SessionSnapshot`/`RunResult` and event records, in
core's own vocabulary (`RunResult.Completed`, `RecoveryRequired`, `Failed(INVALID_RESUME)`,
`ActionStatus.Uncertain`, …).

1. Host tool round trip: scripted `add_item`; the item is in the repository; the ledger holds one
   committed operation; the handler saw core's idempotency key `add_item@1:add_item:<request_id>`.
2. Business validation: blank name → `ActionRejected`; scripted repair with a valid name → one
   execution.
3. Operation key: (a) retry — two turns calling `add_item` with the same `request_id` and different
   argument order → one execution, `ActionDeduplicated`; (b) intentional repeat — two turns with
   the same name and quantity but different `request_id`s → two executions, two items.
4. Streamed deltas arrive in order through the `EventSink`; `RunFinished` last with the same result
   `send` returned.
5. Cancellation via the caller-owned scope, WRITE, committed before the gate: the `add_item`
   handler **commits the item and the ledger entry, then suspends on a gate before acknowledging
   success**. `cancel()` at that gate cancels the active child job only. Assert separately: (i) the
   caller observed the job cancelled and `send` did not return a result; (ii) the persisted state
   holds the action as `ActionStatus.Uncertain("cancelled during execution")` with
   `activeRun.phase == RECOVERY_REQUIRED`; (iii) a subsequent `send` is `Failed(INVALID_RESUME)` and
   the handler is not invoked again; (iv) the repository already holds the item and one ledger entry
   — that is the evidence the host uses to resolve — and `recover(actionKey, Succeeded(output))`
   records the supplied success and resumes generation (core does not re-execute the tool); item
   and ledger counts stay at one; the ViewModel scope is still active throughout.
5b. Cancellation, WRITE, before the commit: the handler suspends on a gate **before** touching the
   repository; cancel at that gate; same assertions (i)–(iii); the repository holds nothing;
   `recover(actionKey, DidNotHappen("cancelled before commit"))` clears the barrier and the next
   `send` retries the addition, which executes once. A host never invents `Succeeded` without
   domain evidence; the two cases together are the lesson.
6. Cancellation, READ: a gated `list_items`; cancel; no barrier; the next `send` proceeds.
7. Confirmation: quantity 20 → `AwaitingConfirmation` with the `actionKey`; `Reject` → no
   execution and the rejection is in the state; a fresh run then `Approve` → one execution.
8. Uncertain write: active recovery versus historical reconciliation (core semantics, not changed
   for this fixture). (a) *Active pause survives recreation*: handler returns `Uncertain`;
   `RecoveryRequired`; recreate the session after the operation finished; core's
   `normaliseInterrupted` preserves the paused `RECOVERY_REQUIRED` run, so `reconcile(actionKey, …)`
   returns `ReconcileFailure.NotUnresolved` (the key still belongs to `activeRun`); the app resolves
   it with `recover(actionKey, DidNotHappen)`, which clears the barrier; the next `send` executes.
   (b) *Historical reconciliation*: handler returns `Uncertain`; `recover(actionKey, Abort)` archives
   the unresolved action (`Failed(RECOVERY_ABORTED)`, the barrier survives in `completedActions`);
   recreate; `reconcile(actionKey, DidNotHappen)` clears it; the next `send` executes. A `send`
   between the abort and the reconciliation proves the barrier survived it — and the refusal is of
   the *action*, not the run: `recover(Abort)` clears `activeRun`, so the run starts and completes
   normally while core's `dedupeOrExecute` blocks the repeated operation with
   `ActionRejected(ErrorCodes.UNRESOLVED_WRITE)` before the tool is entered, leaving the barrier
   record `Uncertain` (R-124).
   (c) Core's `reconcile` requires a non-`Abort` resolution, so the ViewModel guards it:
   `reconcile(actionKey, Abort)` never reaches core and yields a `Failed` UI state; the store saw
   no load.
9. Store failures through a wrapping store: conflict on the second CAS → `Failed(STORE_CONFLICT)`
   on the run; I/O → `STORE_ERROR`; incompatible format on load → `open()` returns
   `Left(IncompatibleFormat)` and the UI shows the failure; two concurrent CAS calls on the real
   `FileSessionStore` from two coroutines → exactly one success and one `Conflict`.
10. Session recreation: run; `recreateSession()`; `open()` returns the persisted revision; the next
    run continues the transcript; revisions contiguous across both `Session` objects; the
    repository's items and ledger are the same objects.
11. Recreation refused while active: `recreateSession()` during a gated run is refused with a UI
    error state and the run still completes once released.
12. Activity recreation: `ActivityScenario.recreate()` during a gated run; the same run continues
    (same `runId` in the snapshot), the tool executes exactly once, the new Activity's screen
    shows the streamed text and the item on release.
13. Compose interaction: type a prompt, tap Send, streamed text appears, the item appears in the
    list, Cancel is enabled only while running.
14. Live subset (instrumentation arguments `pizcoBaseUrl`, `pizcoModel`, optional `pizcoApiKey`,
    forwarded explicitly through `testInstrumentationRunnerArguments` from Gradle properties
    `-PpizcoLiveBaseUrl -PpizcoLiveModel`): tool round trip with a prompt asking to add an item
    (assert a tool call and the item, never text); deltas count > 0; cancellation after the first
    `TextDelta` was observed (the M3.1 lesson) ends the run without a result; and, over the same
    store, a recreated session reopens at the *persisted* revision (core's reopen is idempotent, so
    it must not advance it) and the next run advances it. Every live turn must end
    `RunResult.Completed`: a run that failed with `model_error` still writes to the store, so an
    assertion about revisions alone passes with no server listening (R-126). Skipped through
    `Assume` with a printed reason when the arguments are
    absent. The emulator reaches the host at `http://10.0.2.2:11434/v1`; cleartext is permitted
    only by the debug manifest's network security config for that host.

## 5. Evidence and CI

`examples/android/build.sh` (from the repo root):

1. `REPO=$(mktemp -d)`; `./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo=$REPO`.
2. In `examples/android`: `./gradlew -PpizcoRepo=$REPO :app:verifyPizcoResolution :app:testDebugUnitTest :app:api34DebugAndroidTest` where `api34` is a Gradle Managed Device: `device = "Pixel 6"`, `apiLevel = 34`, `systemImageSource = "aosp"`, `require64Bit = true` (arm64-v8a on this host), headless.
3. Optional live run: `PIZCO_LIVE=1` adds `-PpizcoLiveBaseUrl=http://10.0.2.2:11434/v1 -PpizcoLiveModel=<model>`; the script then parses the test report and **fails if any live test was skipped**.
4. Prints the evidence record: resolved coordinates from `build/pizco-resolution.txt`, `git rev-parse HEAD`, emulator API level and ABI (from the managed-device report), model identity when live, and executed/skipped counts per suite.

CI runs step 1–2 and 4 on the self-hosted runner after the existing steps (the runner has the
API 34 AOSP arm64-v8a image); the live run is the maintainer's. Labels: emulator evidence, never
device; session recreation, not process death.

## 6. Records

ADR 0009 "Android consumer and Maven packaging": publications produced vs tested, the isolation
assertion, ownership and recreation rules, the operation-key design, the store contract, the
emulator pin, the cancellation evidence split, live verifiability, labels, and friction findings
from consuming core directly (input to any later helper artifact). Rulings from the next free
number. Roadmap 3.2 row. README Android section with only commands that were run. ADR 0006's
evidence table gains the Android row (network evidence when the live run is recorded).

## 7. Tests outside the emulator

`app/src/sharedTest/kotlin` holds the fixtures both suites need — the test copy of the scripted
adapter and `StoredSessions`, the one place the store's `{"revision": n, "state": …}` envelope is
read — and `app/build.gradle.kts` adds it to the `test` and `androidTest` Kotlin source sets, so
there is one copy rather than two.

`app/src/test` (JVM): `FileSessionStore` transaction semantics with a test dispatcher (create,
CAS, conflict, format mismatch, corrupt file, concurrent CAS); `ShoppingList` ledger; the
operation-key rule; `HttpConfig` precedence (settings sheet over `BuildConfig`, never instrumentation
arguments). These JVM unit tests run against the classpath Gradle selects for Android unit tests
and are not evidence for the published `jvm` variant (§2); the consumer's `verifyPizcoResolution`
is the publication test for what this milestone claims.

## Acceptance criteria

- Both coordinates resolve from the fresh evidence repository on every classpath the evidence run
  executes against (main, unit-test and instrumentation compile/runtime), with no project
  substitution; the consumer subset (items 1–13, incl. 5b and 8a–c) passes on the API 34 AOSP
  arm64-v8a managed device; JVM unit tests pass. Claimed publications: root metadata and `android`;
  `jvm`, Apple and JS are produced, not evidenced.
- Operation keys deduplicate retries and admit intentional repeats (item 3a and 3b both pass).
- Cancellation evidence separates caller behaviour, persisted unresolved-write state, subsequent
  write blocking and recovery (item 5), in core's vocabulary.
- Activity recreation keeps the same run and executes the tool once (item 12).
- The live subset ran on the emulator against a local server (maintainer), no live test skipped,
  and the record (coordinates, revision, API/ABI, model, counts) is committed.
- `pizco-core`, `pizco-model-http`, `pizco-testing`, `examples/shared-domain` unchanged except the
  two `maven-publish` blocks and any defect found (then a ruling).

## Out of scope

A `pizco-android` helper library; remote Maven publication; Play packaging; process death;
physical devices; embedded inference; publishing `shared-domain` or `pizco-testing`; screenshot
tests; ATD images.
