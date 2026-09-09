# Working agreements for agents on pizco (AGENTS.md)

These are maintainer directives. They bind every agent session on this repository. If a rule here
conflicts with a tool's default behaviour, this file wins.

## Decisions live in the repository

- A decision, ruling, or maintainer correction that is not committed to this repository is not
  recorded. Agent memory, chat, PR descriptions, and scratch ledgers are not records.
- Rulings taken during a build go to `docs/decisions/rulings.md` in the same PR. Design changes go
  to the affected ADR under `docs/decisions/`. Deferred follow-ups go to `docs/roadmap.md`.
  Observations that contradicted a plan go to that plan's findings log.

## Diagnose, do not work around

- If a prescribed shape does not compile, read the compiler error, find the cause, and land the
  intended shape, or report the exact error. Never substitute a different shape because the tests
  still pass.

## Concurrency

- Follow https://kotlinlang.org/docs/shared-mutable-state-and-concurrency.html. Thread-safe data
  structures or atomics for simple counters and append-only collectors. Coarse-grained confinement
  when state has a natural owner. A coroutine `Mutex` when shared state must be modified
  periodically and has no natural owner, with the critical section around the whole transaction.
- No JVM blocking locks (`ReentrantLock`, broad `synchronized`) around coroutine-visible state. One
  mechanism per protected state or ownership boundary; never stack redundant mechanisms on the same
  state. Distinct boundaries may each have their own: `FilePlanRepository` deliberately has a
  coroutine `Mutex` (coroutine-level transaction), an OS file lock (process-level ownership) and a
  short JVM registry guard (same-JVM duplicate opens), per R-55. A non-suspending API boundary is
  not a reason for a blocking lock: make the operation `suspend` instead. Blocking file I/O runs on
  `Dispatchers.IO`.

## Documentation

- ADRs and README describe the current design. A removed or superseded mechanism gets at most a
  one-line historical note. `docs/decisions/rulings.md` is the audit trail and keeps superseded rows
  marked as such.
- Never publish a command in docs that was not run.

## Pull requests

- Re-fetch reviews and inline comments immediately before declaring a review response complete.
- Never reply to PR comments or reviews on the maintainer's behalf. Fix, push, stop.
- Conventional-commit subjects. No AI attribution trailers of any kind.
- Milestone work runs on a branch named for the milestone, in place, with one PR.

## Build and tests

- Every change passes `./gradlew ktfmtCheck` and the JVM suites; changes to `commonMain` also pass
  `testAndroidHostTest iosSimulatorArm64Test jsNodeTest`. CI runs on the self-hosted macOS runner.
- Tests assert domain effects (repository state, ledger, invocation counts), not only emitted text.
