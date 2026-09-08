# Rulings log

Every decision the build orchestrator took on the maintainer's behalf, in the order made. Each entry records the context, the decision, what it costs if wrong, and its status. Maintainer directives that override a ruling are recorded as `superseded` with a pointer to the new entry. Review this file when auditing why the code looks the way it does.

Status values: `active`, `superseded by R-nn`, `implemented` (a one-off ruling whose effect is now in git).

## Milestone 1 (2026-09-06, plan `docs/superpowers/plans/2026-09-06-m1-core.md`)

| Id | Ruling | Why | Cost if wrong | Status |
|---|---|---|---|---|
| R-01 | Session scope = M0 skeleton (minus llama.cpp spike) + M1 core | No NDK/CMake on the feasibility machine | M3 starts later | active |
| R-02 | Kotlin 2.4.0, coroutines/serialization 1.11.0, Gradle 9.7.1, AGP 9.3.2, JDK 21 | Cached Kotlin/Native prebuilt matched 2.4.0 | Version bump later | superseded by R-23 |
| R-03 | Group/package `eu.orellana.pizco`; license Apache-2.0 | Maintainer owns orellana.eu | Rename before first publish | superseded by R-22 (package); license active |
| R-04 | Android via AGP KMP library plugin with host tests; JS tests on Node, browser Karma deferred to M4 | Smallest working matrix | Browser-only bugs surface in M4 | active |
| R-05 | Loop/contract suite lives in `pizco-testing` commonTest | Avoids a core↔testing module cycle | Tests move later | active |
| R-06 | Protocol-invalid output → transient `repairHint` regeneration (nothing persisted); argument/policy rejections → `ToolResult` feedback bounded by `maxTurns` | Guide §4 steps 5 and 7 distinguish repair from rejection | Model sees fewer repair cues | active |
| R-07 | `Tool.kind` READ/WRITE; WRITE exception, `Uncertain`, or cancellation mid-execution → recovery required | Guide §7/§8: uncertain mutation must not be replayed | Extra recovery prompts for hosts | active |
| R-08 | Idempotency key = `tool@version:canonicalJson`; in-session WRITE dedupe on by default (`SessionConfig.deduplicateWrites`) | Guide §8 stable key across retries and later turns | An intended repeat write is skipped unless disabled | active |
| R-09 | Injected `EpochClock` instead of `kotlin.time.Clock`; `EventSink` inline with backpressure, coalescing deferred | Avoid experimental stdlib API; keep core small | Small API churn | active |
| R-10 | Plan gave full contracts for Tasks 2–6 and algorithm + test list for 7–11 | Loop code is design work, not transcription | More review rounds (happened) | implemented |
| R-11 | Work on branch `m1-core` in place, no worktree | Fresh repo, nothing to isolate from | — | implemented |
| R-12 | `RunEvent.kt` and `RunResult.kt` created in Task 6, not Task 7 | Plan ordering conflict (fakes needed the types) | — | implemented |
| R-13 | CI installs the Android SDK in the workflow; runs on the self-hosted macOS runner | GitHub macOS images lack the SDK; maintainer directed the self-hosted runner | Slower CI | active |
| R-14 | Ids are 128-bit (32 hex chars) | Plan prose contradicted its code sample; prose wins | Longer ids | active |
| R-15 | `RunPhase.STOPPED`/`COMPLETED` never persisted; terminal runs (incl. cancelled) are cleared; evidence is `Cancelled`/`Uncertain` records + cumulative usage | Plan text "persist STOPPED and clear activeRun" was self-contradictory | Hosts cannot tell cancelled from completed via store alone | active |
| R-16 | Tampered pending confirmation fails closed; session stays paused | Guide §5: an edited action needs a new decision | Out-of-band store surgery to unwedge | active |
| R-17 | `Session.open()` takes the run lock; if busy, returns the live snapshot without normalising | `open()` must not convert a live run to recovery | — | active |
| R-18 | Deleted never-emitted `ErrorCodes.BATCH_REJECTED` and `FailureCodes.MODEL_PROTOCOL` | Dead public API contradicted ADR 0002 | Re-add later | implemented |
| R-19 | Entry points catch non-cancellation `Exception` (not `Error`) → `Failed(host_error)`; `IncompatibleSessionFormatException` rethrown | Every run must yield a `RunResult`; JVM convention for `Error` | `StackOverflowError` from pathological input escapes `send()` | superseded by R-25 |
| R-20 | Transcript growth bounding deferred to M2; departures from guide §3 (`cancelled` result) and §8 (revalidate on reopen) recorded in ADR 0002 | Cheapest honest resolution | Long sessions are O(n²) in store writes until M2 | active |
| R-21 | One targeted repair round after the final fix wave introduced a regression | "No second wave" applies to residual findings, not regressions we introduced | One extra review round | implemented |

## Milestone 1.1 — maintainer directives (2026-09-06)

| Id | Ruling | Why | Cost if wrong | Status |
|---|---|---|---|---|
| R-22 | Package and group renamed to `es.wiyarmir.pizco` | Maintainer directive | — | implemented |
| R-23 | Latest compatible stable versions: Kotlin 2.4.10, coroutines 1.11.0, serialization 1.11.0, AGP 9.4.0, Gradle 9.7.1, Turbine 1.2.1, Arrow 2.2.3 (via `arrow-stack` BOM), JDK 21 | Maintainer directive "latest compatible versions of everything"; pre-release versions excluded | Re-pin if a combination proves incompatible | implemented |
| R-24 | Adopt Arrow typed errors with Kotlin context parameters: `Raise<ToolFailure>` on `Tool.execute`, `Either<StoreFailure, …>` on `SessionStore`, `ModelEvent.Failed(ModelFailure)` instead of `ModelException`, engine termination via `Raise` instead of a signal exception | Maintainer directive "too much throwing; arrow-kt with context parameters" | Public API break before any release (acceptable pre-1.0) | implemented |
| R-25 | Exceptions remain only for: coroutine cancellation (must propagate), programmer-error preconditions at construction time (duplicate tool name), and non-fatal throwables per Arrow's `NonFatal` — everything except `VirtualMachineError`, `ThreadDeath`, `InterruptedException`, `LinkageError` and `CancellationException` — are caught once at the boundary with Arrow `catch` and turned into typed failures (`host_error`, `tool_error`/`Uncertain`) | Everything else is a typed value | Same as R-19 | implemented |
| R-26 | `Session.open()` returns `Either<StoreFailure, SessionSnapshot>`; `send/resume/recover` keep returning `RunResult` (store failures already surface as `Failed(store_*)`) | Host-facing surface stays exception-free without `Either` on the hot path | Hosts unwrap one `Either` on open | implemented |
| R-27 | Code style enforced by ktfmt (Google style: 2-space indent, 100 columns) via the `com.ncorti.ktfmt.gradle` plugin (`0.27.0`, bundling ktfmt `0.64`), plus `.editorconfig` with `indent_size = 2` and `insert_final_newline = true`; `ktfmtCheck` gates CI | Maintainer directive; ktfmt is the maintainer's official formatter | Reformat churn once | implemented |
| R-28 | `stopOnCancellation` preserves a persisted pause (`AWAITING_CONFIRMATION`/`RECOVERY_REQUIRED`) exactly like `hostFailure` does; a cancellation landing between the pause persist and the `RunFinished` emit no longer folds the pause away | Final review of milestone 1.1 found the window; folding an `Uncertain` record defeats dedupe and permits a replay | A cancelled-while-paused run stays paused instead of being folded (recoverable via `resume`/`recover`) | implemented |

## Milestone 1.2 — PR #1 review (2026-09-06, plan `docs/superpowers/plans/2026-09-06-m1-2-pr-review.md`)

| Id | Ruling | Why | Cost if wrong | Status |
|---|---|---|---|---|
| R-29 | Operation identity = `tool@version:` + (`Tool.operationKey(input)` or canonical arguments); model call ids never participate; `ActionRecord.committed` marks a WRITE whose tool returned normally | PR #1 F6/F7: call-id reuse and memoised failures broke dedupe | Hosts must supply `operationKey` for legitimately repeated writes | implemented |
| R-30 | Unresolved WRITEs (`Started`/`Uncertain`) are replay barriers until reconciled; `recover(Abort)` keeps the barrier; new `Session.reconcile(actionId, resolution)` (`actionKey` since R-42); blocked requests get `unresolved_write` feedback | PR #1 F1/F2 | Extra host API; a blocked model turn | implemented |
| R-31 | `Approve`/`Reject`/`recover` carry the target `ActionId` and are rejected on mismatch | PR #1 F3 | Small API break pre-1.0 | implemented |
| R-32 | Wall deadline enforced with `withTimeoutOrNull(remaining)` around every suspending host boundary; WRITE timeout → recovery required; `canCallTool` + `ensureActive` rechecked at dispatch on every path; resume/recover use persisted budgets; cleanup persistence bounded by `Budgets.cleanupDeadline` | PR #1 F4/F5 | Deadline now interrupts slow tools (documented) | implemented |
| | Note: `loadTracked()` (the store load at the very start of `send`/`resume`/`recover`, before a run-specific `BudgetTracker` exists) bounds its load by the full `config.budgets.wallDeadline`, not a tracked remainder — no tracker exists yet at that point to compute a narrower "time remaining in this run" value. A timeout there maps to `RunResult.Failed(STORE_ERROR, "store did not respond before the wall deadline")`. | | | |
| R-33 | Engine control flow uses an explicit `Step { Continue, Stop(result) }`; `Raise` stays only for typed failures; `RaiseCancellationException` guards and `DelicateRaiseApi` removed | PR #1 design recommendation; the guards were a smell | One more engine refactor | implemented |
| R-34 | `SessionState.lastRun: RunSummary?` retains the last terminal outcome after `activeRun` is cleared | Guide §7; PR #1 follow-up | Slightly larger state | implemented |
| R-35 | `SessionConfig.epochClock` defaults to real wall-clock time, never `0L` | PR #1 follow-up: silent expiry disable | None | implemented |
| R-36 | All exit paths (terminal, cancellation, host failure, deadline, reopen) go through one pure transition module; interrupted tool calls get a matching `interrupted` `ToolResult` in the transcript | PR #1: bugs arose from divergent exit paths; orphan tool-call gap | None | implemented |
| R-37 | Project renamed from `pizca` to `pizco` everywhere (package `es.wiyarmir.pizco`, modules `pizco-core`/`pizco-testing`, namespaces, docs, GitHub `wiyarmir/pizco`); historical rows above keep their original wording only where they quote a superseded name | Maintainer directive 2026-09-06 | None | implemented |
| R-38 | Scenario files are JSON (kotlinx.serialization), predicates are Kotlin; the strategy's YAML is illustrative | Avoid a YAML dependency | Less readable fixtures | active |
| R-39 | First remote adapter is OpenAI-compatible chat completions (streaming SSE, tool calls, injected Ktor client) | Serves hosted providers and locally served small models alike | A second adapter needed for Anthropic-specific features | active |
| R-40 | Barrier fixtures (`Barrier`, `BarrierTool`, `BarrierStore`, `BarrierSink`) in `pizco-testing` control ordering at the strategy's six named points; no sleeps to create races | Testing strategy Layer 1 | Fixture maintenance | implemented |
| R-41 | Cancelling a READ tool mid-execution records `Cancelled` and appends an `interrupted` `ToolResult` so every assistant tool call in the transcript has a paired result; cancellation still never continues the loop | Testing strategy Layer 1: reopen after interrupted execution must yield valid model context | One extra transcript message | implemented |

## Milestone 1.3 — PR #1 follow-up review (2026-09-07, plan `docs/superpowers/plans/2026-09-07-m1-3-pr-review-2.md`)

| Id | Ruling | Why | Cost if wrong | Status |
|---|---|---|---|---|
| R-42 | Every action record carries a runtime-owned durable `ActionKey` (128-bit, from `IdGenerator`), distinct from the model call id; `Approve`, `Reject`, `recover` and `reconcile` address that key; dedupe exclusion and reconciliation match exactly one record by key | Follow-up review G1/G2: provider call ids are reused across runs and cannot identify what a caller approved or reconciled | Hosts pass keys instead of call ids (pre-1.0 API break) | implemented |
| R-43 | The unresolved-write barrier is checked for every WRITE regardless of `deduplicateWrites`; the flag gates only reuse of committed outcomes | Follow-up review G3 | Intentional repeated writes still need reconciliation of any unresolved attempt | implemented |
| R-44 | Interrupt normalisation persists the live `tracker.usage` into a recovery checkpoint; the checkpoint persist on a zero-wall path runs under `cleanupDeadline` | Follow-up review G4: a stale checkpoint restored spent time on `recover` | None | implemented |
| R-45 | A minimal Swift export/consumption spike is scheduled in milestone 2.1 alongside the first HTTP adapter, before the API expands further | Reviewer recommendation: challenge Kotlin-only signatures early | Milestone 2.1 grows | scheduled |
| R-46 | Recovery resolutions and resume decisions (`recover(Succeeded/DidNotHappen)`, and `resume()`'s expiry/`Reject`/`Deny` rejections) are persisted through the `cleanupDeadline`-bounded checkpoint path, independent of the run's remaining wall budget; `reconcile()` is unaffected - it is bounded by a full `wallDeadline`, not a live tracker, so it never faced this hazard; only further model/tool work is subject to the wall deadline | PR #1 M2-readiness review (2026-09-08): with the wall budget exhausted the resolution/rejection CAS never started and verified success (or the rejection decision) was lost | None | implemented |

