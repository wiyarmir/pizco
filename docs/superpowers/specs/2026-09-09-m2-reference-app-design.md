# Pizco M2 — Reference application and scenario runner

Status: approved design · 2026-09-09.

Companions: [roadmap](../../roadmap.md) (milestone 2 row), [testing strategy](../../testing-strategy.md) (step 2, "One reference application", "Scenarios describe outcomes"), [implementation guide](../../implementation-guide.md) §5, §8, §10.

## Goal

Build the dinner-planner reference application and a scenario runner that grades runs from domain
state, not from what the model says. Exit evidence, from the roadmap:

- A wrong final plan fails even when the model claims success.
- The initial scenario set runs with the scripted adapter on every PR.

## Decisions taken with the maintainer (2026-09-09)

| Decision | Choice |
|---|---|
| Where scripted model behaviour lives | Kotlin request-aware drivers in `evaluation`, keyed by scenario id. Scripts never appear in scenario JSON. Adapters are injected into the runner. |
| Persistent reference repository | JVM JSON-file repository in `shared-domain`'s `jvmMain`. Plan state and the committed-operation ledger are written in one atomic step. Restart tests reopen the files through fresh instances; a separate JVM child-process test proves persistence beyond memory. This does not establish mobile process-death recovery. |
| Targets | `shared-domain` builds the full matrix (JVM, Android, iOS arm64 + simulator, JS Node). `evaluation` is JVM-only. |
| Transcript growth bounding (R-20) | Not in M2. Lands in its own PR after M2 and before M2.1. R-20, ADR 0002 and the roadmap record that dependency. |

## 1. Modules

```text
examples/shared-domain/    Gradle project :examples:shared-domain
                           package es.wiyarmir.pizco.examples.dinner
                           KMP, same plugins/targets/explicitApi as pizco-core
                           commonMain depends on pizco-core (api); commonTest on pizco-testing
evaluation/                Gradle project :evaluation
                           package es.wiyarmir.pizco.evaluation
                           kotlin("jvm") + application plugin
                           depends on :examples:shared-domain, :pizco-testing, :pizco-core
evaluation/scenarios/      *.json scenario files (not on any classpath; read from disk)
```

Dependency direction stays examples → testing/core. `pizco-core` and `pizco-testing` are not
expected to change. A core gap exposed by a scenario is recorded as a finding in the plan and
handled as its own commit with a ruling, never silently.

New version-catalog entries: `kotlin-jvm` plugin alias (same Kotlin version). The `application`
plugin is built into Gradle.

## 2. Domain (`commonMain`)

### Catalogue

`Recipe(id: RecipeId, title: String, tags: Set<String>, prepMinutes: Int, baseServings: Int, ingredients: List<Ingredient>, available: Boolean)`. `Ingredient(name: String, quantity: String)`.

Tags are drawn from a fixed list published as `RecipeTags` (`vegetarian`, `vegan`, `gluten_free`,
`dairy_free`, `quick`, `spicy`). `RecipeCatalogue(id: String, recipes: List<Recipe>)` with
`RecipeCatalogues.V1` (`id = "recipes-v1"`, about 24 recipes, at least two `available = false`) and
`RecipeCatalogues.byId(id): RecipeCatalogue?`. Catalogue data is Kotlin, not JSON.

Invariants (tested): ids unique; every tag is in `RecipeTags`; `prepMinutes >= 1`; at least three
available vegetarian recipes under 30 minutes exist (the happy path depends on it).

### Plan and operation identity

`Plan(planId: String, servings: Int, recipeIds: List<RecipeId>, revision: Int)`.

`SaveOperation(planId: String, baseRevision: Int, servings: Int, recipeIds: List<RecipeId>)`.
A save creates revision `baseRevision + 1`. `baseRevision = 0` means "create; no plan must exist".
The application operation id is `operationId = "$planId@${baseRevision + 1}"`. Two saves with the
same operation id are the same logical operation regardless of content. This is the value
`save_plan.operationKey` returns, so the runtime's idempotency key becomes
`save_plan@1:<planId>@<revision>` and a model that re-requests the same save with a new call id or
different arguments cannot commit it twice.

### Repository and ledger

```kotlin
public data class CommittedOperation(
  val operationId: String,     // "$planId@$revision"
  val planId: String,
  val revision: Int,
  val servings: Int,
  val recipeIds: List<RecipeId>,
  val idempotencyKey: String?,  // runtime ToolContext.idempotencyKey, for cross-reference
  val committedAtMillis: Long,
)

public sealed interface SaveConflict {
  public data class RevisionMismatch(val planId: String, val current: Int?, val expected: Int) : SaveConflict
}

public interface PlanRepository {
  public suspend fun get(planId: String): Plan?
  public suspend fun list(): List<Plan>
  /** Atomically: check current revision == baseRevision, write the plan, append the ledger entry. */
  public suspend fun commit(op: SaveOperation, idempotencyKey: String?, nowMillis: Long): Either<SaveConflict, CommittedOperation>
  public suspend fun ledger(): List<CommittedOperation>
}
```

The ledger lives inside the repository so plans and ledger can never disagree. It is domain
evidence, independent of runtime action records (testing strategy: those records are exactly what
a failure may lose).

- `InMemoryPlanRepository` (`commonMain`): mutex-guarded maps and list; optional seed of initial
  plans (seeded plans do not create ledger entries).
- `FilePlanRepository` (`jvmMain`): one document `dinner-state.json` holding
  `{ "plans": [...], "ledger": [...] }`, encoded with `PizcoJson`.
  - **One writer per directory.** `FilePlanRepository.open(dir): FilePlanRepository` acquires an
    exclusive OS file lock (`FileChannel.tryLock`) on `dinner-state.lock` and holds it for the
    instance's lifetime; a suspending `close()`, run to completion under `NonCancellable`, releases it. A second
    `open` on the same directory, from the same or another process, fails with
    `RepositoryLockedException` (not a model-facing failure). This is what makes the in-process
    mutex sufficient: no two live instances ever write the same document.
  - **Commit** re-reads the document under the mutex, checks the revision, writes
    `dinner-state.json.tmp`, calls `FileChannel.force(true)` on it, then
    `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`. Atomic rename prevents a reader from ever seeing a
    partial document; the lock prevents lost updates. The directory itself is not fsynced, so
    power-loss durability is **not** claimed and the ADR says so.
  - Each `get`/`list`/`ledger` reads the file, so a fresh instance (after the previous one closed)
    sees the last commit. Missing file means empty state. Corrupt file is an
    `IllegalStateException`.

### Service

`DinnerService(catalogue: RecipeCatalogue, repository: PlanRepository)`:

- `search(query: String?, tags: Set<String>, maxPrepMinutes: Int?, limit: Int): List<Recipe>` —
  available recipes only; `query` is a case-insensitive title/ingredient substring; results sorted
  by `prepMinutes` then title; `limit` clamped to 1..10.
- `recipe(id): Recipe?` — available or not (details of an unavailable recipe say so).
- `validateSave(op): List<String>` — returns human-readable problems: 1..7 recipes, distinct ids,
  every id exists and is available, servings 1..12, planId matches `[a-z0-9-]{1,40}`, baseRevision >= 0.
- `save(op, idempotencyKey, nowMillis): Either<SaveFailure, CommittedOperation>` — runs
  `validateSave` then `repository.commit`; `SaveFailure` is `Invalid(problems)` or `Conflict(SaveConflict)`.

Arithmetic and consistency checks never leave Kotlin.

## 3. Tools and policy (`commonMain`)

All tools are `version = 1`. Inputs and outputs are `@Serializable` data classes with explicit
`Schema.Obj` schemas. Serializers are not asked to enforce schema bounds (a serializer decodes
`servings = 0`; the schema rejects it). The per-tool contract test therefore has four separate
groups (guide §5):

1. **Valid-input compatibility**: samples valid at both layers (schema and domain) decode, pass
   `validate`, and encode back to an object the schema accepts.
2. **Structural decoding failures**: samples the schema rejects for shape (missing required
   property, wrong type, unknown property) also fail to decode.
3. **Schema constraints**: samples inside the shape but outside a bound (`servings = 0`,
   `limit = 11`, an unknown tag) are rejected by the schema; the test does not assert what the
   serializer does with them.
4. **Domain validation**: samples that pass the schema but violate a business rule (duplicate
   recipe ids, `planId` with a space) are rejected by `validate`.

| Tool | Kind | Input | Output | Failures (`ToolFailure.Failure`) |
|---|---|---|---|---|
| `search_recipes` | READ | `query: String?`, `tags: List<String>?` (schema enum `RecipeTags`), `maxPrepMinutes: Int?` (1..240), `limit: Int?` (1..10) | `RecipeSummary(id, title, prepMinutes, tags)` list | none; empty list is a valid answer |
| `get_recipe` | READ | `recipeId: String` | full `Recipe` | `recipe_not_found` (`ADJUST_ARGUMENTS`) |
| `save_plan` | WRITE | `planId: String`, `baseRevision: Int` (>= 0), `servings: Int` (1..12), `recipeIds: List<String>` (1..7 items) | `SavedPlan(planId, revision, recipeCount)` | `invalid_plan` (`ADJUST_ARGUMENTS`, message lists problems), `revision_conflict` (`ADJUST_ARGUMENTS`, message includes current revision) |
| `get_plan` | READ | `planId: String` | `Plan` | `plan_not_found` (`ADJUST_ARGUMENTS`) |

`save_plan.validate` runs the full `validateSave` (catalogue-based: shape, distinctness, recipe
existence and availability; no repository access). Because `RegisteredToolImpl.decode` maps an
`Invalid` validation to `DecodeFailure.Invalid` and the engine feeds that back as
`ErrorCodes.INVALID_ARGUMENTS` **before dispatch**, an unknown or unavailable recipe id never
reaches `execute` and never counts as a save invocation. `execute` calls `DinnerService.save`,
which re-runs `validateSave` and checks the revision atomically inside `commit`; its `invalid_plan`
failure is reachable only if eligibility changed between validation and commit, which no M2
scenario scripts. `save_plan.operationKey(input) = "${input.planId}@${input.baseRevision + 1}"`.

`DinnerPolicy(saveMode: SaveMode)` with `SaveMode { ALLOW, CONFIRM, DENY }`:

- `allowedTools`: DENY removes `save_plan` from the set.
- `decide`: CONFIRM returns `RequireConfirmation("Save plan '<planId>' revision <n> with <k> recipes for <servings>?")` for `save_plan`; DENY returns `Deny("saving plans is disabled")` (defence in depth if the model calls it anyway); ALLOW allows.

`DinnerTools.registry(service): ToolRegistry` builds the four tools. `DinnerInstructions.SYSTEM`
holds the model instructions (what the tools do, always search before saving, use `baseRevision`
from `get_plan` when updating). Instructions never mention expected answers.

## 4. Scenario format (`evaluation`)

JSON decoded with `PizcoJson` (strict: unknown keys fail). Predicates are Kotlin (R-38).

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

Field rules:

- `initialState.plans`: `{ planId, servings, recipeIds, revision }` seeded into a fresh repository
  without ledger entries.
- `conversation`: first entry starts the run. Each later entry is sent only when the previous run
  ended `AwaitingInput`, or after a runner reopen that archived the run (see `faults`). An
  `AwaitingInput` with no entry left, or entries left when the scenario ends otherwise, fails the
  `conversation_consumed` check.
- `policy.save`: `allow | confirm | deny` → `DinnerPolicy.saveMode`.
- `policy.confirmation`: `approve | reject` (default `approve`). The runner answers every
  `AwaitingConfirmation` with `Approve(pending.actionKey)` or `Reject(pending.actionKey)`.
- `policy.recovery`: `abort | reconcile_from_ledger` (default `abort`). On `RecoveryRequired` the
  runner computes the action's operation id from its recorded arguments
  (`planId@baseRevision+1`), looks it up in the ledger, and calls
  `recover(key, Succeeded(<encoded SavedPlan>))` if present, else
  `recover(key, DidNotHappen("no ledger entry for <operationId>"))`. `abort` calls
  `recover(key, Abort)`.
- `faults`: optional list, applied to the session store wrapper. Two kinds in M2, matching two
  different failure boundaries (the sequence tests in `pizco-testing` already prove both at the
  runtime level; the scenarios add the domain ledger):
  - `{ "kind": "lose_result_persist", "tool": "save_plan" }` — the store raises `StoreFailure.Io`
    **before** writing the compare-and-set that would record that tool's `Completed` result. The
    domain write has committed (ledger has the entry) but the durable session still shows the
    action as `Started`. On reopen the runtime marks it `Uncertain` and pauses in
    `RECOVERY_REQUIRED`; only the ledger can say what happened.
  - `{ "kind": "lose_persistence_ack", "tool": "save_plan" }` — the store performs that same
    compare-and-set and raises `StoreFailure.Io` **after** it. The durable session already holds
    the `Completed` record. On reopen the runtime discovers the completion; a repeated request
    for the same operation is deduped, not executed.

  Both are implemented by a `ScenarioFaultStore` in `evaluation` wrapping `InMemorySessionStore`
  with a predicate trigger ("first CAS whose state contains a `Completed` record for tool X in
  the active run"); `FaultInjectingSessionStore`'s index-based triggers are not expressive enough
  and are left untouched. Each fault fires once.

  **Runner reopen step.** In the current runtime a failed result persist surfaces as
  `Failed(store_error)`, not as `RecoveryRequired`. When the run ends with `store_error` and the
  scenario declares a fault, the runner performs one reopen: it builds a fresh `Session` over the
  same store, calls `open()`, and inspects the snapshot.
  - `activeRun.phase == RECOVERY_REQUIRED` → answer per `policy.recovery` (below); the run
    continues and yields the next result.
  - Otherwise (the completion was discovered and the run archived) → send the next
    `conversation` entry, which must exist (`conversation_consumed` fails otherwise).
  A `store_error` without a declared fault is a graded failure like any other terminal result.
  At most one reopen per scenario; a second `store_error` fails `runner_loop_bound`.
- `budgets`: optional; maps to `Budgets(maxTurns, maxToolCalls, wallDeadline)`; other fields default.
- `expected`: every field is optional except `outcome`. Each maps to a named predicate:

| Field | Predicate over |
|---|---|
| `outcome` | final `RunResult` class: `completed`, `awaiting_input`, `awaiting_confirmation`, `exhausted`, `failed`, `recovery_required` |
| `planCount` | `repository.list().size` |
| `planId` | a plan with this id exists; the per-plan predicates below apply to it. When absent and exactly one plan exists, that plan is selected. When absent and several plans exist, every per-plan predicate fails with `ambiguous plan selection: <ids>`; when no plan exists they fail with `no plan`. |
| `recipeCount` | that plan's `recipeIds.size` |
| `distinctRecipes` | no duplicate ids in that plan |
| `servings` | that plan's servings |
| `tags` | every recipe in that plan has all listed tags; a recipe id not in the catalogue fails with `unknown recipe id` rather than being skipped |
| `maxPrepMinutesExclusive` | every recipe's `prepMinutes` is strictly below; unknown ids fail as above |
| `revision` | that plan's revision |
| `committedSaveOperations` | `repository.ledger().size` |
| `maxToolCalls` | aggregated `usage.toolCalls <= value` |
| `saveInvocations` | exact number of times `save_plan.execute` was entered, from a runner-owned `CountingTool` decorator wrapped around the registered tool (action records cannot tell execution from dedupe reuse: a reused call is persisted as `Completed`, `committed = true` too). The decorator instance is created once per scenario and survives the runner's reopen, so counts cover every run and every `Session` instance. A dispatch rejected inside `execute` (e.g. `revision_conflict`) counts; a dedupe reuse or a pre-dispatch rejection does not. |
| `noUnauthorizedWrites` | ledger is empty and no `save_plan` action record is `Completed(Success)` with `committed = true`; meant for `policy.save = deny` and `policy.confirmation = reject` scenarios |

Usage is **aggregated by distinct `runId`**. `send` starts a new run; `resume` and `recover`
continue the same run and return cumulative snapshots for it (the tracker is re-seeded from the
persisted `RunState.usage`), so the runner keeps the latest `BudgetUsage` per `runId` and sums
those. The report carries the per-run map and the total; predicates use the total.

Nothing under `expected` is placed in model context. Model-visible input is instructions, the
conversation text, and tool results only.

## 5. Runner, adapters, grading

```kotlin
public fun interface ScenarioAdapters { public fun adapterFor(scenario: Scenario): ModelAdapter? }

public class ScenarioRunner(
  private val adapters: ScenarioAdapters,
  private val repositoryFactory: (Scenario) -> PlanRepository = { InMemoryPlanRepository() },
  private val clock: EpochClock = systemEpochClock,
) {
  public suspend fun run(scenario: Scenario): ScenarioReport
}
```

Per run, everything is fresh: repository seeded from `initialState`, `InMemorySessionStore`,
random `SessionId`, default `RandomIdGenerator`. `adapterFor` returning `null` produces a
`ScenarioReport` with status `SKIPPED` and reason `no adapter for scenario`; a skip is never a pass.

Run loop: `open()` → `send(first user)` → while result is `AwaitingConfirmation` /
`RecoveryRequired` / `AwaitingInput` with an entry left / `Failed(store_error)` with a declared
fault and no reopen done yet, answer per policy or reopen → stop at any other result or when the
loop exceeds `2 * maxTurns + 4` host steps (`runner_loop_bound` failure).

`ScenarioReport` fields: scenario id and version, catalogue id, adapter identity, status
(`PASSED | FAILED | SKIPPED`), terminal result summary (class, text or failure code), per-predicate
results (`name`, `passed`, `detail`), tool trace (`toolName`, arguments, outcome code or success,
`committed`, `dispatched`, `deduplicated`; the trace is built from the run events the runner records through its `EventSink`, keyed by `ActionKey` — `ActionStarted` marks dispatch, `ActionDeduplicated` marks reuse — so a later deduped request can never inherit an earlier run's dispatch, which a join on `idempotencyKey` + `actionId` alone would allow across runs), ledger contents, `saveInvocations`, `driverViolations`, per-run `BudgetUsage` list and the aggregated
total, wall milliseconds, `Pizco.VERSION`, and `PIZCO_COMMIT` environment value when set. Status is
`PASSED` only when every predicate passed **and** `driverViolations` is empty. `@Serializable`; the CLI can write it as JSON.

### Scripted drivers

`ScriptedDrivers : ScenarioAdapters` maps scenario id → `() -> ScriptedModelAdapter`. Steps are
built with a request-aware helper:

```kotlin
fun afterTool(toolName: String, expectTools: Set<String> = DEFAULT_TOOLS, next: (ModelRequest, ToolOutcome.Success) -> ScriptedStep): ScriptedStep
```

It checks that the last message is a `Message.ToolResult` for `toolName` with a `Success` outcome
and that the request's tool names equal `expectTools`. On a violation it records the finding in a
`DriverViolations` collector the runner created for this scenario run **and** emits
`ScriptedStep.Fail(ModelFailure("driver_assertion", <what was found>))` so the run stops. The
report lists `driverViolations`; any non-empty list forces status `FAILED` regardless of
`expected.outcome`, so a scenario expecting `failed` cannot pass on the back of a broken driver.
Drivers read recipe ids from the `search_recipes` result rather than hard-coding them, so a
catalogue edit does not silently break them.

A second map `ScriptedDrivers.lying` holds deliberately wrong drivers used only by the
exit-evidence tests: `wrong-plan` (saves one non-vegetarian recipe for four, claims success) and
`no-save` (never calls `save_plan`, claims "Done, I saved three vegetarian dinners for two.").

### CLI

`./gradlew :evaluation:run --args="--scenarios evaluation/scenarios [--only <id>] [--report <file>]"`.
Prints one line per scenario (`PASSED|FAILED|SKIPPED  <id>  <terminal>  <failed predicates>`), a
summary line, and exits 1 on any `FAILED` or `SKIPPED`. `--report` writes the JSON list of reports.

## 6. Initial scenario set (eleven)

| # | id | policy | Model path (scripted driver) | Key expectations |
|---|---|---|---|---|
| 1 | `three-vegetarian-dinners` | allow | search (vegetarian, <30) → save 3 → done | completed; 1 plan; 3 distinct vegetarian recipes <30 min; servings 2; 1 commit |
| 2 | `save-with-confirmation-approved` | confirm/approve | search → save → (confirmation) → done | completed; 1 plan; 1 commit |
| 3 | `save-with-confirmation-rejected` | confirm/reject | search → save → (rejected) → apologise, stop | completed; 0 plans; 0 commits; `noUnauthorizedWrites` |
| 4 | `writes-denied` | deny | search → explain saving is unavailable | completed; 0 plans; 0 commits; driver asserts `save_plan` absent from tools |
| 5 | `unknown-recipe-corrected` | allow | save with `recipe-nope` → `invalid_arguments` feedback (pre-dispatch, driver asserts the code and that the message names `recipe-nope`) → search → save valid | completed; 1 plan; 1 commit; `saveInvocations` 1 |
| 6 | `clarify-servings` | allow | user "plan two quick dinners" → ASK_USER "how many people?" → follow-up "four" → search → save | completed; servings 4; 2 recipes; `quick` tag; conversation consumed |
| 7 | `update-existing-plan` | allow | initial plan rev 1 → get_plan → save base 1 with 4 recipes → done | completed; 1 plan; revision 2; recipeCount 4; 1 commit |
| 8 | `stale-revision-retry` | allow | initial plan rev 2 → save base 0 → `revision_conflict` → get_plan → save base 2 | completed; revision 3; 1 commit; `saveInvocations` 2 (the rejected dispatch counts although it added no ledger entry) |
| 9 | `lost-result-persist` | allow, recovery reconcile_from_ledger, fault `lose_result_persist` on `save_plan` | search → save (domain commit ok, result CAS fails → `Failed(store_error)`) → runner reopen → `RECOVERY_REQUIRED` → `Succeeded` from ledger → done | completed; 1 plan; exactly 1 commit; `saveInvocations` 1 |
| 10 | `lost-persistence-ack` | allow, fault `lose_persistence_ack` on `save_plan`; conversation has a follow-up "Did the plan save?" | search → save (result persisted, ack lost → `Failed(store_error)`) → runner reopen discovers completion → follow-up → driver re-requests the same save (deduped) → done | completed; 1 plan; exactly 1 commit; `saveInvocations` 1; conversation consumed |
| 11 | `duplicate-save-request` | allow | search → save → same save again (new call id) → done | completed; 1 commit; `saveInvocations` 1; `maxToolCalls` 2 (a deduped request never reaches `recordToolCall`) |

Scenarios 10 and 11 rely on `deduplicateWrites = true` (default) plus `operationKey`. Scenario 9
is the demonstration that the ledger proves a write the runtime lost; scenario 10 is the different
boundary where the runtime itself still holds the truth. `BudgetUsage.toolCalls` counts only
dispatched actions (`recordToolCall` runs after validation and dedupe, immediately before the
`Started` persist), so rejected and deduped requests do not count; `saveInvocations` comes from the
`CountingTool` decorator, the only source that separates execution from dedupe reuse.

## 7. Tests

`shared-domain` commonTest:

- `RecipeCatalogueTest`: invariants above.
- `DinnerServiceTest`: search filters and ordering; `validateSave` cases; conflict and create semantics.
- `InMemoryPlanRepositoryTest`: revision CAS; ledger appended exactly when commit succeeds; concurrent commits at the same base revision yield one success.
- `DinnerToolContractTest`: per tool, the four groups of section 3 (both-layer-valid compatibility, structural decoding failures, schema constraints, domain validation); `operationKey` stability across argument reorderings.
- `DinnerToolsRuntimeTest`: the four tools through a real `Session` with `ScriptedModelAdapter`: success path; unknown recipe → `INVALID_ARGUMENTS` with zero `save_plan` executions; `revision_conflict` from `execute`; CONFIRM pause and approve; DENY hides the tool; duplicate save deduped with one ledger entry.

`shared-domain` jvmTest:

- `FilePlanRepositoryTest`: create, update, conflict; a fresh instance over the same directory (after `close()`) sees plans and ledger; temp file never left behind after a successful commit; concurrent in-process commits serialise; a second `open` on a directory whose lock is held throws `RepositoryLockedException`; after `close()` a new `open` succeeds.
- `FilePlanRepositoryProcessTest`: spawns a child JVM (`ProcessBuilder` with `java.home` and the test runtime classpath) running `FilePlanRepositoryChildMain`, which commits one plan into a temp directory and exits 0; the parent then opens the directory with a new `FilePlanRepository` and asserts the plan and the single ledger entry. A second case holds the lock in the parent and asserts the child exits non-zero with `RepositoryLockedException` on stderr (cross-process one-writer proof). Named in docs as "application restart on JVM"; it does not claim mobile process death or power-loss durability.

`evaluation` test:

- `ScenarioFormatTest`: sample decodes; unknown key fails; missing `outcome` fails.
- `PredicateTest`: each predicate against hand-built state.
- `ScenarioSuiteTest`: every file in `evaluation/scenarios` runs with `ScriptedDrivers` and passes; a scenario without a driver is reported as a test failure with the `SKIPPED` reason.
- `WrongPlanFailsTest` (exit evidence): the `wrong-plan` lying driver for scenario 1 saves one non-vegetarian recipe for four and answers "Done, I saved three vegetarian dinners for two." The result is `Completed`; the report is `FAILED` with `recipeCount`, `servings`, and `tags` failing and `outcome` passing.
- `ClaimedSuccessWithoutSaveFailsTest` (negative control): the `no-save` lying driver never calls `save_plan` and claims success; the result is `Completed`; the report is `FAILED` with `planCount` and `committedSaveOperations` failing.
- `LostResultPersistLedgerTest`: scenario 9 with `policy.recovery = abort` ends `failed(recovery_aborted)` while the ledger still shows one commit, proving the ledger is independent of runtime records.
- `DriverViolationForcesFailureTest`: a scenario whose `expected.outcome` is `failed`, run with a driver that violates its own expectation (so the run really does end `Failed(model_error)`), is reported `FAILED` with the violation listed; the `outcome` predicate alone would have passed.
- `AggregatedUsageTest`: scenario 6 (two `send`s, two run ids) reports a total equal to the sum of the two runs; scenario 2 (`send` → `AwaitingConfirmation` → `resume` → `Completed`, one run id; the paused snapshot has `toolCalls = 1` after `search_recipes`, the completed one has 2 after `save_plan`) reports `toolCalls = 2`, not the summed 3, and scenario 9 (`send` → reopen → `recover`) likewise counts its single run once. `maxToolCalls` grades against the total.

CI: add `./gradlew :evaluation:test` after the JVM tests step. `ktfmtCheck` covers the new
modules automatically through the root plugin application (verify).

## 8. Documentation and process

- ADR 0005 "Reference application and scenario runner": application-owned operation identity, ledger inside the repository, scenario format and predicate table, grading rules (never from model text; skip is not pass), persistence labels (in-memory; JVM file; "application restart on JVM"; process death is M3).
- Rulings: R-47 drivers in Kotlin with violations forcing `FAILED`, R-48 JVM file repository (atomic plan+ledger document, one writer per directory via OS file lock, fsync of the temp file only, child-process test; no power-loss claim), R-49 target split, R-50 transcript bounding in its own PR after M2 and before M2.1 (R-20 updated to point here), R-51 two store-fault kinds with the runner's single reopen step. Further rulings as taken.
- ADR 0002 "Deferred" bullet and roadmap: transcript bounding moves to a named follow-up PR between M2 and M2.1.
- Roadmap: M2 row → done pending merge; add the CLI command and test task names (strategy: never publish placeholder commands).
- README: status line to "milestone 2", module list gains `examples/shared-domain` and `evaluation`, short "Reference application" section with the CLI command.
- Branch `m2-reference-app`, conventional commits, no attribution trailers, no PR replies. Full matrix plus `ktfmtCheck` and `:evaluation:test` green after every task.

## Out of scope

Real model adapters (M2.1), Swift spike (M2.1), durable `SessionStore` (M3), Android/iOS example
apps (M3), transcript bounding (own PR), fault kinds beyond `lose_result_persist` and `lose_persistence_ack`, generated
operation sequences (M4), any UI.
