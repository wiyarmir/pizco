# Milestone 4.2 — Kotlin/JS browser consumer, IndexedDB persistence and headless-browser evidence

Status: design approved in conversation with the maintainer on 2026-10-07 and 2026-10-08;
implementation plan follows under `docs/superpowers/plans/`. Roadmap row **4.2**, strategy step 6
(second part), testing-strategy Layer 4 ("browser consumers"). Milestone 4 is cut into 4.1
(generated sequences, merged as PR #11), 4.2 (this document) and 4.3 (held-out 100-task corpus),
one branch and one PR each.

## Goal

Prove that Pizco works in an actual browser: a small Kotlin/JS application consumes the
**published** JS artifacts of the four modules a host needs, owns its tools, persists sessions
and domain state in IndexedDB, cancels runs and recreates sessions, and is exercised by
deterministic browser tests in CI. Real HTTP, CORS and credentials are exercised against a local
fault server on a different origin. Live model evidence is a separate, opt-in path. The core
contracts are the same ones the Android consumer exercises (ADR 0009); the browser adds nothing
to `pizco-core`'s API and changes nothing in `pizco-model-http`.

## Exit evidence (roadmap)

"Browser runner and consumer." On every PR, CI runs the existing common suites of `pizco-core`,
`pizco-testing`, `pizco-model-http` and `examples/shared-domain` in headless Chrome through Karma
(Node coverage retained), then runs `examples/browser/build.sh`: fresh evidence repository,
published JS variants resolved with no composite-build substitution, consumer unit tests in
headless Chrome, and the Playwright end-to-end suite (two-tab compare-and-set, reload recovery,
cancellation, real HTTP with CORS) in Playwright's bundled Chromium. A dated evidence record under
`docs/evidence/` names both browser versions separately.

## Decisions taken with the maintainer

- **The consumer is a Kotlin/JS application that resolves the Maven artifacts**, labelled
  "Kotlin/JS browser consumer". It establishes nothing about plain JavaScript or TypeScript
  usability; no `@JsExport` spike is needed to complete 4.2.
- **The consumer uses `examples/shared-domain` and `pizco-testing`**, so both gain
  `maven-publish` and are published to the evidence repository alongside `pizco-core` and
  `pizco-model-http`. ADR 0009's note that `shared-domain` and `pizco-testing` are not published
  is superseded for these JS variants (§6). Every consumed Pizco module is covered by
  `verifyPizcoResolution`.
- **Persistence is IndexedDB for both sessions and domain state**, one database with separate
  object stores; session checkpoints and domain commits stay in separate transactions and are
  never combined into one (§2).
- **Library suites run in Karma headless Chrome; lifecycle scenarios run in Playwright.** Karma
  does not stand in for two-tab or reload scenarios. Evidence from the two runners is labelled
  separately: "Karma / headless Chrome <version>" and "Playwright / bundled Chromium <version>".
- **MockEngine tests establish adapter behaviour, not browser networking.** Real HTTP is tested
  against a TypeScript fault server on a second origin with switchable CORS.
- **The browser owner mirrors the Android owner's behavioural contracts, not its code**: one
  admitted operation at a time, cooperative cancellation, recreation replaces only the `Session`.
  Its admission and cancellation rules are justified in §3 on their own terms.
- **Credentials never enter the bundle, the query string, a build property or a retained trace.**
  The API key is typed into a password field at runtime and kept in memory; storing it is an
  explicit opt-in (§4.3).
- **Reload recovery and tab or process termination are separate evidence claims** (§5.3, §8),
  as on Android (R-48, strategy L182).
- **Repository replay by idempotency key is a deliberate domain change** applied to all three
  `PlanRepository` implementations in this milestone, with a new `SaveConflict` variant (§2.4).
- **Test gates stay out of the normal consumer build.** `./gradlew build` in `examples/browser`
  compiles and runs unit tests; the Playwright suite and the resolution check run only from
  `build.sh` and CI.

## 1. Consumer

### 1.1 Layout

```
examples/browser/
  settings.gradle.kts        evidence mode (-PpizcoRepo) or includeBuild("../..")
  build.gradle.kts           Kotlin/JS browser application, jsBrowserTest, verifyPizcoResolution
  build.sh                   the evidence run (§7)
  live.sh                    the opt-in live run (§8)
  src/jsMain/kotlin/…        the application (§1.2)
  src/jsTest/kotlin/…        consumer unit tests, Karma headless Chrome (§5.1)
  e2e/                       Playwright, TypeScript, yarn, committed lockfile (§5.2)
    package.json
    yarn.lock
    playwright.config.ts
    fault-server/            the HTTP fault server (§4.2)
    tests/
```

The Kotlin/JS target is `js(IR) { browser() }` with webpack producing one bundle served by
Playwright's `webServer` from the production distribution. Nothing in the application is exported
to JavaScript; the Playwright tests drive it through the DOM and a `BroadcastChannel` test hook
(§5.2).

### 1.2 Application

Package `es.wiyarmir.pizco.example.browser`:

- `BrowserSessionOwner` (§3): owns the `Session`, the admission slot and the adapter handle.
- `IndexedDbSessionStore : SessionStore` and `IndexedDbPlanRepository : PlanRepository` (§2).
- `IndexedDb` (§2.1): the promise-to-coroutine bridge and the database opener.
- `UiState` and a minimal DOM renderer. The DOM carries stable `data-testid` attributes
  `phase`, `streamed`, `send`, `cancel`, `recreate`, `answer`, `approve`, `reject`, `ledger`
  and `revision`, matching the Android `testTag` vocabulary where the concept is the same.
- `Config`: base URL and model from the query string (`?baseUrl=…&model=…`), API key from the
  password field (§4.3).

Tools come from `examples/shared-domain` (`SavePlanTool`, `GetPlanTool`, the recipe tools) over
`IndexedDbPlanRepository` and `DinnerService`. The model adapter is `OpenAiChatAdapter` from
`pizco-model-http` over `HttpClient(Js)` from `ktor-client-js` (§4.1). For deterministic tests
the adapter is `ScriptedModelAdapter` from `pizco-testing`, selected by `?adapter=scripted` and a
script name; the production bundle contains both, which is acceptable for an example.

### 1.3 Acceptance criteria for the consumer

1. In evidence mode the consumer resolves `pizco-core`, `pizco-testing`, `pizco-model-http` and
   `shared-domain` from the evidence repository alone; `verifyPizcoResolution` fails on any
   `ProjectComponentIdentifier` in the `es.wiyarmir.pizco` group and checks every resolved
   artifact's SHA-256 against the repository file.
2. The consumer builds and runs in a real browser (Karma headless Chrome for unit tests,
   Playwright Chromium for the e2e suite).
3. It exercises browser-owned tools, IndexedDB persistence, cancellation and session recreation,
   each with a domain-effect assertion (ledger, plan revision, request log).
4. The deliverable is labelled "Kotlin/JS browser consumer" in the roadmap and the evidence
   record.

## 2. IndexedDB storage

One database `pizco`, schema version `1`, object stores:

| Store | Key | Value | Index |
|---|---|---|---|
| `sessions` | session id (string) | `{ revision: Long, state: String }`, state is `PizcoJson` of `SessionState` | none |
| `plans` | plan id | `Plan` as JSON string | none |
| `ledger` | `operationId` | envelope `{ operationId, idempotencyKey?, json }`; `json` is the `CommittedOperation` as a JSON string | `idempotencyKey` on the envelope property, unique; the property is omitted for a null key, so IndexedDB never indexes it |

An index cannot reach inside a JSON string, which is why `ledger` stores an envelope object with
the indexed key as its own property rather than the bare serialized operation.

The IndexedDB schema version and `SessionState.formatVersion` are different namespaces. The
schema version governs object stores and indexes; `formatVersion` governs the encoded state and
is checked on `load` exactly as `InMemorySessionStore` and the Android `FileSessionStore` do.

### 2.1 Bridge: promises and transactions as coroutines

`IndexedDb` wraps the event-driven API:

- `suspend fun <T> request(block: () -> IDBRequest): T` resolves on `success`, fails on `error`
  with the request's `DOMException`.
- `suspend fun <T> transaction(db, stores, mode, body: (IDBTransaction, Outcome<T>) -> Unit): T`
  runs `body` synchronously inside the transaction to issue the first requests. Requests are
  **callback-chained**: a `get`'s `onsuccess` callback decides whether to issue the following
  `put` or `add`, all within the same transaction and with no suspension in between (a suspension
  would let the transaction auto-commit). Callbacks populate an `Outcome<T>` holder with either
  a result or a deliberate failure value; nothing is delivered to the suspended caller until the
  transaction terminates:
  - `complete` → return the result the callbacks recorded (a missing result is a programming
    error and fails as `Io`).
  - `abort` → fail with the deliberate value the callbacks recorded before calling `tx.abort()`,
    or, if none was recorded, with the transaction's error. A bubbling request `error` event is
    recorded for the message but never resolves the suspension; only `complete` or `abort` does.
  - A deliberate domain outcome (a `StoreFailure.Conflict`, a `SaveConflict`) is written into
    the holder by the callback that discovered it, then `tx.abort()` is called. The suspended
    Kotlin caller raises it after `abort` fires. No Arrow `raise` happens inside a JS callback;
    the Raise context is used only by the suspended caller.
  - Coroutine cancellation while suspended: the bridge calls `tx.abort()` best-effort (ignoring
    `InvalidStateError` when the transaction has already finished), then rethrows the
    `CancellationException`. Cancellation remains cancellation even when the commit won the race:
    it is never interpreted as proof that nothing was written. The committed state, if any, is
    established by the next `load`.
  - Synchronous throws from `transaction()`, `objectStore()`, `index()`, `get`, `put`, `add`
    are caught at creation and become `StoreFailure.Io` (or the repository's `Io`-shaped failure).
- No unrelated suspension happens inside a transaction; the state to write is encoded before the
  transaction opens.

### 2.2 Opening the database

- `open("pizco", 1)` with `onupgradeneeded` creating the stores and index above.
- `blocked` is logged and the open stays pending; it is not a failure.
- Every delivered connection registers `onversionchange = { close() }` so a later upgrade in
  another tab can proceed.
- If the owner is disposed while an open is pending, a connection delivered later is closed
  immediately.
- `VersionError` from `open` (the stored schema is newer than this build) becomes
  `StoreFailure.Io("database schema version newer than this build")`. It does **not** become
  `IncompatibleFormat`: the error carries no stored `formatVersion`, and inventing one would lie.
- `IncompatibleFormat(found, expected)` is raised only from a decoded `sessions` record whose
  `formatVersion` differs from `SESSION_FORMAT_VERSION` (absent key means the default, as in
  `InMemorySessionStore`).
- `QuotaExceededError`, `AbortError` and any other `DOMException` on a write become
  `StoreFailure.Io(message, cause)`; storage is never silently reset.

### 2.3 `IndexedDbSessionStore`

- `load(id)`: one `readonly` transaction; decode; format-version check; return
  `Versioned(revision, state)` or null.
- `compareAndSet(id, expectedRevision, state)`: one `readwrite` transaction on `sessions`: `get`
  the current record; in its `onsuccess` callback, if `expectedRevision == null` and a record
  exists, or if the stored revision differs from `expectedRevision`, record `Conflict(current)`
  in the holder and abort; otherwise issue `put { revision: expected + 1 or 1, state }` and
  record the new revision. The caller receives it **only after** `complete`.
  The transaction is the atomicity boundary across tabs: IndexedDB serialises overlapping
  `readwrite` transactions on the same store, so two tabs racing from the same revision see one
  success and one `Conflict`.

### 2.4 `IndexedDbPlanRepository` and the replay contract

`commit(op, idempotencyKey, nowMillis)` is one `readwrite` transaction over `plans` and `ledger`:

1. If `idempotencyKey != null`, look it up in the `ledger` index. If an entry exists:
   - and its `SaveOperation` fields are identical to `op` (`planId`, `baseRevision`, `servings`,
     `recipeIds`; `committedAtMillis` is excluded from the comparison), return the original
     `CommittedOperation` without writing.
   - otherwise record `SaveConflict.IdempotencyKeyReused(idempotencyKey, original)` and abort.
2. Otherwise check the revision as today; on mismatch record `RevisionMismatch` and abort.
3. `put` the plan, `add` the ledger entry, return after `complete`.

A null key never replays and is never present in the index. This is a **deliberate change** from
the current `InMemoryPlanRepository` and `FilePlanRepository`, which check the revision first and
pass the key through without replay. Both adopt the rule above in this milestone, so the domain
has one contract on every platform; `FilePlanRepository` must honour it across reopen (the ledger
in the file is the index). `SaveConflict` gains:

```kotlin
public data class IdempotencyKeyReused(val idempotencyKey: String, val original: CommittedOperation)
  : SaveConflict
```

`SavePlanTool` replaces its `as SaveConflict.RevisionMismatch` cast with exhaustive `when`;
`IdempotencyKeyReused` raises `ToolFailure.Failure(DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED, …,
RetryHint.ADJUST_ARGUMENTS)` with a new constant. The adjacent `expected baseRevision` message
bug (it prints `current` twice) is left as is; it is not this milestone's change.

Tests, run on every `PlanRepository` implementation (common contract test in `shared-domain`
commonTest, plus the file reopen case on jvm and the IndexedDB case in the consumer):

- same key, identical op, twice → one ledger entry, both results equal;
- two concurrent commits with the same key → one ledger entry (IndexedDB: two tabs, §5.2;
  in-memory and file: two coroutines);
- same key, different `servings` → `IdempotencyKeyReused`, nothing written, plan unchanged;
- null key twice from the same base → second is `RevisionMismatch`.

### 2.5 Storage tests (consumer `jsBrowserTest`, Karma)

Against the real IndexedDB in headless Chrome, each test using a fresh database name:

- CAS create, update, conflict on stale revision, conflict on create-when-present; revision
  returned after `complete` (asserted by reading back in a new transaction).
- Format-version mismatch raises `IncompatibleFormat(found, expected)` from a hand-written record.
- A write aborted by a deliberately failing request (duplicate `add` on the `ledger` key)
  surfaces as `Io`, and the plan store is unchanged (atomicity across the two stores).
- Competing connections: a second connection opened at version 2 while the first is open
  triggers `versionchange`, the first closes, the second's `onupgradeneeded` runs, and the first
  store's next operation fails with `Io` rather than hanging.
- Cancelling a coroutine suspended in `compareAndSet` rethrows `CancellationException`; the next
  `load` reports either the previous or the new revision, never a torn record.

## 3. Lifecycle: `BrowserSessionOwner`

- **Admission.** One operation at a time. The slot is a nullable `Job` reference set by a plain
  assignment on the single JS thread (no atomic needed, no lock); a second `send`, `recover`,
  `reconcile` or `recreate` while the slot is occupied is refused with `Busy` and counted in
  `UiState.busyRefusals`, never reaching core. Justification: the browser's event loop is single
  threaded, so the check-and-set cannot interleave; `RunResult.Busy` from core remains the
  defence if the owner is bypassed.
- **Cancellation is cooperative.** `cancel()` cancels the slot's job and joins it. Admission stays
  closed until the job has terminated, however long a tool or the adapter takes to observe
  cancellation; no deadline is claimed for the join. The UI shows "cancelling" until termination.
- **Recreation** replaces only the `Session` (same store, same repositories, same adapter handle),
  refused while a job is admitted. The new session reopens the persisted revision.
- **Unload.** On `pagehide` the owner cancels the admitted job without joining. A reload may
  destroy the execution context without completing coroutine cleanup; durability rests on the
  IndexedDB contracts of §2, not on unload handlers.
- **Reconstruction after reload.** On page load the owner is built from IndexedDB: the plan
  repository reads its stores, the session store loads the persisted revision, and the owner
  reports the reopened phase and revision in the DOM before any operation is admitted.

## 4. HTTP, CORS and credentials

### 4.1 Transport

`HttpClient(Js)` from `ktor-client-js` (added to the version catalogue at Ktor 3.5.2) injected into
`OpenAiChatAdapter` unchanged. The browser engine streams the fetch body, which is what the
adapter's `bodyAsChannel` consumes. Fetch credentials mode stays at its default; cookies are not
used.

### 4.2 Fault server and CORS

`examples/browser/e2e/fault-server/` is a small TypeScript HTTP server, script driven: a scenario
name in the path selects a canned SSE script and failure mode. It listens on a second origin
(`http://127.0.0.1:<port>` while the page is served from `http://localhost:<port>`), records every
request (method, path, headers, body) in memory, and exposes `GET /__requests/<scenario>` for the
tests. The tests, not the server, decide when a held script continues: `POST /__release/<scenario>`.

Routes per scenario: `/allowed/<scenario>/v1/chat/completions` answers the `OPTIONS` preflight
with `Access-Control-Allow-Origin: <page origin>`, `Access-Control-Allow-Headers:
authorization, content-type`, `Access-Control-Allow-Methods: POST`, and puts the same
`Access-Control-Allow-Origin` on every `POST` response including error responses;
`/denied/<scenario>/…` answers the preflight with no CORS headers.

CORS assertions are independent of preflight caching: every scenario uses a fresh Playwright
browser context and a fresh scenario name. The denied scenario proves preflight rejection (one
`OPTIONS` recorded, zero `POST`) and that the run ends `Failed(MODEL_ERROR)` with no retry; it
does not claim the browser exposes a distinct CORS error to the adapter. The allowed scenario
records one `OPTIONS` then one `POST` and completes.

**Streaming proof.** The `streaming` scenario sends the SSE headers and one `TextDelta` chunk,
flushes, and holds the rest until released. Playwright waits for `streamed` to show that delta,
then releases, then waits for `phase` = completed. Incremental delivery is established without
sleeps; a buffered response could not show the delta before the release.

### 4.3 Credentials

- Base URL and model are accepted from the query string. The API key is entered through a
  password field and held in memory only. A "remember key" checkbox is the explicit opt-in to
  `localStorage`; it defaults to off.
- The deterministic e2e suite runs with no key. Its traces are credential-free by construction.
- The live run (§8) injects the key into the page at runtime through Playwright (`page.fill` on
  the password field) and runs with tracing, video, screenshots and HAR all off. Tracing must be
  disabled explicitly: Playwright traces contain request headers and bodies independently of
  HAR recording, so `recordHar: false` is not a protection.
- The bundle, Gradle properties and `BuildConfig`-style constants never carry a key.

## 5. Tests

### 5.1 Library suites and consumer unit tests in Karma headless Chrome

`pizco-core`, `pizco-testing`, `pizco-model-http` and `examples/shared-domain` add `browser()`
to their `js(IR)` target; their existing common suites then also run as `jsBrowserTest` through
Kotlin's default Karma with `ChromeHeadless` using the runner's installed Google Chrome. Node
coverage stays. `pizco-model-http` carries its 15 s Mocha timeout into the browser run
(`testTask { useKarma { useChromeHeadless() } }` plus the timeout). The consumer's `jsTest` runs
the §2.5 storage tests, the owner's admission tests (§3) and the `IdempotencyKeyReused`
repository contract against IndexedDB.

The first CI run records per-module `jsBrowserTest` duration in the evidence record. A failing
timing test is diagnosed from its assumption (real clock, Mocha timeout, event-loop starvation)
before anything is excluded or retried.

### 5.2 Playwright suite (`examples/browser/e2e`)

Playwright pinned in `package.json`, `yarn.lock` committed, run with yarn. `globalSetup` launches
the browser once and writes `browser.version()` to the report directory; that is the recorded
Chromium version (`playwright --version` reports Playwright's own version). Configuration: no retries, no
sleeps (`waitForFunction`/`expect.poll` on DOM state only), `trace: 'retain-on-failure'`,
`video: 'retain-on-failure'`, reporters `list` and `json` (the JSON is what `build.sh` counts).
The `webServer` serves the production bundle; the fault server starts from `globalSetup`.

Test hook: the page listens on `BroadcastChannel("pizco-test")` and answers a small command set,
so the tests coordinate without exposing any Kotlin API. Commands: `{ type: "go" }` (continue a
held step), `{ type: "cas", marker }` (call `compareAndSet` directly on the page's
`IndexedDbSessionStore` from the revision the page last loaded, writing a state tagged with
`marker`), `{ type: "commit", key, op }` (call `PlanRepository.commit` directly). The page posts
`{ type: "read", revision }` after loading a session and `{ type: "result", … }` after each
command. The page also holds a test-only gate `afterCommit`: when enabled by `?gate=afterCommit`,
`SavePlanTool` suspends after the domain commit's `complete` and before it returns to core, and
the page sets `data-ready="committed"`; it is the browser equivalent of Android's
`ToolHooks.afterCommit`.

Scenarios, each with the domain-effect assertion named:

| Scenario | Steps | Assertion |
|---|---|---|
| Two-tab session CAS | Two pages in one context and origin share the database. Both load session `s`; each posts the revision it read; the test asserts both equal `r`; then posts `go`, and each page issues one direct `cas` with its own marker from revision `r`. This isolates `SessionStore.compareAndSet`; no run is involved. | Exactly one page reports success with revision `r+1`; the other reports `Conflict` carrying revision `r+1`; a third `load` from a fresh page returns revision `r+1` and the winner's marker in the stored state. |
| Two-tab repository replay | Both pages receive the same `commit` command with the same key and identical operation after `go`. | One ledger entry; both pages report the same `operationId`; plan revision advanced once. |
| Reload recovery | Scripted run with `?gate=afterCommit` saves a plan. The page sets `data-ready="committed"` after the ledger transaction's `complete` and before the tool returns, so the `Completed` checkpoint is never persisted; the test waits for it, then `page.reload()` with storage preserved. | After reload the reopened session reports `RECOVERY_REQUIRED` for the unresolved WRITE; the test clicks the recovery control with `Succeeded`; the run completes. The ledger holds exactly one entry for the operation and the plan revision advanced exactly once: one durable effect, no replay. Labelled "reload recovery"; it is not an eviction or power-loss claim. |
| Reload persistence | Scripted run completes normally; the test waits for `phase` = completed, then reloads. | The DOM shows the reopened revision; ledger length and plan revision match the values read before the reload. |
| Cancellation | `streaming` scenario held after the first delta; click `cancel`; the fault server releases nothing. | `phase` = cancelled; no new ledger entry; the next `send` is admitted (slot released after join). |
| Session recreation | Run, click `recreate`, run again. | Second run starts from the persisted revision; ledger grows by one per completed save. |
| CORS allowed / denied | §4.2. | Request log shapes as stated; `phase` = completed / failed. |
| Streaming | §4.2. | Delta visible before release; completed after. |

### 5.3 What the deterministic suite does not claim

Tab or process termination (the browser killing the tab, the OS killing the browser) is not
exercised and is listed as a separate, unclaimed item in the evidence record, as "process death"
is on Android. Eviction of IndexedDB under storage pressure and power loss are not claimed.

## 6. Publication and resolution

- `examples/shared-domain/build.gradle.kts` and `pizco-testing/build.gradle.kts` gain the same
  `maven-publish` block as `pizco-core` (group `pizcoGroup`, version `pizcoVersion`, repository
  `evidence`). `publishAllPublicationsToEvidenceRepository` publishes all four modules.
- `examples/browser/settings.gradle.kts` mirrors Android's: `-PpizcoRepo` selects
  `exclusiveContent` for group `es.wiyarmir.pizco` and no `includeBuild`; without it,
  `includeBuild("../..")`. `mavenLocal()` is never added.
- `verifyPizcoResolution` walks `jsCompileClasspath`, `jsRuntimeClasspath`,
  `jsTestCompileClasspath` and `jsTestRuntimeClasspath`, fails on any `PROJECT` line for the
  group, and checks each resolved Pizco artifact's SHA-256 against the repository file. The
  output `build/pizco-resolution.txt` is printed in the evidence record.
- ADR 0009 is amended: `shared-domain` and `pizco-testing` are published; the JS publications of
  the four modules are evidenced by this consumer; `jvm` and Apple Maven artifacts remain
  produced, not evidenced.

## 7. Evidence run (`examples/browser/build.sh`) and CI

`build.sh` runs from anywhere and, in order:

1. `mktemp -d` evidence repository; publish all four modules with
   `publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo=<repo>`.
2. Delete `examples/browser/build/dist` so no earlier bundle can supply the tested app, then
   `./gradlew -PpizcoRepo=<repo> :verifyPizcoResolution :jsBrowserTest --rerun
   :jsBrowserProductionWebpack --rerun` in `examples/browser`, tee'd to a log. The production
   distribution under `build/dist/js/productionExecutable` is therefore built from the
   evidence-resolved dependencies in this same invocation.
3. Assert `:jsBrowserTest` and `:jsBrowserProductionWebpack` executed (no `UP-TO-DATE`,
   `FROM-CACHE`, `SKIPPED`, `NO-SOURCE`), that the bundle file exists and is non-empty, and that
   the test task's JUnit XML holds at least the expected number of cases with zero failures and
   zero skips.
4. `yarn install --frozen-lockfile` and `yarn playwright test` in `e2e/`, whose `webServer`
   serves the distribution built in step 2; assert the JSON report holds every scenario of §5.2
   with status `passed` and that no scenario was skipped.
5. Print the evidence record: revision, working-tree state, resolved coordinates, Chrome version
   (from the Chrome binary Karma used), the launched Chromium's `browser.version()` (written by
   Playwright's `globalSetup` to the report directory; `playwright --version` reports Playwright's
   own version and is recorded as that), per-module `jsBrowserTest` durations, test counts per
   suite.

`yarn` must be on `PATH`; the script fails with an install instruction otherwise, and CI installs
it the way it installs XcodeGen (`command -v yarn || brew install yarn`).

CI changes in `.github/workflows/ci.yml`: the "JS (Node) tests" step keeps `jsNodeTest`; a new
"JS (headless Chrome) tests" step runs the four `jsBrowserTest` tasks; a new "Browser consumer"
step runs `examples/browser/build.sh`. Both steps print the browser versions. Playwright's
report and retained traces are uploaded as a workflow artifact on failure. The `Swift probe log`
gate applies: `pizco-testing` commonMain does not change in this milestone unless a fixture is
needed; if it does, the log is regenerated in the same PR (R-270).

## 8. Live evidence (`examples/browser/live.sh`)

Opt-in only. Requires `PIZCO_LIVE=1`, `PIZCO_LIVE_BASE_URL` and `PIZCO_LIVE_MODEL`;
`PIZCO_LIVE_API_KEY` is optional. A missing required variable with `PIZCO_LIVE=1` exits 2, as
Android's script does; a run whose live scenarios skipped fails the script. The server (llama.cpp
or any OpenAI-compatible endpoint) must allow the page origin in CORS; the script does not start
it. The live Playwright project runs the browser equivalents of Android's live subset: a prompt
asking for a save calls the host tool and leaves the entry in the ledger; the model streams; a
cancel after the first delta ends the run with no ledger entry; a recreated session reopens the
persisted revision and the next run advances it. Tracing, video, screenshots and HAR are off; the
key is injected through the password field. The record is written by the maintainer under
`docs/evidence/` with the existing vocabulary, labelled "live HTTP, Kotlin/JS browser consumer,
Playwright bundled Chromium <version>, locally served model". Embedded inference is not exercised
in the browser.

## 9. Deliverables

- `examples/browser/` as in §1.1, with `build.sh`, `live.sh`, the e2e package and the fault
  server.
- `browser()` on the four modules' JS targets; `maven-publish` on `shared-domain` and
  `pizco-testing`; `ktor-client-js` in the catalogue.
- `SaveConflict.IdempotencyKeyReused`, `DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED`, replay in all
  three repositories, exhaustive handling in `SavePlanTool`, the common repository contract test.
- ADR 0012 (browser consumer and IndexedDB persistence); ADR 0009 amendment (§6); rulings for
  every decision taken during the build; roadmap row 4.2 and a "Milestone 4.2 follow-ups"
  section; testing-strategy Layer 4 sentence; `docs/evidence/README.md` entry and the dated
  record from the first green CI run.

## 10. Verification

- `./gradlew ktfmtCheck jvmTest testAndroidHostTest iosSimulatorArm64Test jsNodeTest` and the four
  `jsBrowserTest` tasks pass; `iosArm64MainKlibrary` compiles (`shared-domain` commonMain
  changes).
- `examples/browser/build.sh` passes locally and in CI with every scenario of §5.2 executed.
- `examples/android/build.sh` still passes (shared-domain is not an Android dependency, but the
  publication set changed).
- `spikes/swift-probe/run.sh` regenerates an unchanged log unless `pizco-testing` commonMain
  changed.

## Acceptance criteria

1. Published JS variants of all four modules resolve from the evidence repository with no
   composite-build substitution, proven by `verifyPizcoResolution`.
2. The consumer builds and its unit tests run in Karma headless Chrome; the Playwright suite runs
   every scenario of §5.2 in bundled Chromium; both versions are recorded under separate labels.
3. Two-tab session CAS, two-tab repository replay, reload recovery, reload persistence, cancellation, recreation, CORS and streaming each have a
   domain-effect assertion and pass without sleeps or retries.
4. Real HTTP through `ktor-client-js` is exercised against a second origin; CORS behaviour is
   asserted from the fault server's request log.
5. The replay contract holds on all three repositories, including file reopen.
6. No credential appears in the bundle, a query string, a Gradle property or a retained artifact.
7. The live path is opt-in, fails visibly when requested but not run, and is recorded separately.

## Out of scope

Plain JavaScript or TypeScript consumption (`@JsExport`), service workers and background
execution, embedded inference in the browser, WebSocket transport, multi-database or per-user
storage layouts, eviction and power-loss durability, and tab or process termination evidence.
