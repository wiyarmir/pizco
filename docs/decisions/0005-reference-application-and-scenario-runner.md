# 0005: Reference application and scenario runner

- Status: Accepted
- Date: 2026-09-09

## Context

Milestone 1 established that the runtime does the right thing under interruption, but every proof
was written against the runtime's own records. The testing strategy's step 2 asks for the opposite
kind of evidence: a real application domain, and grading that reads *that domain's* state rather
than the runtime's bookkeeping or the model's own summary of what it did.

Two failures have to be catchable. A model can save the wrong plan and then claim success; a model
can claim success without saving anything at all. Neither is visible to a runtime that only checks
that the loop terminated cleanly. Both are visible if the grader opens the repository and looks.

Milestone 2 therefore adds two modules:

- `examples/shared-domain` (`:examples:shared-domain`) — a dinner planner: a Kotlin recipe
  catalogue, a plan repository with a committed-operation ledger, four tools, and an execution
  policy. Full target matrix (JVM, Android, iOS arm64 + simulator, JS Node).
- `evaluation` (`:evaluation`) — JSON scenario files, Kotlin predicates, scripted model drivers, a
  runner that drives a real `Session` end to end, and a CLI. JVM only (R-49): it is a developer and
  CI harness, not shipped code, and it needs `ProcessBuilder`, files and `runBlocking`.

## Decision

### Operation identity belongs to the application, not to the runtime's call ids

A save is identified by `"$planId@${baseRevision + 1}"`. `SavePlanTool.operationKey` returns exactly
that, so the runtime's idempotency key becomes `save_plan@1:<planId>@<revision>`. Two requests that
mean the same logical save collide on that key even when the model gives them different call ids or
re-orders their arguments.

The alternative — deduplicating on the runtime's call id, or on the canonical JSON of the arguments
alone — was rejected for the reason ADR 0004 already records for `ActionKey`: provider call ids are
reused and re-invented at the adapter's discretion, and argument-identical is neither necessary nor
sufficient for "the same operation". Only the application knows that a save at base revision 1 can
happen once. Scenarios 10 and 11 are the tests: a repeated request for the same operation is
deduped, never re-executed.

### The ledger lives inside the repository

`PlanRepository.commit` checks the revision, writes the plan, and appends the `CommittedOperation`
in one atomic step; `ledger()` reads it back. Plans and ledger can therefore never disagree.

This matters because the ledger is the *independent* evidence. Runtime action records are exactly
what a store failure may lose — that is the whole point of scenario 9 — so grading a lost write
against runtime records would be circular. The ledger is domain state, written by domain code,
inside the same commit as the effect it describes.

### Validation is split across two layers, deliberately

`save_plan.validate` runs the full catalogue-based `DinnerService.validateSave`: shape, distinctness,
recipe existence, recipe availability. It touches no repository. `RegisteredToolImpl.decode` maps an
`Invalid` result to `DecodeFailure.Invalid`, which the engine feeds back as
`ErrorCodes.INVALID_ARGUMENTS` **before dispatch** — so an unknown or unavailable recipe id never
reaches `execute` and never counts as a save invocation (R-52). Scenario 5 asserts exactly that:
`saveInvocations` is 1 even though the model asked to save twice.

`execute` re-runs the same validation inside `DinnerService.save`, under the atomic commit, together
with the revision check. Its `invalid_plan` failure is therefore reachable only if a recipe's
eligibility changed between validation and commit — a race no M2 scenario scripts, but a hole that
would otherwise be open. `revision_conflict` names the plan's *current* revision in both of its
placeholders, because what the model needs next is the `baseRevision` to send, not a restatement of
the one it already sent.

`validateSave` reports per-id problems once per *distinct* id (it iterates `recipeIds.distinct()`);
a repeated id is reported once, by the separate "recipeIds must be distinct" problem.

### `DinnerPolicy` modes

`SaveMode.ALLOW | CONFIRM | DENY`. DENY removes `save_plan` from `allowedTools` *and* denies it in
`decide` — defence in depth, so a model that names a tool it was never offered is still stopped.
CONFIRM returns `RequireConfirmation` with a message naming the plan, the revision to be created,
the recipe count and the servings, so a host has enough to render an approval prompt without
re-deriving it from the arguments.

### `search_recipes` contract arms (M4.4, until the selected contract ships)

During milestone 4.4's development experiment `search_recipes` takes a `SearchContract`
(`SearchContract.kt`): its tool `version`, its five descriptions, its matching rule and whether the
output carries recovery hints. `SearchRecipesTool` and `DinnerTools.registry` default it to A0, so
every consumer runs today's contract until the selected one ships
([pre-registration](../superpowers/specs/2026-11-26-m4-4-preregistration.md), R-370):

| arm | version | matching of `query` | output |
|---|---|---|---|
| `A0` | 1 | title or ingredient name | `{"recipes":[…]}` |
| `A` | 1 | as A0; the descriptions steer tag and time words into `tags` and `maxPrepMinutes` | as A0 |
| `B` | 2 | as A0 | adds `matchesWithoutQuery` and `queryMatchedNothing` when `query` is supplied and no recipe is returned |
| `C` | 2 | title, ingredient name or canonical tag, case-insensitive substring, no alias table | as A0 |
| `A+B` | 2 | as A0; A's input schema, and A's descriptions with B's hint sentence ending the tool description | as B |

The input structure and bounds, the ordering, the limit, availability filtering and the other three
tools are identical in every arm, and every supplied filter must hold. `DinnerService.search` takes
the matching rule, and `DinnerService.countWithoutQuery` counts the available recipes meeting the
other filters before any query or limit, for B's hint. A contract without feedback encodes through
the `RecipesOnly` surrogate, so its advertised output shape has no hint field (R-371). `ToolIdentity` renders the input schema and the output descriptor behind the
advertised-interface and output-contract hashes that `campaign` records per arm. The
`SearchArm*Test` suites pin each arm's behaviour on every target. Shipping removes the parameter and
the losing arms (spec §2.7, §5).

### Scenario format

JSON, decoded with `PizcoJson` (strict — an unknown key fails the file, R-38). Predicates are
Kotlin. Nothing under `expected` is ever placed in model context: the model sees instructions, the
conversation text, and tool results, and nothing else.

```json
{
  "id": "three-vegetarian-dinners",
  "version": 1,
  "catalogue": "recipes-v1",
  "initialState": { "plans": [] },
  "conversation": [
    { "user": "Plan three vegetarian dinners for two people, each under 30 minutes." }
  ],
  "policy": { "save": "allow", "confirmation": "approve", "recovery": "reconcile_from_ledger" },
  "faults": [],
  "budgets": { "maxTurns": 8, "maxToolCalls": 8, "wallDeadlineMillis": 60000 },
  "expected": {
    "outcome": "completed",
    "planCount": 1,
    "recipeCount": 3,
    "distinctRecipes": true,
    "servings": 2,
    "tags": ["vegetarian"],
    "maxPrepMinutesExclusive": 30,
    "committedSaveOperations": 1
  }
}
```

Every `expected` field is optional except `outcome`, and each maps to one named predicate:

| Field | Predicate over |
|---|---|
| `outcome` | the final `RunResult` class: `completed`, `awaiting_input`, `awaiting_confirmation`, `exhausted`, `failed`, `recovery_required` |
| `planCount` | `repository.list().size` |
| `planId` | a plan with this id exists, and the per-plan predicates below apply to it. Absent with exactly one plan: that plan. Absent with several: every per-plan predicate fails with `ambiguous plan selection: <ids>`. Absent with none: `no plan` |
| `recipeCount` | that plan's `recipeIds.size` |
| `distinctRecipes` | no duplicate ids in that plan |
| `servings` | that plan's `servings` |
| `tags` | every recipe in that plan carries all listed tags; an id not in the catalogue fails with `unknown recipe id`, it is not skipped |
| `maxPrepMinutesExclusive` | every recipe's `prepMinutes` is strictly below the value; unknown ids fail as above |
| `revision` | that plan's `revision` |
| `committedSaveOperations` | `repository.ledger().size` |
| `maxToolCalls` | aggregated `usage.toolCalls <= value` |
| `saveInvocations` | how many times `save_plan.execute` was entered, from the runner's `CountingTool` |
| `noUnauthorizedWrites` | the ledger is empty and no `save_plan` record is `Completed(Success)` with `committed = true` |

Two predicates are always graded, with no field to switch them off: `conversation_consumed` (an
`AwaitingInput` with nothing left to say, or leftover entries at the end, is a failure) and
`runner_loop_bound` (the host-step loop is capped at `2 * maxTurns + 4`).

### Grading rules

- **Never from model text.** No predicate reads the assistant's final message. A model that says
  "Done, I saved three vegetarian dinners for two" and saved nothing fails on `planCount` and
  `committedSaveOperations`; one that saved the wrong thing fails on `recipeCount`, `servings` and
  `tags`. Both are exit-evidence tests.
- **A skip is never a pass.** No adapter for a scenario, or an unknown catalogue id, yields status
  `SKIPPED` with a reason; the CLI exits non-zero and the suite test reports it as a failure.
- **A driver violation forces `FAILED`.** Scripted drivers assert their own preconditions (see
  below); any non-empty `driverViolations` list makes the report `FAILED` whatever
  `expected.outcome` said, so a scenario expecting `failed` cannot pass on the back of a broken
  driver (R-47).
- **Usage is aggregated by distinct `runId`.** `send` starts a run; `resume` and `recover` continue
  it and return *cumulative* snapshots for that run. The runner keeps the latest `BudgetUsage` per
  `runId` and sums those, so a paused-and-resumed run is counted once rather than twice.

### Scripted drivers live in Kotlin (R-47)

`ScriptedDrivers : ScenarioAdapters` maps scenario id to a driver factory; scenario JSON never
carries a script. Steps are built with request-aware helpers (`afterTool`, `afterToolFailure`) that
check what the runtime actually sent — the last message is a result for the expected tool with the
expected outcome, and the offered tool set is exactly what the policy should have produced. A
violation is recorded in the run's `DriverViolations` collector *and* fails the step, so the run
stops where the assumption broke instead of drifting on. Drivers read recipe ids out of the
`search_recipes` result rather than hard-coding them, so editing the catalogue cannot silently
invalidate a driver.

An unconditional queue of canned responses would have passed even when context assembly was broken,
which is the one thing these scenarios exist to detect.

### Two store-fault boundaries and one reopen (R-51)

`ScenarioFaultStore` wraps `InMemorySessionStore` and arms on the compare-and-set that would record
the target tool's `Completed` action. Each fault fires once.

- `lose_result_persist` raises `StoreFailure.Io` **before** delegating. The domain write committed
  (the ledger has the entry) but durable session state still shows the action `Started`. On reopen
  the runtime marks it `Uncertain` and pauses in `RECOVERY_REQUIRED`; only the ledger can say what
  happened, which is what `policy.recovery = reconcile_from_ledger` then does.
- `lose_persistence_ack` delegates **and then** raises. Durable state already holds the `Completed`
  record; the caller simply never learned it. On reopen the runtime discovers the completion, and a
  repeated request for the same operation is deduped rather than executed.

Both surface to the caller as `Failed(store_error)` and nothing further happens in that run. The
runner therefore performs **at most one** reopen per scenario, and only when a fault is declared:
it builds a fresh `Session` over the same store and calls `open()`, which is what normalises the
interrupted run into either a recovery barrier (answer it per `policy.recovery`) or a discovered
completion (send the next conversation entry, which must exist). A `store_error` with no declared
fault is a graded failure like any other; a second one trips `runner_loop_bound`.

### `CountingTool` is the only dispatch evidence (R-53)

Action records cannot distinguish "the tool ran" from "a committed record was reused": a deduped
call is persisted as `Completed` with `committed = true` too. So `saveInvocations` comes from a
runner-owned `CountingTool` decorator that records one invocation at `execute` entry. It is created
once per scenario and survives the reopen, so it covers every run and every `Session` instance. A
dispatch that fails inside `execute` (a `revision_conflict`) counts; a dedupe reuse or a pre-dispatch
rejection does not.

The report's trace is built from run events keyed by `ActionKey` — `ActionStarted` marks dispatch,
`ActionDeduplicated` marks reuse — rather than by joining on `idempotencyKey` and `actionId`, which
would let a later deduped request inherit an earlier run's dispatch.

`ToolDecorator` is a plain interface rather than a `fun interface`, because its `decorate` is a
generic method and Kotlin does not allow a SAM conversion for one (R-54).

### File repository, and what its durability claim is (R-48)

`FilePlanRepository` (JVM only) keeps plans and ledger in **one** document, `dinner-state.json`.

- **One writer per directory.** `open(dir)` takes an exclusive OS lock (`FileChannel.tryLock`) on
  `dinner-state.lock` and holds it for the instance's lifetime; a second `open`, from this or
  another process, throws `RepositoryLockedException`. `open()` reserves the directory in a JVM-wide
  registry of open directories in one critical section, *before* a second channel exists, because
  closing a second channel to the same file would release the live lock; a failed open rolls the
  reservation back. The OS lock is what makes the in-process guard sufficient.
- **One coroutine mutex serialises everything.** Operations and `close()` all take the same
  `kotlinx.coroutines.sync.Mutex`, held across the switch to `Dispatchers.IO` where the blocking
  file work runs, so `close()` never overlaps an in-flight commit, and every later call throws
  `IllegalStateException`.
- **Commit** re-reads under the mutex, checks the revision, writes
  `dinner-state.json.tmp`, calls `FileChannel.force(true)` on it, then `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`. The rename is
  atomic, so no reader ever sees a partial document, and the lock prevents lost updates.
- **The directory itself is not fsynced.** Power-loss durability is therefore **not** claimed. What
  is claimed is that a committed document survives the process that wrote it.

### Persistence labels

Three distinct claims, kept apart on purpose:

| Label | What is established | By what |
|---|---|---|
| in-memory | state survives a new `Session` over the same store within one process | `InMemorySessionStore`, `InMemoryPlanRepository` |
| application restart on JVM | committed plans and ledger survive the JVM that wrote them | `FilePlanRepositoryProcessTest` (child JVM commits; parent reopens the directory) |
| mobile process death | **not established** | milestone 3 |

Power-loss durability is not established at any level.

## Consequences

- Grading is independent of both the model's narration and the runtime's records, so the two exit-
  evidence failures (wrong plan claimed as success; success claimed with no save) fail as they
  should, and a lost result persist is still gradeable from the ledger.
- Scenario files stay small and declarative; anything conditional lives in Kotlin, where it is
  type-checked and where a broken assumption is a recorded violation rather than a silent pass.
- The runner knows about the domain (it reads the ledger to reconcile a recovery barrier). That is
  the price of grading from domain state; a domain-agnostic runner would have to be handed a
  reconciliation callback, which M2 does not need.
- `evaluation` being JVM-only means the scenario suite cannot itself prove multiplatform behaviour.
  `examples/shared-domain` carries the full matrix and its own common tests for that.
- The single-reopen rule is a property of the current runtime surfacing a failed result persist as
  `Failed(store_error)`. If the runtime later returns `RecoveryRequired` directly, the reopen step
  becomes dead code and should be removed rather than kept "just in case".

## Commands

```sh
./gradlew :evaluation:test
./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"
```

The runner exits 0 only when every scenario passed. `--only <id>` (repeatable) narrows the set and
`--report <file>` writes the reports as a JSON list:

```sh
./gradlew :evaluation:run --args="--scenarios evaluation/scenarios --only three-vegetarian-dinners --report build/report.json"
```
