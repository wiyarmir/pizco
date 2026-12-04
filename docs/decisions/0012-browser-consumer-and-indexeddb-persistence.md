# 0012: Browser consumer and IndexedDB persistence

- Status: Accepted
- Date: 2026-10-08

## Context

Layer 4 of the [testing strategy](../testing-strategy.md) asks for consumers on every platform
Pizco claims, and says browser scenarios must run in an actual browser with browser-compatible
transport and storage: Node tests do not establish browser behaviour. Milestones 3.1 and 3.2
built the Apple and Android consumers ([ADR 0008](0008-swift-facade-and-apple-packaging.md),
[ADR 0009](0009-android-consumer-and-maven-packaging.md)); the browser was left to milestone 4
("broaden evidence"), cut into 4.1 (generated sequences, [ADR 0011](0011-generated-sequences-and-reference-model.md)),
4.2 (this ADR) and 4.3 (held-out corpus), one branch and one PR each (R-258).

Roadmap row 4.2 is "browser runner and consumer". The binding design is
`docs/superpowers/specs/2026-10-08-m4-2-browser-consumer-design.md`; the rulings taken while
building it are R-271…R-313 in [rulings.md](rulings.md).

## Decision

### Consumer and publication

`examples/browser` is a standalone Gradle build holding a **Kotlin/JS browser consumer**
(`js(IR) { browser() }`, webpack production bundle). It is labelled exactly that: it establishes
nothing about consuming Pizco from plain JavaScript or TypeScript, and nothing in it is exported
to JavaScript.

It consumes the published JS variants of four modules: `pizco-core`, `pizco-model-http`,
`pizco-testing` and `examples/shared-domain` (artifactId `shared-domain`). The last two gained
`maven-publish` in this milestone, with the same block as `pizco-core`; ADR 0009's publication
paragraph is amended accordingly. Like Android, `settings.gradle.kts` selects evidence mode with
`-PpizcoRepo` (an `exclusiveContent` repository for group `es.wiyarmir.pizco`, no `includeBuild`)
and otherwise includes the library build. `verifyPizcoResolution` walks `jsCompileClasspath`,
`jsRuntimeClasspath`, `jsTestCompileClasspath` and `jsTestRuntimeClasspath`, fails on any project
substitution for the group, and checks each resolved `klib` artifact's SHA-256 against the
repository file (R-279). The production distribution is `jsBrowserDistribution`'s
`build/dist/js/productionExecutable`, served whole (R-280).

Tools come from `shared-domain` (`DinnerTools.registry` over `DinnerService` and
`IndexedDbPlanRepository`). The model adapter is `OpenAiChatAdapter` over `HttpClient(Js)` from
`ktor-client-js`, wrapped in `LazyHttpAdapter`; deterministic runs select `ScriptedModelAdapter`
with `?adapter=scripted&script=<name>`. The production bundle contains both.

### IndexedDB layout

One database (default name `pizco`, schema version 1) with three object stores:

| Store | Key path | Value | Index |
|---|---|---|---|
| `sessions` | `id` | `{ id, revision, state }`, `state` is `PizcoJson` of `SessionState` | none |
| `plans` | `planId` | `{ planId, json }`, `json` is the `Plan` | none |
| `ledger` | `operationId` | envelope `{ operationId, idempotencyKey?, json }`, `json` is the `CommittedOperation` | `idempotencyKey`, unique; omitted for a null key, so never indexed |

An index cannot reach inside a JSON string, hence the envelope. The schema version and
`SessionState.formatVersion` are separate namespaces. Session checkpoints and domain commits are
separate transactions and are never combined.

### The bridge contract

`transaction(db, stores, mode, body): Either<F, T>` runs `body` synchronously to issue the first
requests; later requests are **callback-chained** from earlier requests' `onsuccess`, with no
suspension inside a transaction (a suspension would let it auto-commit). Callbacks record into an
`Outcome` holder either a result (`succeed`) or a deliberate failure (`fail`, then `tx.abort()`);
nothing reaches the suspended caller until the transaction terminates:

- `complete` delivers the recorded result; a missing result is an `IndexedDbException`.
- `abort` delivers the recorded deliberate failure as `Left` (a `StoreFailure.Conflict`, a
  `SaveConflict`), else the transaction's or last request's error as an `IndexedDbException`.
  A bubbling request `error` is recorded for the message and never resumes the caller.
- No Arrow `raise` happens inside a JS callback; the suspended caller raises.
- A synchronous throw from `db.transaction(...)` resumes the caller directly with an
  `IndexedDbException`, because no transaction exists to abort. A synchronous throw while issuing
  a request becomes an `IndexedDbException` delivered from `abort` (or directly when the
  transaction had already finished).
- **Cancellation remains cancellation.** A cancelled caller aborts the transaction best-effort
  (ignoring an already-finished transaction) and rethrows the `CancellationException`. It is never
  read as proof that nothing was written: if `complete` won the race the write stands, and the next
  `load` establishes it (R-285, R-316).

State is encoded before the transaction opens and decoded only after it terminates.
`IndexedDbSessionStore` maps an `IndexedDbException` to `StoreFailure.Io`; `compareAndSet` is one
`readwrite` transaction (`get`, then `put` or a recorded `Conflict(current)`), so two tabs racing
from the same revision see one success and one `Conflict`, and the new revision is returned only
after `complete`.

### Open semantics and `VersionError`

`openDatabase` logs `blocked` and keeps the open pending (not a failure); every delivered
connection closes itself on `versionchange`, so another tab's upgrade can proceed; a connection
delivered after the caller was cancelled is closed on arrival. A `VersionError` (the stored schema
is newer than this build) surfaces from `PizcoDatabase.open` as
`IndexedDbException(errorName = "VersionError")`, not as `StoreFailure.Io` as spec §2.2 words it:
the open precedes any store, so no store can map it (R-313). `Main.kt` renders any open failure as
phase `failed` with code `store_error` and leaves the database untouched (R-320). It never becomes `IncompatibleFormat`: the error carries no stored `formatVersion`, and
inventing one would lie. `IncompatibleFormat(found, expected)` is raised only from a decoded
`sessions` record that `SessionStateCodec` cannot read as format 1 or 2 (a missing `formatVersion`
means 1, permanently, and migrates). Storage is never silently reset.

### The replay contract and `IdempotencyKeyReused`

All three `PlanRepository` implementations — `InMemoryPlanRepository`, `FilePlanRepository` and
`IndexedDbPlanRepository` — share one contract for `commit(op, idempotencyKey, nowMillis)`:

1. With a non-null key, look the key up in the ledger **before** the revision check. If an entry
   exists and `CommittedOperation.matches(op)` (`planId`, `baseRevision`, `servings`, `recipeIds`;
   `committedAtMillis` excluded), return the original entry without writing. Otherwise fail with
   `SaveConflict.IdempotencyKeyReused(idempotencyKey, original)` and write nothing.
2. Otherwise check the revision; on mismatch fail with `RevisionMismatch`.
3. Write the plan and append the ledger entry.

A null key never replays. `FilePlanRepository` honours the rule across reopen (its file ledger is
the index); `IndexedDbPlanRepository` does the lookup, comparison and write in one `readwrite`
transaction over `plans` and `ledger`, so two tabs committing the same key produce one entry.
`SavePlanTool` handles `SaveConflict` exhaustively; `IdempotencyKeyReused` is
`ToolFailure.Failure(DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED, …, RetryHint.ADJUST_ARGUMENTS)`.

### Owner admission and cooperative cancellation

`BrowserSessionOwner` mirrors the Android owner's behavioural contracts, not its code:

- **One admitted operation at a time.** The slot is a plain `Job?` field; the browser's event loop
  is single-threaded, so the check-and-set cannot interleave. A second `send`, `recover`,
  `reconcile` or `recreate` while occupied returns `Busy`, counted in `busyRefusals`, and never
  reaches core. Core's `RunResult.Busy` remains the defence if the owner is bypassed.
- **Cancellation is cooperative.** `cancel()` publishes `cancelling`, cancels the job and joins
  it; the slot is cleared only when the job terminates, with no deadline claimed. A cancelled run
  publishes `cancelled` before any suspension and refreshes the domain under `NonCancellable`
  (R-289, R-293).
- **Recreation** replaces only the `Session` (same store, repository and adapter handle).
- **Unload.** `pagehide` cancels without joining; durability rests on the IndexedDB contracts,
  not on unload handlers.
- A non-cancellation `Throwable` from core ends as phase `failed`, code `host_error` (R-292).

### Recovery routing

On open the owner classifies the reopened state into one pending kind (R-290): `recover` for an
active `RECOVERY_REQUIRED` run, `confirm` for a confirmation pause, `reconcile` for an archived
`Started`/`Uncertain` record (phase `reconcile_required`, R-291). `recoverFromLedger` takes the
resolution from the ledger entry under the record's idempotency key (`Succeeded` with the saved
plan, else `DidNotHappen`) and routes it to `session.recover` for `recover` and to
`session.reconcile` for `reconcile`. A `recover` whose action record is missing has no
idempotency key to look up and is refused as `recovery_record_missing` without calling core
(R-318). With nothing pending, a last run archived as `AWAITING_INPUT` reopens as phase
`awaiting_input` with its question (R-317). `approve()` and `reject()` act only on `confirm`; a
recovery key never receives a confirmation decision (R-294).

The `?gate=afterCommit` test gate wraps the tools so that `save_plan` suspends after the domain
commit's `complete` and before it returns to core, and the page sets `data-ready="committed"`; it
is the browser equivalent of Android's `ToolHooks.afterCommit`. Playwright drives the page through
the DOM (`data-testid` attributes) and a `window.postMessage` hook with `cas` and `commit`
commands (R-271, R-272). Spec §5.2's `go`, `read` and `result` messages were replaced by DOM
read-back (`hook-read`, `hook-result`) and commands the Playwright test sequences itself.

### HTTP, CORS and credentials

`ktor-client-js` streams the fetch body, which `OpenAiChatAdapter` consumes unchanged; fetch
credentials mode stays at its default and no cookies are used. Real HTTP is exercised against a
TypeScript fault server on a second origin (`http://127.0.0.1:4174`, page on
`http://localhost:4173`): `/allowed/…` answers the preflight with `Access-Control-Allow-Origin`,
`-Methods: POST`, `-Headers: authorization, content-type, accept` and puts the origin on every
response including errors; `/denied/…` answers the preflight with no CORS headers. A denied
preflight ends the run as `model_error` with zero `POST`s (R-299); no distinct CORS error is
claimed. MockEngine tests establish adapter behaviour, not browser networking.

The base URL and model come from the query string. The API key is typed into a password field at
runtime, read at each request (R-288), held in memory, and stored in `localStorage` only behind
the explicit "remember key" opt-in (unchecking removes it, R-295). It never enters the bundle, a
query string, a Gradle property or a retained Playwright artifact (R-310). Delivery is evidenced by
the deterministic suite with fixed non-secret literals only (R-314): the preflight names
`authorization`, the `POST` carries `Bearer dummy-key-1`, and after the field changes the next
`POST` carries `Bearer dummy-key-2`.

### Evidence labels

- **"Karma / headless Chrome <version>"** — the four library suites (`jsBrowserTest`) and the
  consumer's unit tests run through Kotlin's Karma with the installed Google Chrome. Node coverage
  (`jsNodeTest`) is retained.
- **"Playwright / bundled Chromium <version>"** — the lifecycle and HTTP scenarios. Karma does not
  stand in for two-tab or reload scenarios.
- **"reload recovery"** (a committed-but-unpersisted WRITE recovered from the ledger once after
  `page.reload()`) and **"reload persistence"** (a completed run survives reload) are distinct
  claims.
- **Tab or process termination: not claimed.** Neither is eviction under storage pressure, power
  loss, nor plain JavaScript/TypeScript consumption.
- A live model run is opt-in through `live.sh` and is recorded separately, labelled "live HTTP,
  Kotlin/JS browser consumer, Playwright bundled Chromium <version>, locally served model".

## Consequences

- The domain has one replay contract on every platform; a replayed commit with different
  arguments is a typed conflict rather than a silent overwrite or a revision mismatch.
- `shared-domain` and `pizco-testing` are now public artifacts, so their JS APIs are part of what a
  release must keep resolvable.
- CI runs the four library suites in headless Chrome as well as Node, and `examples/browser/build.sh`
  on every PR. The runner needs Google Chrome installed; yarn comes from Gradle's provisioned copy
  (R-303) and Playwright's Chromium from `yarn playwright install chromium` (R-304).
- Two browser builds are involved and their versions differ (installed Chrome for Karma, bundled
  Chromium for Playwright); the record names both.
- A failure to open the database in `Main` is not yet rendered as a phase; it is a roadmap
  follow-up, together with the other deferred minors of this build.

## Commands

Run during the M4.2 build on the maintainer's macOS host (the CI runner), all exit 0 unless noted.
From the repository root:

```
./gradlew ktfmtCheck
./gradlew :pizco-core:jsBrowserTest :pizco-testing:jsBrowserTest :pizco-model-http:jsBrowserTest :examples:shared-domain:jsBrowserTest
examples/browser/tests/build-gate-test.sh
examples/browser/build.sh
```

The Task 3 resolution check in evidence mode (`--rerun` applies to the task it follows; `build.sh`
reruns five tasks, R-275):

```
repo=$(mktemp -d)
./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q
cd examples/browser && ./gradlew -PpizcoRepo=$repo verifyPizcoResolution jsBrowserTest jsBrowserDistribution --rerun
```

The Playwright suite against that distribution, from `examples/browser/e2e`:

```
yarn install --frozen-lockfile && yarn playwright test --project deterministic
```

`live.sh`'s argument check (exit 2, printing what it needs):

```
env -u PIZCO_LIVE examples/browser/live.sh
```

A live model run has not been performed. The evidence record of the `build.sh` run at
`dee192d` is [2026-10-08-browser-consumer.md](../evidence/2026-10-08-browser-consumer.md).

## Status

Accepted. The record is an agent run pending maintainer acceptance (R-213).
