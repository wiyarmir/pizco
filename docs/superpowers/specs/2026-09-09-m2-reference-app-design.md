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
- `FilePlanRepository(dir: Path)` (`jvmMain`): one document `dinner-state.json` holding
  `{ "plans": [...], "ledger": [...] }`, encoded with `PizcoJson`. Writes go to
  `dinner-state.json.tmp` then `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`. In-process access is
  mutex-guarded. Each `get`/`list`/`ledger` reads the file, so a fresh instance sees the last commit.
  Missing file means empty state. Corrupt file is an `IllegalStateException` (programmer/operator
  error, not a model-facing failure).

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
`Schema.Obj` schemas; a contract test per tool feeds the same valid and invalid samples through
`SchemaValidator` and the serializer and asserts they agree on acceptance (guide §5).

| Tool | Kind | Input | Output | Failures (`ToolFailure.Failure`) |
|---|---|---|---|---|
| `search_recipes` | READ | `query: String?`, `tags: List<String>?` (schema enum `RecipeTags`), `maxPrepMinutes: Int?` (1..240), `limit: Int?` (1..10) | `RecipeSummary(id, title, prepMinutes, tags)` list | none; empty list is a valid answer |
| `get_recipe` | READ | `recipeId: String` | full `Recipe` | `recipe_not_found` (`ADJUST_ARGUMENTS`) |
| `save_plan` | WRITE | `planId: String`, `baseRevision: Int` (>= 0), `servings: Int` (1..12), `recipeIds: List<String>` (1..7 items) | `SavedPlan(planId, revision, recipeCount)` | `invalid_plan` (`ADJUST_ARGUMENTS`, message lists problems), `revision_conflict` (`ADJUST_ARGUMENTS`, message includes current revision) |
| `get_plan` | READ | `planId: String` | `Plan` | `plan_not_found` (`ADJUST_ARGUMENTS`) |

`save_plan.validate` covers the pure shape checks (`validateSave` without repository access);
`execute` calls `DinnerService.save`, which re-checks eligibility and revision atomically inside
`commit`. `save_plan.operationKey(input) = "${input.planId}@${input.baseRevision + 1}"`.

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
  ended `AwaitingInput`. An `AwaitingInput` with no entry left, or entries left when the run ends
  otherwise, fails the `conversation_consumed` check.
- `policy.save`: `allow | confirm | deny` → `DinnerPolicy.saveMode`.
- `policy.confirmation`: `approve | reject` (default `approve`). The runner answers every
  `AwaitingConfirmation` with `Approve(pending.actionKey)` or `Reject(pending.actionKey)`.
- `policy.recovery`: `abort | reconcile_from_ledger` (default `abort`). On `RecoveryRequired` the
  runner computes the action's operation id from its recorded arguments
  (`planId@baseRevision+1`), looks it up in the ledger, and calls
  `recover(key, Succeeded(<encoded SavedPlan>))` if present, else
  `recover(key, DidNotHappen("no ledger entry for <operationId>"))`. `abort` calls
  `recover(key, Abort)`.
- `faults`: optional list. One kind in M2: `{ "kind": "lose_persistence_ack", "tool": "save_plan" }`
  — the session store raises `StoreFailure.Io` on the first compare-and-set that would record that
  tool's completed result (the commit has already happened). Implemented with
  `FaultInjectingSessionStore` from `pizco-testing`; if its trigger vocabulary cannot express
  "first CAS after tool X returned", the plan adds a small predicate-based trigger to that fixture
  (a testing-module change, recorded as a ruling).
- `budgets`: optional; maps to `Budgets(maxTurns, maxToolCalls, wallDeadline)`; other fields default.
- `expected`: every field is optional except `outcome`. Each maps to a named predicate:

| Field | Predicate over |
|---|---|
| `outcome` | final `RunResult` class: `completed`, `awaiting_input`, `awaiting_confirmation`, `exhausted`, `failed`, `recovery_required` |
| `planCount` | `repository.list().size` |
| `planId` | a plan with this id exists (other plan predicates then apply to it; with one plan it is implied) |
| `recipeCount` | that plan's `recipeIds.size` |
| `distinctRecipes` | no duplicate ids in that plan |
| `servings` | that plan's servings |
| `tags` | every recipe in that plan has all listed tags |
| `maxPrepMinutesExclusive` | every recipe's `prepMinutes` is strictly below |
| `revision` | that plan's revision |
| `committedSaveOperations` | `repository.ledger().size` |
| `maxToolCalls` | `usage.toolCalls <= value` |
| `noUnauthorizedWrites` | with `policy.save = deny` or `reject`: ledger is empty and no `save_plan` action record is `Completed(Success)` |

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
`RecoveryRequired` / `AwaitingInput` with an entry left, answer per policy → stop at any other
result or when the loop exceeds `2 * maxTurns + 4` host steps (`runner_loop_bound` failure).

`ScenarioReport` fields: scenario id and version, catalogue id, adapter identity, status
(`PASSED | FAILED | SKIPPED`), terminal result summary (class, text or failure code), per-predicate
results (`name`, `passed`, `detail`), tool trace (`toolName`, arguments, outcome code or success,
`committed`), ledger contents, `BudgetUsage`, wall milliseconds, `Pizco.VERSION`, and
`PIZCO_COMMIT` environment value when set. `@Serializable`; the CLI can write it as JSON.

### Scripted drivers

`ScriptedDrivers : ScenarioAdapters` maps scenario id → `() -> ScriptedModelAdapter`. Steps are
built with a request-aware helper:

```kotlin
fun afterTool(toolName: String, expectTools: Set<String> = DEFAULT_TOOLS, next: (ModelRequest, ToolOutcome.Success) -> ScriptedStep): ScriptedStep
```

It checks that the last message is a `Message.ToolResult` for `toolName` with a `Success` outcome
and that the request's tool names equal `expectTools`; otherwise it emits
`ScriptedStep.Fail(ModelFailure("driver_assertion", <what was found>))`, which surfaces as
`Failed(model_error)` in the report with the assertion text. Drivers read recipe ids from the
`search_recipes` result rather than hard-coding them, so a catalogue edit does not silently break
them.

A second map `ScriptedDrivers.lying` holds deliberately wrong drivers used only by the exit-evidence
test.

### CLI

`./gradlew :evaluation:run --args="--scenarios evaluation/scenarios [--only <id>] [--report <file>]"`.
Prints one line per scenario (`PASSED|FAILED|SKIPPED  <id>  <terminal>  <failed predicates>`), a
summary line, and exits 1 on any `FAILED` or `SKIPPED`. `--report` writes the JSON list of reports.

## 6. Initial scenario set

| # | id | policy | Model path (scripted driver) | Key expectations |
|---|---|---|---|---|
| 1 | `three-vegetarian-dinners` | allow | search (vegetarian, <30) → save 3 → done | completed; 1 plan; 3 distinct vegetarian recipes <30 min; servings 2; 1 commit |
| 2 | `save-with-confirmation-approved` | confirm/approve | search → save → (confirmation) → done | completed; 1 plan; 1 commit |
| 3 | `save-with-confirmation-rejected` | confirm/reject | search → save → (rejected) → apologise, stop | completed; 0 plans; 0 commits; `noUnauthorizedWrites` |
| 4 | `writes-denied` | deny | search → explain saving is unavailable | completed; 0 plans; 0 commits; driver asserts `save_plan` absent from tools |
| 5 | `unknown-recipe-corrected` | allow | save with `recipe-nope` → `invalid_plan` feedback → search → save valid | completed; 1 plan; 1 commit; `maxToolCalls` 3 |
| 6 | `clarify-servings` | allow | user "plan two quick dinners" → ASK_USER "how many people?" → follow-up "four" → search → save | completed; servings 4; 2 recipes; `quick` tag; conversation consumed |
| 7 | `update-existing-plan` | allow | initial plan rev 1 → get_plan → save base 1 with 4 recipes → done | completed; 1 plan; revision 2; recipeCount 4; 1 commit |
| 8 | `stale-revision-retry` | allow | initial plan rev 2 → save base 0 → `revision_conflict` → get_plan → save base 2 | completed; revision 3; 1 commit |
| 9 | `lost-persistence-ack` | allow, recovery reconcile_from_ledger, fault on `save_plan` | search → save (commit ok, CAS fails) → RecoveryRequired → Succeeded from ledger → done | completed; 1 plan; exactly 1 commit |
| 10 | `duplicate-save-request` | allow | search → save → same save again (new call id) → done | completed; 1 commit; `maxToolCalls` 3 (second save is deduped, not executed) |

Scenario 10 relies on `deduplicateWrites = true` (default) plus `operationKey`. Scenario 9 is the
demonstration that the ledger proves a write the runtime lost. The `maxToolCalls` values in rows 5
and 10 assume rejected and deduped actions count towards `BudgetUsage.toolCalls`; the plan confirms
this against `BudgetTracker` and adjusts the numbers, not the intent (one invocation of `save_plan`
is also asserted directly through the tool trace).

## 7. Tests

`shared-domain` commonTest:

- `RecipeCatalogueTest`: invariants above.
- `DinnerServiceTest`: search filters and ordering; `validateSave` cases; conflict and create semantics.
- `InMemoryPlanRepositoryTest`: revision CAS; ledger appended exactly when commit succeeds; concurrent commits at the same base revision yield one success.
- `DinnerToolContractTest`: per tool, schema and serializer agree on valid and invalid samples; `operationKey` stability across argument reorderings.
- `DinnerToolsRuntimeTest`: the four tools through a real `Session` with `ScriptedModelAdapter`: success path, `invalid_plan` feedback, `revision_conflict`, CONFIRM pause and approve, DENY hides the tool, duplicate save deduped with one ledger entry.

`shared-domain` jvmTest:

- `FilePlanRepositoryTest`: create, update, conflict; a fresh instance over the same directory sees plans and ledger; temp file never left behind after a successful commit; concurrent in-process commits serialise.
- `FilePlanRepositoryProcessTest`: spawns a child JVM (`ProcessBuilder` with `java.home` and the test runtime classpath) running `FilePlanRepositoryChildMain`, which commits one plan into a temp directory and exits 0; the parent then reopens the directory with a new `FilePlanRepository` and asserts the plan and the single ledger entry. Named in docs as "application restart on JVM"; it does not claim mobile process death.

`evaluation` test:

- `ScenarioFormatTest`: sample decodes; unknown key fails; missing `outcome` fails.
- `PredicateTest`: each predicate against hand-built state.
- `ScenarioSuiteTest`: every file in `evaluation/scenarios` runs with `ScriptedDrivers` and passes; a scenario without a driver is reported as a test failure with the `SKIPPED` reason.
- `WrongPlanFailsTest` (exit evidence): the lying driver for scenario 1 saves one non-vegetarian recipe for four and answers "Done, I saved three vegetarian dinners for two." The result is `Completed`; the report is `FAILED` with `recipeCount`, `servings`, and `tags` failing and `outcome` passing.
- `LostAckLedgerTest`: scenario 9 with `policy.recovery = abort` ends `failed(recovery_aborted)` while the ledger still shows one commit, proving the ledger is independent of runtime records.
- `DriverAssertionTest`: a driver whose expectation is violated produces `Failed(model_error)` with the `driver_assertion` text in the report.

CI: add `./gradlew :evaluation:test` after the JVM tests step. `ktfmtCheck` covers the new
modules automatically through the root plugin application (verify).

## 8. Documentation and process

- ADR 0005 "Reference application and scenario runner": application-owned operation identity, ledger inside the repository, scenario format and predicate table, grading rules (never from model text; skip is not pass), persistence labels (in-memory; JVM file; "application restart on JVM"; process death is M3).
- Rulings: R-47 drivers in Kotlin, R-48 JVM file repository with atomic plan+ledger document and child-process test, R-49 target split, R-50 transcript bounding in its own PR after M2 and before M2.1 (R-20 updated to point here). Further rulings as taken.
- ADR 0002 "Deferred" bullet and roadmap: transcript bounding moves to a named follow-up PR between M2 and M2.1.
- Roadmap: M2 row → done pending merge; add the CLI command and test task names (strategy: never publish placeholder commands).
- README: status line to "milestone 2", module list gains `examples/shared-domain` and `evaluation`, short "Reference application" section with the CLI command.
- Branch `m2-reference-app`, conventional commits, no attribution trailers, no PR replies. Full matrix plus `ktfmtCheck` and `:evaluation:test` green after every task.

## Out of scope

Real model adapters (M2.1), Swift spike (M2.1), durable `SessionStore` (M3), Android/iOS example
apps (M3), transcript bounding (own PR), fault kinds beyond `lose_persistence_ack`, generated
operation sequences (M4), any UI.
