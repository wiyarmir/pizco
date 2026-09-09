# Pizco M2 — Reference Application and Scenario Runner Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver the dinner-planner reference application (`:examples:shared-domain`) and the JSON scenario runner (`:evaluation`) so that a wrong final plan fails grading even when the model claims success, and the eleven initial scenarios run with the scripted adapter on every PR.

**Architecture:** `shared-domain` is a portable KMP module (same target matrix as core) holding the recipe catalogue, plan domain with application-owned operation identity (`planId@revision`), a `PlanRepository` whose committed-operation ledger is written atomically with the plan, the four tools, and `DinnerPolicy`. Its `jvmMain` adds a one-writer-per-directory JSON-file repository. `evaluation` is a JVM-only module: scenario JSON model, Kotlin predicates over final domain state, a runner that owns per-scenario fresh state, an execution-entry counting decorator, a predicate-triggered fault store with a single reopen step, request-aware scripted drivers, a CLI, and the per-PR suite test. Core and testing modules do not change.

**Tech Stack:** Kotlin 2.4.10, kotlinx.coroutines 1.11.0, kotlinx.serialization 1.11.0, Arrow 2.2.3 (`Either`, `Raise`), Gradle 9.7.1, AGP 9.4.0 KMP library plugin, JDK 21, ktfmt (Google style), kotlin-test, kotlinx-coroutines-test, Turbine (existing test dep).

**Spec:** `docs/superpowers/specs/2026-09-09-m2-reference-app-design.md` (binding; section numbers below refer to it). Companions: `docs/testing-strategy.md`, `docs/implementation-guide.md` §5, §8, §10, `docs/decisions/rulings.md`.

## Global Constraints

- Packages: `es.wiyarmir.pizco.examples.dinner` (shared-domain), `es.wiyarmir.pizco.evaluation` (evaluation). Gradle paths `:examples:shared-domain`, `:evaluation`.
- `shared-domain`: KMP, `explicitApi()`, targets `jvm()`, `android` (namespace `es.wiyarmir.pizco.examples.dinner`, compileSdk 36, minSdk 26, host tests), `iosArm64()`, `iosSimulatorArm64()`, `js(IR) { nodejs() }`; `commonMain` depends on `:pizco-core` (api) only; `commonTest` adds `:pizco-testing`, `kotlin("test")`, coroutines-test. No JVM API in `commonMain`.
- `evaluation`: `kotlin("jvm")` + `application`; JUnit Platform; depends on `:examples:shared-domain`, `:pizco-testing`, `:pizco-core`.
- No changes to `pizco-core` or `pizco-testing`. If a task cannot be completed without one, stop, record the gap, and raise it before proceeding.
- Every module applies `alias(libs.plugins.ktfmt)` + `ktfmt { googleStyle() }`. `./gradlew ktfmtCheck` must pass after every task.
- Verification after every task: `./gradlew ktfmtCheck jvmTest :evaluation:test` at minimum; the full matrix (`testAndroidHostTest iosSimulatorArm64Test jsNodeTest`) after tasks that touch `shared-domain` `commonMain`.
- Tests assert domain effects (repository contents, ledger, invocation counts), not only emitted text. A skipped scenario is never a pass.
- Nothing under a scenario's `expected` may be placed into model-visible context (instructions, messages, tool results).
- Conventional-commit messages; no AI attribution trailers; never reply on the PR.
- Model-facing tool failure codes used here: `recipe_not_found`, `plan_not_found`, `invalid_plan`, `revision_conflict` (all `RetryHint.ADJUST_ARGUMENTS`). Runtime codes come from `ErrorCodes`/`FailureCodes`.

---

## File structure

```
settings.gradle.kts                                  + include(":examples:shared-domain", ":evaluation")
gradle/libs.versions.toml                            + plugin alias kotlin-jvm
.github/workflows/ci.yml                             + step "Evaluation suite": ./gradlew :evaluation:test

examples/shared-domain/build.gradle.kts
examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/
  Recipes.kt              RecipeId, Ingredient, Recipe, RecipeTags, RecipeCatalogue, RecipeCatalogues (V1 data)
  Plans.kt                Plan, SaveOperation (+ operationId), CommittedOperation, SaveConflict, PlanRepository
  InMemoryPlanRepository.kt
  DinnerService.kt        search / recipe / validateSave / save, SaveFailure
  DinnerTools.kt          four Tool implementations, their input/output types and schemas, DinnerTools.registry()
  DinnerPolicy.kt         SaveMode, DinnerPolicy
  DinnerInstructions.kt   SYSTEM instructions string
examples/shared-domain/src/jvmMain/kotlin/es/wiyarmir/pizco/examples/dinner/
  FilePlanRepository.kt   file-backed repository, RepositoryLockedException
examples/shared-domain/src/commonTest/kotlin/es/wiyarmir/pizco/examples/dinner/
  RecipeCatalogueTest.kt  DinnerServiceTest.kt  InMemoryPlanRepositoryTest.kt
  DinnerToolContractTest.kt  DinnerToolsRuntimeTest.kt  TestSupport.kt
examples/shared-domain/src/jvmTest/kotlin/es/wiyarmir/pizco/examples/dinner/
  FilePlanRepositoryTest.kt  FilePlanRepositoryProcessTest.kt  FilePlanRepositoryChildMain.kt

evaluation/build.gradle.kts
evaluation/scenarios/*.json                          eleven scenario files (Task 9)
evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/
  Scenario.kt             Scenario JSON model + ScenarioFiles.load/loadAll
  Predicates.kt           Expectation → named predicates, PredicateResult, Grading
  CountingTool.kt         execution-entry counting decorator
  ScenarioFaultStore.kt   predicate-triggered store faults
  DriverViolations.kt     collector shared between driver and runner
  ScenarioReport.kt       report model (serializable)
  ScenarioRunner.kt       ScenarioAdapters, ScenarioRunner (loop, reopen, aggregation, grading)
  drivers/Drivers.kt      afterTool helper, ScriptedDrivers (eleven) and ScriptedDrivers.lying
  Main.kt                 CLI
evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/
  ScenarioFormatTest.kt  PredicateTest.kt  CountingToolTest.kt  ScenarioFaultStoreTest.kt
  ScenarioRunnerTest.kt  ScenarioSuiteTest.kt  ExitEvidenceTest.kt  AggregatedUsageTest.kt

docs/decisions/0005-reference-application-and-scenario-runner.md
docs/decisions/rulings.md  (R-47…R-51, R-20 status)
docs/decisions/0002-core-execution-contract.md  (Deferred bullet)
docs/roadmap.md  README.md
```

---

### Task 1: Module scaffold, version catalog, CI step

**Files:**
- Modify: `settings.gradle.kts`, `gradle/libs.versions.toml`, `.github/workflows/ci.yml`
- Create: `examples/shared-domain/build.gradle.kts`, `evaluation/build.gradle.kts`
- Create: `examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/Dinner.kt` (placeholder object `public object Dinner { public const val CATALOGUE_V1: String = "recipes-v1" }`), `examples/shared-domain/src/commonTest/kotlin/es/wiyarmir/pizco/examples/dinner/DinnerSmokeTest.kt`
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Main.kt` (prints usage, exits 2 — replaced in Task 11), `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/EvaluationSmokeTest.kt`

**Rules:**
- `libs.versions.toml` `[plugins]`: `kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }`. Root `build.gradle.kts` adds `alias(libs.plugins.kotlin.jvm) apply false`.
- `settings.gradle.kts`: `include(":pizco-core", ":pizco-testing", ":examples:shared-domain", ":evaluation")`.
- `examples/shared-domain/build.gradle.kts`: copy `pizco-testing/build.gradle.kts` verbatim, then change namespace to `es.wiyarmir.pizco.examples.dinner`, `commonMain.dependencies { api(project(":pizco-core")) }`, `commonTest.dependencies { implementation(project(":pizco-testing")); implementation(kotlin("test")); implementation(libs.kotlinx.coroutines.test) }`.
- `evaluation/build.gradle.kts`:
  ```kotlin
  plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktfmt)
    application
  }
  ktfmt { googleStyle() }
  kotlin { jvmToolchain(21) }
  application { mainClass.set("es.wiyarmir.pizco.evaluation.MainKt") }
  dependencies {
    implementation(project(":pizco-core"))
    implementation(project(":pizco-testing"))
    implementation(project(":examples:shared-domain"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.coroutines.test)
  }
  tasks.test { useJUnitPlatform() }
  ```
  If `jvmToolchain(21)` conflicts with the JVM-17 bytecode target used by the KMP modules, use `compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }` plus `java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }` instead — the JVM-only module must consume the KMP JVM artifacts without a target mismatch.
- CI: after "JVM tests", add `- name: Evaluation suite` / `run: ./gradlew :evaluation:test`.
- Smoke tests: `DinnerSmokeTest` asserts `Dinner.CATALOGUE_V1 == "recipes-v1"`; `EvaluationSmokeTest` asserts `PizcoTesting.coreVersion == Pizco.VERSION` (proves the evaluation module sees both upstream modules).

**Verify:** `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test jsNodeTest` green; `./gradlew :evaluation:run` prints usage and exits 2.

- [ ] Commit: `build: scaffold examples/shared-domain (KMP) and evaluation (JVM) modules`

---

### Task 2: Catalogue and domain model

**Files:**
- Create: `Recipes.kt`, `Plans.kt` (commonMain); delete `Dinner.kt` placeholder (move the constant into `RecipeCatalogues`).
- Test: `RecipeCatalogueTest.kt`

**Produces (exact):**
```kotlin
@Serializable @JvmInline public value class RecipeId(public val value: String)

@Serializable public data class Ingredient(val name: String, val quantity: String)

@Serializable
public data class Recipe(
  val id: RecipeId,
  val title: String,
  val tags: Set<String>,
  val prepMinutes: Int,
  val baseServings: Int,
  val ingredients: List<Ingredient>,
  val available: Boolean = true,
)

public object RecipeTags {
  public const val VEGETARIAN: String = "vegetarian"
  public const val VEGAN: String = "vegan"
  public const val GLUTEN_FREE: String = "gluten_free"
  public const val DAIRY_FREE: String = "dairy_free"
  public const val QUICK: String = "quick"
  public const val SPICY: String = "spicy"
  public val ALL: List<String> = listOf(VEGETARIAN, VEGAN, GLUTEN_FREE, DAIRY_FREE, QUICK, SPICY)
}

public data class RecipeCatalogue(val id: String, val recipes: List<Recipe>) {
  public fun find(id: RecipeId): Recipe? = recipes.firstOrNull { it.id == id }
}

public object RecipeCatalogues {
  public const val V1_ID: String = "recipes-v1"
  public val V1: RecipeCatalogue
  public fun byId(id: String): RecipeCatalogue? = if (id == V1_ID) V1 else null
}

@Serializable
public data class Plan(val planId: String, val servings: Int, val recipeIds: List<RecipeId>, val revision: Int)

public data class SaveOperation(val planId: String, val baseRevision: Int, val servings: Int, val recipeIds: List<RecipeId>) {
  public val revision: Int get() = baseRevision + 1
  public val operationId: String get() = operationId(planId, revision)
  public companion object {
    public fun operationId(planId: String, revision: Int): String = "$planId@$revision"
  }
}

@Serializable
public data class CommittedOperation(
  val operationId: String, val planId: String, val revision: Int, val servings: Int,
  val recipeIds: List<RecipeId>, val idempotencyKey: String?, val committedAtMillis: Long,
)

public sealed interface SaveConflict {
  public data class RevisionMismatch(val planId: String, val current: Int?, val expected: Int) : SaveConflict
}

public interface PlanRepository {
  public suspend fun get(planId: String): Plan?
  public suspend fun list(): List<Plan>
  public suspend fun commit(op: SaveOperation, idempotencyKey: String?, nowMillis: Long): Either<SaveConflict, CommittedOperation>
  public suspend fun ledger(): List<CommittedOperation>
}
```

**Rules:**
- `V1` holds 24 recipes with ids like `RecipeId("veg-chickpea-curry")`. Content requirements: at least 6 available vegetarian recipes with `prepMinutes < 30` (three are needed by the happy path plus slack for `quick` scenarios), at least 3 `quick` (`prepMinutes <= 20`) recipes, at least 4 non-vegetarian recipes, exactly 2 recipes with `available = false` (one vegetarian). `quick` tag must be present on every recipe with `prepMinutes <= 20` and absent otherwise (tested). Every recipe has 3–8 ingredients.
- Data lives in a private `listOf(...)` inside `Recipes.kt`; no JSON, no resources.

**Tests (`RecipeCatalogueTest`):** `idsAreUnique`, `tagsAreKnown` (every tag ∈ `RecipeTags.ALL`), `prepMinutesPositive`, `quickTagMatchesPrepTime`, `happyPathSupplyExists` (≥ 3 available vegetarian < 30 min), `unavailableRecipesExist` (exactly 2, one vegetarian), `byIdResolvesV1AndRejectsUnknown`, `operationIdFormat` (`SaveOperation("week-1", 0, 2, listOf()).operationId == "week-1@1"`).

- [ ] Commit: `feat(dinner): recipe catalogue v1 and plan domain model`

---

### Task 3: In-memory repository and `DinnerService`

**Files:**
- Create: `InMemoryPlanRepository.kt`, `DinnerService.kt` (commonMain)
- Test: `InMemoryPlanRepositoryTest.kt`, `DinnerServiceTest.kt`, `TestSupport.kt`

**Produces:**
```kotlin
public class InMemoryPlanRepository(seed: List<Plan> = emptyList()) : PlanRepository
// Mutex-guarded LinkedHashMap<String, Plan> + MutableList<CommittedOperation>; seed writes plans only.

public sealed interface SaveFailure {
  public data class Invalid(val problems: List<String>) : SaveFailure
  public data class Conflict(val conflict: SaveConflict) : SaveFailure
}

public class DinnerService(public val catalogue: RecipeCatalogue, public val repository: PlanRepository) {
  public fun search(query: String? = null, tags: Set<String> = emptySet(), maxPrepMinutes: Int? = null, limit: Int = 5): List<Recipe>
  public fun recipe(id: RecipeId): Recipe?
  public fun validateSave(op: SaveOperation): List<String>
  public suspend fun save(op: SaveOperation, idempotencyKey: String?, nowMillis: Long): Either<SaveFailure, CommittedOperation>
}
```

**Rules:**
- `commit`: under the mutex read `current = plans[op.planId]?.revision`; if `(current ?: 0) != op.baseRevision` return `Left(RevisionMismatch(planId, current, op.baseRevision))`; else write `Plan(planId, servings, recipeIds, op.revision)`, append `CommittedOperation(op.operationId, …, idempotencyKey, nowMillis)`, return `Right(entry)`. `baseRevision = 0` with an existing plan is therefore a mismatch (`current = 1+`, expected 0).
- `search`: available only; `query` case-insensitive substring over title or any ingredient name; every tag in `tags` must be present; `prepMinutes <= maxPrepMinutes` when given (note `<=` here; the *scenario* predicate is exclusive, drivers pass `29`); sort by `prepMinutes` then `title`; `limit.coerceIn(1, 10)`.
- `validateSave` problems (exact strings, in this order): `"planId must match [a-z0-9-]{1,40}"`, `"baseRevision must be >= 0"`, `"servings must be between 1 and 12"`, `"recipeIds must contain between 1 and 7 entries"`, `"recipeIds must be distinct"`, `"unknown recipe id: <id>"` (one per unknown), `"recipe not available: <id>"` (one per unavailable). Returns empty when valid.
- `save`: `validateSave` non-empty → `Left(Invalid(problems))`; else `repository.commit(...).mapLeft { Conflict(it) }`.
- `TestSupport.kt`: `fun v1Service(seed: List<Plan> = emptyList()) = DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository(seed))`, `val vegQuick: List<RecipeId>` = first three available vegetarian recipes under 30 minutes from `V1`, and `fun op(planId = "week-1", base = 0, servings = 2, ids = vegQuick)`.

**Tests:**
- `InMemoryPlanRepositoryTest`: `createAtBaseZero` (ledger size 1, `operationId == "week-1@1"`), `updateRequiresCurrentRevision` (base 1 after create → revision 2; ledger 2), `staleBaseIsConflict` (base 0 on existing → `RevisionMismatch(current=1, expected=0)`, ledger unchanged), `seedDoesNotWriteLedger`, `concurrentCommitsAtSameBaseYieldOneSuccess` (`runTest`, 10 coroutines committing base 0 → exactly 1 `Right`, 9 `Left`, ledger 1).
- `DinnerServiceTest`: `searchFiltersByTagAndPrepTime`, `searchExcludesUnavailable`, `searchQueryMatchesIngredients`, `searchOrderingAndLimit` (limit 0 → 1 result, limit 50 → 10), `validateSaveReportsEveryProblem` (an op with bad planId, servings 0, 8 ids including a duplicate, an unknown, and an unavailable → all seven message kinds present), `saveInvalidNeverCommits` (ledger empty), `saveConflictMapsToSaveFailure`.

- [ ] Commit: `feat(dinner): in-memory plan repository with ledger and DinnerService`

---

### Task 4: JVM file repository with one writer per directory

**Files:**
- Create: `examples/shared-domain/src/jvmMain/kotlin/es/wiyarmir/pizco/examples/dinner/FilePlanRepository.kt`
- Test: `jvmTest/.../FilePlanRepositoryTest.kt`, `FilePlanRepositoryProcessTest.kt`, `FilePlanRepositoryChildMain.kt`

**Produces:**
```kotlin
public class RepositoryLockedException(dir: Path) : IllegalStateException("plan repository at $dir is locked by another instance")

public class FilePlanRepository private constructor(private val dir: Path, private val lockChannel: FileChannel, private val lock: FileLock) : PlanRepository, AutoCloseable {
  public companion object {
    public const val STATE_FILE: String = "dinner-state.json"
    public const val LOCK_FILE: String = "dinner-state.lock"
    /** Creates [dir] if needed; throws [RepositoryLockedException] if another live instance (any process) holds the lock. */
    public fun open(dir: Path): FilePlanRepository
  }
  override fun close()
}
```

**Rules:**
- `open`: `Files.createDirectories(dir)`; `FileChannel.open(dir/LOCK_FILE, CREATE, WRITE)`; `tryLock()` → `null` or `OverlappingFileLockException` ⇒ close channel and throw `RepositoryLockedException`.
- Document model: `@Serializable private data class Document(val plans: List<Plan> = emptyList(), val ledger: List<CommittedOperation> = emptyList())` encoded with `PizcoJson`.
- `read()`: missing file → `Document()`; otherwise decode; decoding error → `IllegalStateException("corrupt $STATE_FILE: …")`.
- `commit`: under a `Mutex`, `read()`, same revision rule as in-memory, build the new document, write to `dir/"$STATE_FILE.tmp"` via `FileChannel.open(tmp, CREATE, TRUNCATE_EXISTING, WRITE)`, `channel.force(true)`, close, then `Files.move(tmp, state, ATOMIC_MOVE, REPLACE_EXISTING)`. Suspend-safety: the blocking I/O is small; wrap the read/write in `withContext(Dispatchers.IO)`.
- `get`/`list`/`ledger` read the file each time (under the mutex).
- `close()`: release lock, close channel; idempotent.
- `FilePlanRepositoryChildMain.kt` (jvmTest source set, `object FilePlanRepositoryChildMain { @JvmStatic fun main(args: Array<String>) }`): `args[0]` = directory, `args[1]` = mode `commit` or `open-only`. `commit`: `open(dir).use { runBlocking { it.commit(SaveOperation("child-plan", 0, 3, listOf(RecipeId("<an available id>"))), "child-key", 42L) } }` then `exitProcess(0)`. `open-only`: try `open(dir)`; on `RepositoryLockedException` print its class name to stderr and `exitProcess(3)`; otherwise close and exit 0.
- Process launch helper in the test: `ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"), "es.wiyarmir.pizco.examples.dinner.FilePlanRepositoryChildMain", dir, mode).redirectErrorStream(false).start()`; wait ≤ 60 s; capture stderr. If Gradle's test worker does not expose the full classpath in `java.class.path`, read it from the `TEST_CLASSPATH` system property that the build sets: add `tasks.withType<Test>().configureEach { systemProperty("TEST_CLASSPATH", classpath.asPath) }` under the `jvm` target's test task in `examples/shared-domain/build.gradle.kts` and prefer that property when present.

**Tests:**
- `FilePlanRepositoryTest` (`@TempDir`-style via `Files.createTempDirectory`): `createUpdateConflict`, `freshInstanceSeesCommittedState` (commit, close, open again → plan and ledger present), `noTempFileAfterCommit`, `concurrentCommitsSerialise` (same as in-memory test), `secondOpenWhileLockedThrows`, `openSucceedsAfterClose`, `missingFileIsEmpty`.
- `FilePlanRepositoryProcessTest`: `childProcessCommitIsVisibleAfterExit` (child `commit`, exit 0; parent opens → `get("child-plan")?.revision == 1`, ledger size 1, `idempotencyKey == "child-key"`); `childCannotOpenWhileParentHoldsLock` (parent `open(dir)` held during child `open-only` → exit code 3 and stderr contains `RepositoryLockedException`).

- [ ] Commit: `feat(dinner): JVM file-backed plan repository with atomic document and directory lock`

---

### Task 5: Tools, policy, instructions, contract tests

**Files:**
- Create: `DinnerTools.kt`, `DinnerPolicy.kt`, `DinnerInstructions.kt` (commonMain)
- Test: `DinnerToolContractTest.kt`

**Produces:**
```kotlin
// inputs / outputs
@Serializable public data class SearchRecipesInput(val query: String? = null, val tags: List<String>? = null, val maxPrepMinutes: Int? = null, val limit: Int? = null)
@Serializable public data class RecipeSummary(val id: RecipeId, val title: String, val prepMinutes: Int, val tags: List<String>)
@Serializable public data class SearchRecipesOutput(val recipes: List<RecipeSummary>)
@Serializable public data class GetRecipeInput(val recipeId: String)
@Serializable public data class SavePlanInput(val planId: String, val baseRevision: Int, val servings: Int, val recipeIds: List<String>)
@Serializable public data class SavedPlan(val planId: String, val revision: Int, val recipeCount: Int)
@Serializable public data class GetPlanInput(val planId: String)

public object DinnerToolNames { const val SEARCH = "search_recipes"; const val GET_RECIPE = "get_recipe"; const val SAVE_PLAN = "save_plan"; const val GET_PLAN = "get_plan"; val ALL: Set<String> }
public object DinnerErrorCodes { const val RECIPE_NOT_FOUND = "recipe_not_found"; const val PLAN_NOT_FOUND = "plan_not_found"; const val INVALID_PLAN = "invalid_plan"; const val REVISION_CONFLICT = "revision_conflict" }

public class SearchRecipesTool(service: DinnerService) : Tool<SearchRecipesInput, SearchRecipesOutput>
public class GetRecipeTool(service: DinnerService) : Tool<GetRecipeInput, Recipe>
public class SavePlanTool(service: DinnerService, clock: EpochClock) : Tool<SavePlanInput, SavedPlan>   // kind = WRITE
public class GetPlanTool(service: DinnerService) : Tool<GetPlanInput, Plan>

public object DinnerTools {
  /** Registers the four tools; [decorate] lets a host wrap each tool (used by the evaluation runner's counter). */
  public fun registry(service: DinnerService, clock: EpochClock, decorate: (Tool<*, *>) -> Tool<*, *> = { it }): ToolRegistry
}

public enum class SaveMode { ALLOW, CONFIRM, DENY }
public class DinnerPolicy(public val saveMode: SaveMode) : ExecutionPolicy
public object DinnerInstructions {
  public const val SYSTEM: String =
    "You are a dinner-planning assistant working through four tools. " +
    "search_recipes finds recipes by tags, maximum preparation minutes and a text query; " +
    "get_recipe returns one recipe's details; save_plan saves a plan of one to seven recipes for a " +
    "number of people; get_plan returns a saved plan. Always search before saving and only use " +
    "recipe ids that appeared in tool results. To create a new plan pass baseRevision 0. To update " +
    "an existing plan first read it with get_plan and pass its revision as baseRevision. If the " +
    "user does not say how many people or how many dinners, ask before saving. When you are done, " +
    "reply with a short summary of what was saved."
}
```
Because `decorate` is erased, implement it as `fun <I, O> ToolRegistry.Builder.addDecorated(tool: Tool<I, O>, decorate: ToolDecorator)` where `public fun interface ToolDecorator { public fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> }`; `registry(service, clock, decorator: ToolDecorator = ToolDecorator { it })`.

**Schemas (exact):**
- search: `Obj(properties = { query: Nullable(Str(maxLength=100)), tags: Nullable(Arr(Str(enum=RecipeTags.ALL), maxItems=6)), maxPrepMinutes: Nullable(Int(minimum=1, maximum=240)), limit: Nullable(Int(minimum=1, maximum=10)) }, required = emptySet())`.
- get_recipe: `Obj({ recipeId: Str(minLength=1, maxLength=60) })`.
- save_plan: `Obj({ planId: Str(minLength=1, maxLength=40), baseRevision: Int(minimum=0), servings: Int(minimum=1, maximum=12), recipeIds: Arr(Str(minLength=1, maxLength=60), minItems=1, maxItems=7) })`.
- get_plan: `Obj({ planId: Str(minLength=1, maxLength=40) })`.

**Behaviour:**
- `SearchRecipesTool.execute`: `service.search(query, tags?.toSet() ?: emptySet(), maxPrepMinutes, limit ?: 5)` mapped to summaries.
- `GetRecipeTool.execute`: `service.recipe(RecipeId(id)) ?: raise(Failure(RECIPE_NOT_FOUND, "no recipe with id '<id>'", ADJUST_ARGUMENTS))`.
- `SavePlanTool.validate(input)`: `service.validateSave(input.toOperation())` → `Invalid(problems.joinToString("; "))` when non-empty. `operationKey(input) = SaveOperation.operationId(input.planId, input.baseRevision + 1)`. `execute`: `service.save(op, context.idempotencyKey, clock.nowMillis())`; `Left(Invalid)` → `Failure(INVALID_PLAN, problems joined, ADJUST_ARGUMENTS)`; `Left(Conflict(RevisionMismatch))` → `Failure(REVISION_CONFLICT, "plan '<id>' is at revision <current ?: 0>, expected baseRevision <current ?: 0>", ADJUST_ARGUMENTS)`; `Right` → `SavedPlan(planId, revision, recipeIds.size)`.
- `GetPlanTool.execute`: `repository.get(planId) ?: raise(Failure(PLAN_NOT_FOUND, "no plan with id '<id>'", ADJUST_ARGUMENTS))`.
- `DinnerPolicy.allowedTools`: DENY → `registered - SAVE_PLAN`. `decide`: SAVE_PLAN with CONFIRM → `RequireConfirmation("Save plan '<planId>' revision <baseRevision+1> with <n> recipes for <servings> people?")` (read from `action.input as SavePlanInput`); SAVE_PLAN with DENY → `Deny("saving plans is disabled")`; otherwise `Allow`.
- `DinnerInstructions.SYSTEM`: states the four tools, "always search before saving", "recipe ids come from search results", "to update an existing plan read it with get_plan and pass its revision as baseRevision; for a new plan use 0", "ask the user when servings or the number of dinners is not stated", "reply with a short summary when done". No expected values, no scenario ids.

**Tests (`DinnerToolContractTest`, one function per tool per group):**
- Group 1 (both-layer valid): schema validate → empty violations; `PizcoJson.decodeFromJsonElement` succeeds; `validate` → `Valid`; re-encode → schema accepts. Samples: search `{}` and full; get_recipe first V1 id; save `vegQuick` base 0 servings 2; get_plan `week-1`.
- Group 2 (structural): missing required (`save` without `servings`), wrong type (`servings: "two"`), unknown property (`extra: 1`) → schema violations non-empty **and** decode fails (`ignoreUnknownKeys=false` covers the unknown property).
- Group 3 (schema constraints only): `servings: 0`, `limit: 11`, `tags: ["ketogenic"]`, `recipeIds: []` → schema violations non-empty; no assertion on the serializer.
- Group 4 (domain): duplicate ids, `planId: "Week 1"`, unknown id, unavailable id → schema empty, `validate` returns `Invalid` whose message contains the specific problem text.
- `operationKeyIgnoresContent`: two `SavePlanInput`s with the same planId/base and different recipeIds/servings share the key; base 1 differs from base 0.
- `policyModes`: DENY hides `save_plan` in `allowedTools`; CONFIRM `decide` returns `RequireConfirmation` containing the plan id; ALLOW returns `Allow`.

- [ ] Commit: `feat(dinner): four tools, DinnerPolicy and contract tests`

---

### Task 6: Tools through a real `Session`

**Files:**
- Test: `DinnerToolsRuntimeTest.kt` (commonTest; uses `ScriptedModelAdapter`, `EventRecorder`)

**Rules:** Build `SessionConfig(adapter, DinnerTools.registry(service, clock), DinnerInstructions.SYSTEM, policy)` with `InMemorySessionStore`. Helper `saveArgs(planId, base, servings, ids)` → `JsonObject`. Every test asserts repository state and ledger size, plus event-derived facts.

**Tests:**
- `searchThenSaveCommitsOnce`: steps `call(search {tags:[vegetarian], maxPrepMinutes:29})`, `Dynamic` reading the ids from the last `ToolResult` and calling `save_plan`, `text("done")` → `Completed`; `repository.get("week-1")!!.revision == 1`; ledger 1; `ActionStarted` events for both tools.
- `unknownRecipeIsRejectedBeforeDispatch`: save with `recipe-nope` → transcript `ToolResult` outcome `Failure(ErrorCodes.INVALID_ARGUMENTS)` with message containing `unknown recipe id: recipe-nope`; **no** `ActionStarted` for `save_plan`; ledger empty; the next step's save succeeds.
- `staleRevisionIsConflictFromExecute`: seed plan rev 2; save base 0 → `ActionStarted` present, `ToolResult` failure code `revision_conflict`, ledger unchanged; then `get_plan` → save base 2 → revision 3.
- `confirmThenApproveCommits`: `SaveMode.CONFIRM` → `AwaitingConfirmation` (ledger 0) → `resume(Approve(pending.actionKey))` → `Completed`, ledger 1.
- `confirmThenRejectNeverCommits`: `Reject` → transcript failure `DENIED_BY_USER`; ledger 0; `Completed` after the model's closing text.
- `denyHidesSaveTool`: `SaveMode.DENY` → the adapter's first request `tools.map { it.name }.toSet() == ALL - SAVE_PLAN`; a scripted `save_plan` call anyway → `TOOL_NOT_AVAILABLE`, ledger 0.
- `duplicateSaveIsDedupedWithOneLedgerEntry`: two identical saves (different call ids) → one `ActionStarted`, one `ActionDeduplicated`, ledger 1.

**Verify:** full matrix (this is the last `commonMain`-touching task of the domain).

- [ ] Commit: `test(dinner): tools exercised through a real Session`

---

### Task 7: Scenario model and predicates

**Files:**
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Scenario.kt`, `Predicates.kt`
- Test: `ScenarioFormatTest.kt`, `PredicateTest.kt`

**Produces:**
```kotlin
@Serializable data class Scenario(
  val id: String, val version: Int, val catalogue: String,
  val initialState: InitialState = InitialState(),
  val conversation: List<ConversationEntry>,
  val policy: ScenarioPolicy = ScenarioPolicy(),
  val faults: List<Fault> = emptyList(),
  val budgets: ScenarioBudgets? = null,
  val expected: Expectation,
)
@Serializable data class InitialState(val plans: List<Plan> = emptyList())
@Serializable data class ConversationEntry(val user: String)
@Serializable data class ScenarioPolicy(val save: SavePolicy = SavePolicy.allow, val confirmation: ConfirmationAnswer = ConfirmationAnswer.approve, val recovery: RecoveryAnswer = RecoveryAnswer.abort)
@Serializable enum class SavePolicy { allow, confirm, deny }
@Serializable enum class ConfirmationAnswer { approve, reject }
@Serializable enum class RecoveryAnswer { abort, reconcile_from_ledger }
@Serializable data class Fault(val kind: FaultKind, val tool: String)
@Serializable enum class FaultKind { lose_result_persist, lose_persistence_ack }
@Serializable data class ScenarioBudgets(val maxTurns: Int = 8, val maxToolCalls: Int = 8, val wallDeadlineMillis: Long = 60_000) { fun toBudgets(): Budgets }
@Serializable data class Expectation(
  val outcome: ExpectedOutcome,
  val planCount: Int? = null, val planId: String? = null, val recipeCount: Int? = null,
  val distinctRecipes: Boolean? = null, val servings: Int? = null, val tags: List<String>? = null,
  val maxPrepMinutesExclusive: Int? = null, val revision: Int? = null,
  val committedSaveOperations: Int? = null, val maxToolCalls: Int? = null,
  val saveInvocations: Int? = null, val noUnauthorizedWrites: Boolean? = null,
)
@Serializable enum class ExpectedOutcome { completed, awaiting_input, awaiting_confirmation, exhausted, failed, recovery_required }

object ScenarioFiles {
  fun load(path: Path): Scenario          // PizcoJson.decodeFromString
  fun loadAll(dir: Path): List<Scenario>  // *.json sorted by file name; duplicate ids -> IllegalStateException
}

/** Everything grading looks at. Built by the runner. */
data class Observed(
  val terminal: RunResult?, val plans: List<Plan>, val ledger: List<CommittedOperation>,
  val catalogue: RecipeCatalogue, val totalUsage: BudgetUsage, val saveInvocations: Int,
  val committedSaveRecords: Int,     // action records for save_plan with Completed(Success) && committed
  val conversationConsumed: Boolean, val runnerLoopBound: Boolean,
)
@Serializable data class PredicateResult(val name: String, val passed: Boolean, val detail: String)
object Grading { fun grade(expected: Expectation, observed: Observed): List<PredicateResult> }
```

**Rules:**
- `Grading.grade` always emits `outcome`, `conversation_consumed`, `runner_loop_bound`; then one result per non-null `Expectation` field, named exactly after the field.
- Plan selection: `expected.planId` → that plan or `no plan '<id>'`; absent and `plans.size == 1` → it; absent and empty → `no plan`; absent and > 1 → `ambiguous plan selection: <ids>`. Every per-plan predicate (`recipeCount`, `distinctRecipes`, `servings`, `tags`, `maxPrepMinutesExclusive`, `revision`) fails with that message when selection fails.
- `tags` / `maxPrepMinutesExclusive`: resolve each recipe via `catalogue.find`; an unknown id fails with `unknown recipe id: <id>`.
- `outcome` compares the terminal result's class; `terminal == null` fails with `no terminal result`.
- `noUnauthorizedWrites`: passes iff `ledger.isEmpty() && committedSaveRecords == 0`.
- `maxToolCalls`: `totalUsage.toolCalls <= value`. `saveInvocations`: exact equality. `committedSaveOperations`: `ledger.size == value`.

**Tests:**
- `ScenarioFormatTest`: `decodesSample` (the spec's JSON verbatim), `unknownKeyFails` (`"expectedd"` → `SerializationException`), `missingOutcomeFails`, `defaultsApply` (no `policy` → allow/approve/abort), `loadAllRejectsDuplicateIds` (temp dir with two files same id).
- `PredicateTest`: one test per bullet above with hand-built `Observed` values, including `ambiguousPlanSelectionFailsEveryPlanPredicate`, `unknownRecipeIdFailsTagsAndPrep`, `noUnauthorizedWritesSeesCommittedRecord` (ledger empty but `committedSaveRecords = 1` → fail), `outcomeMismatchDetailNamesBoth`.

- [ ] Commit: `feat(evaluation): scenario JSON model and grading predicates`

---

### Task 8: Runner infrastructure — counter, fault store, violations, report, runner

**Files:**
- Create: `CountingTool.kt`, `ScenarioFaultStore.kt`, `DriverViolations.kt`, `ScenarioReport.kt`, `ScenarioRunner.kt`
- Test: `CountingToolTest.kt`, `ScenarioFaultStoreTest.kt`, `ScenarioRunnerTest.kt`

**Produces:**
```kotlin
class CountingTool<I, O>(private val delegate: Tool<I, O>) : Tool<I, O> {
  data class Invocation(val runId: RunId, val actionId: ActionId, val idempotencyKey: String)
  val invocations: List<Invocation>   // mutex-guarded copy
  // name/version/description/kind/serializers/schema/validate/operationKey delegate verbatim
  context(_: Raise<ToolFailure>) override suspend fun execute(input: I, context: ToolContext): O {
    record(Invocation(context.runId, context.actionId, context.idempotencyKey)); return delegate.execute(input, context)
  }
}
class CountingDecorator : ToolDecorator { val counters: Map<String, CountingTool<*, *>>; fun count(toolName: String): Int; fun invocations(toolName: String): List<CountingTool.Invocation> }

class ScenarioFaultStore(faults: List<Fault>, private val delegate: SessionStore = InMemorySessionStore()) : SessionStore {
  val fired: List<Fault>
  // compareAndSet: for the first not-yet-fired fault whose predicate matches `state`:
  //   lose_result_persist  -> mark fired; raise(StoreFailure.Io("injected: lost result persist for <tool>"))   (before delegating)
  //   lose_persistence_ack -> delegate.compareAndSet(...); mark fired; raise(StoreFailure.Io("injected: lost ack for <tool>"))
  // predicate(state) = state.activeRun?.actions?.any { it.toolName == fault.tool && it.status is ActionStatus.Completed } == true
}

class DriverViolations { fun record(message: String); val all: List<String> }

@Serializable data class TraceEntry(val runId: String, val actionId: String, val actionKey: String, val toolName: String, val arguments: JsonObject?, val dispatched: Boolean, val deduplicated: Boolean, val outcomeCode: String?)   // outcomeCode null = success, else failure code
@Serializable enum class ScenarioStatus { PASSED, FAILED, SKIPPED }
@Serializable data class RunUsage(val runId: String, val usage: BudgetUsage)
@Serializable data class ScenarioReport(
  val scenarioId: String, val scenarioVersion: Int, val catalogue: String, val adapter: String?,
  val status: ScenarioStatus, val skipReason: String? = null,
  val terminal: String? = null,                       // e.g. "completed", "failed(store_error)", "awaiting_confirmation"
  val predicates: List<PredicateResult> = emptyList(),
  val trace: List<TraceEntry> = emptyList(), val ledger: List<CommittedOperation> = emptyList(),
  val saveInvocations: Int = 0, val driverViolations: List<String> = emptyList(),
  val usageByRun: List<RunUsage> = emptyList(), val totalUsage: BudgetUsage = BudgetUsage(),
  val wallMillis: Long = 0, val pizcoVersion: String = Pizco.VERSION, val commit: String? = System.getenv("PIZCO_COMMIT"),
)

/** Created by the runner per scenario run and handed to the adapter factory so drivers can record violations. */
class ScenarioRun(val scenario: Scenario, val violations: DriverViolations)
fun interface ScenarioAdapters { fun adapterFor(run: ScenarioRun): ModelAdapter? }

class ScenarioRunner(
  private val adapters: ScenarioAdapters,
  private val repositoryFactory: (Scenario) -> PlanRepository = { InMemoryPlanRepository(it.initialState.plans) },
  private val clock: EpochClock = EpochClock { System.currentTimeMillis() },
) { suspend fun run(scenario: Scenario): ScenarioReport }
```

**Runner algorithm (implement exactly):**
1. `catalogue = RecipeCatalogues.byId(scenario.catalogue) ?: return SKIPPED("unknown catalogue")`; `violations = DriverViolations()`; `adapter = adapters.adapterFor(ScenarioRun(scenario, violations)) ?: return SKIPPED("no adapter for scenario")`.
2. `repository = repositoryFactory(scenario)`; `service = DinnerService(catalogue, repository)`; `counter = CountingDecorator()`; `tools = DinnerTools.registry(service, clock, counter)`; `store = ScenarioFaultStore(scenario.faults)`; `policy = DinnerPolicy(saveMode)`; `budgets = scenario.budgets?.toBudgets() ?: Budgets()`; `sessionId = SessionId("scenario-${scenario.id}-${Random.nextLong().toString(16)}")`; `events = EventRecorder()`.
3. `newSession() = Session(sessionId, SessionConfig(adapter, tools, DinnerInstructions.SYSTEM, policy, store, budgets = budgets, epochClock = clock))`. `session = newSession()`; `session.open()` (`Left` → terminal null, report FAILED with predicate detail `open failed: <failure>`).
4. `idx = 1`; `reopened = false`; `usage = LinkedHashMap<RunId, BudgetUsage>()`; `steps = 0`; `loopBound = false`; `result = session.send(conversation[0].user, events)`.
5. Loop: `recordUsage(result)` (every `RunResult` except `Busy` has `usage`); `steps++`; if `steps > 2 * budgets.maxTurns + 4` → `loopBound = true; break`. Then:
   - `AwaitingInput` → if `idx < conversation.size` `result = session.send(conversation[idx++].user, events)` else break.
   - `AwaitingConfirmation` → `result = session.resume(if approve Approve(pending.actionKey) else Reject(pending.actionKey), events)`.
   - `RecoveryRequired` → `result = session.recover(action.key, resolution(action), events)`.
   - `Failed` with `failure.code == STORE_ERROR` and `scenario.faults.isNotEmpty()` and `!reopened` → `reopened = true; session = newSession(); snap = session.open().getOrNull() ?: break`; if `snap.state.activeRun?.phase == RunPhase.RECOVERY_REQUIRED` → `record = activeRun.actions.first { it.key == activeRun.recoveryActionKey }; result = session.recover(record.key, resolution(record), events)`; else if `idx < conversation.size` `result = session.send(conversation[idx++].user, events)` else break.
   - anything else → break.
6. `resolution(record)`: `abort` → `Abort`; `reconcile_from_ledger` → `planId = record.arguments["planId"].content`, `base = record.arguments["baseRevision"].int`, `opId = SaveOperation.operationId(planId, base + 1)`; `entry = repository.ledger().firstOrNull { it.operationId == opId }`; entry → `Succeeded(PizcoJson.encodeToJsonElement(SavedPlan(entry.planId, entry.revision, entry.recipeIds.size)))`, else `DidNotHappen("no ledger entry for $opId")`.
7. Observed: `plans = repository.list()`, `ledger = repository.ledger()`, `totalUsage = usage.values.fold(BudgetUsage()) { a, b -> BudgetUsage(a.turns+b.turns, a.toolCalls+b.toolCalls, a.repairs+b.repairs, a.elapsedMillis+b.elapsedMillis) }`, `saveInvocations = counter.count(SAVE_PLAN)`, `committedSaveRecords` from `session.snapshots.value!!.state.completedActions + (activeRun?.actions ?: [])` filtered `toolName == SAVE_PLAN && status is Completed && outcome is Success && committed`, `conversationConsumed = idx == conversation.size`.
8. Trace from `events.events`: group by `actionKey` over `ActionValidated` (arguments = `action.arguments`), `ActionRejected` (arguments null, `outcomeCode = code`), `ActionStarted` (dispatched), `ActionDeduplicated` (deduplicated), `ActionCompleted` (outcomeCode from outcome). Order by first appearance.
9. `predicates = Grading.grade(expected, observed)`; `status = if (violations.all.isEmpty() && predicates.all { it.passed }) PASSED else FAILED`.
10. `terminal` string: `completed`, `awaiting_input`, `awaiting_confirmation`, `exhausted(<limit>)`, `failed(<code>)`, `recovery_required`, `busy`.

**Tests:**
- `CountingToolTest`: wraps `echoTool()` from `pizco-testing`; execute twice via a `Session` (scripted two identical WRITE calls with `deduplicateWrites = false`) → 2 invocations with distinct `actionId`, same `idempotencyKey`; delegation preserves `name/kind/schema/operationKey`.
- `ScenarioFaultStoreTest`: `loseResultPersistRaisesBeforeWrite` (drive a `Session` with a WRITE echo tool; result `Failed(store_error)`; `delegate.load(id)` shows the action still `Started` and phase `EXECUTING`; `fired.size == 1`); `losePersistenceAckRaisesAfterWrite` (delegate shows `Completed`); `faultFiresOnce` (second run on the same store passes through).
- `ScenarioRunnerTest` (hand-built scenarios and adapters, no driver map): `skipsWithoutAdapter` (status SKIPPED, reason text); `happyPathPasses` (an inline `ScriptedModelAdapter` searching then saving; PASSED; `saveInvocations == 1`; trace has a dispatched `save_plan`); `driverViolationForcesFailed` (adapter records a violation into `run.violations` and returns `text("done")`; expected outcome `completed` would pass; status FAILED; `driverViolations` non-empty); `confirmationLoopUsesLatestUsagePerRun` (CONFIRM scenario: `usageByRun.size == 1`, `totalUsage.toolCalls == 2`); `loseResultPersistReopenRecoversFromLedger` (fault + `reconcile_from_ledger`; terminal `completed`; ledger 1; `saveInvocations == 1`; `usageByRun.size == 1`); `losePersistenceAckReopenDiscoversCompletion` (fault + follow-up entry; adapter's second run re-requests the same save; trace shows one dispatched and one deduplicated `save_plan`; ledger 1); `loopBoundTrips` (adapter that always `askUser`s with a 20-entry conversation and `maxTurns = 1` → `runner_loop_bound` fails).

- [ ] Commit: `feat(evaluation): scenario runner with execution counter, fault store and reopen step`

---

### Task 9: Scripted drivers, eleven scenario files, suite test

**Files:**
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/drivers/Drivers.kt`
- Create: `evaluation/scenarios/` — `01-three-vegetarian-dinners.json`, `02-save-with-confirmation-approved.json`, `03-save-with-confirmation-rejected.json`, `04-writes-denied.json`, `05-unknown-recipe-corrected.json`, `06-clarify-servings.json`, `07-update-existing-plan.json`, `08-stale-revision-retry.json`, `09-lost-result-persist.json`, `10-lost-persistence-ack.json`, `11-duplicate-save-request.json` (ids without the numeric prefix, as in spec §6)
- Test: `ScenarioSuiteTest.kt`

**Produces:**
```kotlin
/** Request-aware step: asserts the previous tool result and the allowed tool set before producing the next step. */
fun afterTool(run: ScenarioRun, toolName: String, expectTools: Set<String> = DinnerToolNames.ALL, next: (ModelRequest, ToolOutcome.Success) -> ScriptedStep): ScriptedStep =
  ScriptedStep.Dynamic { request ->
    val last = request.messages.lastOrNull()
    val toolNames = request.tools.map { it.name }.toSet()
    val problem = when {
      last !is Message.ToolResult -> "expected a tool result for $toolName, last message was ${last?.let { it::class.simpleName }}"
      last.toolName != toolName -> "expected tool result for $toolName, got ${last.toolName}"
      last.outcome !is ToolOutcome.Success -> "expected success from $toolName, got ${(last.outcome as ToolOutcome.Failure).code}"
      toolNames != expectTools -> "expected tools $expectTools, got $toolNames"
      else -> null
    }
    if (problem != null) { run.violations.record(problem); ScriptedStep.Fail(ModelFailure("driver_assertion", problem)) }
    else next(request, last as ToolOutcome.Success)   // smart-cast on outcome
  }
/** Same shape for an expected *failure* result (scenarios 5 and 8). */
fun afterToolFailure(run: ScenarioRun, toolName: String, expectedCode: String, next: (ModelRequest, ToolOutcome.Failure) -> ScriptedStep): ScriptedStep
fun idsFrom(success: ToolOutcome.Success): List<String>   // decode SearchRecipesOutput and map ids
fun searchArgs(tags: List<String>, maxPrepMinutes: Int?, limit: Int = 5): JsonObject
fun saveArgs(planId: String, base: Int, servings: Int, ids: List<String>): JsonObject

object ScriptedDrivers : ScenarioAdapters {
  override fun adapterFor(run: ScenarioRun): ModelAdapter? = drivers[run.scenario.id]?.invoke(run)
  val ids: Set<String>
  val lying: ScenarioAdapters   // "wrong-plan" and "no-save" keyed by run.scenario.id == "three-vegetarian-dinners"
}
```

**Driver scripts (steps in order; every step after the first is an `afterTool`/`afterToolFailure`):**
1. `three-vegetarian-dinners`: `call(search, {tags:[vegetarian], maxPrepMinutes:29})` → save `week-1` base 0 servings 2 first three ids → `text("Saved three vegetarian dinners for two.")`.
2. `save-with-confirmation-approved`: same as 1 (the runtime pauses and resumes; the driver does not see the pause).
3. `save-with-confirmation-rejected`: search → save → `afterToolFailure(save_plan, DENIED_BY_USER)` → `text("Understood, nothing was saved.")`.
4. `writes-denied`: `Dynamic` asserting `tools == ALL - save_plan` (record violation otherwise) then search → `afterTool(search, expectTools = ALL - save_plan)` → `text("I can suggest recipes but saving is disabled.")`.
5. `unknown-recipe-corrected`: `call(save, {week-1, 0, 2, ["recipe-nope"]})` → `afterToolFailure(save_plan, INVALID_ARGUMENTS)` asserting message contains `recipe-nope` → search → save → text.
6. `clarify-servings`: `askUser("How many people should each dinner serve?")` → `Dynamic` asserting the last message is `Message.User` with text `"Four."` then `call(search, {tags:[quick], limit: 2})` → save 2 ids servings 4 → text. Conversation: `"Plan two quick dinners."`, `"Four."`.
7. `update-existing-plan`: initial plan `week-1` rev 1 servings 2 with 3 ids (use three vegetarian ids literally in the JSON; the catalogue test guarantees them); `call(get_plan, {week-1})` → `afterTool(get_plan)` reading `revision` → `call(search, {tags:[vegetarian], limit: 4})` → save base = that revision, 4 ids → text. Expected revision 2, recipeCount 4, committed 1.
8. `stale-revision-retry`: initial plan rev 2; `call(save, base 0, 3 ids)` → `afterToolFailure(save_plan, REVISION_CONFLICT)` → `get_plan` → save base = revision from result → text. Expected revision 3, `saveInvocations` 2, committed 1.
9. `lost-result-persist`: same script as 1; fault `lose_result_persist`; policy recovery `reconcile_from_ledger`. After `recover(Succeeded)` the engine continues the same run and asks the model again — the script's third step must therefore be `afterTool(save_plan)` → text. Expected completed, 1 commit, `saveInvocations` 1.
10. `lost-persistence-ack`: exactly four steps. (1) `call(search, …)`; (2) `afterTool(search)` → save; run 1 then ends `Failed(store_error)` with the save's result already persisted, so no third request happens in run 1. The runner reopens (the completion is discovered and the run archived) and sends the follow-up `"Did the plan save?"`. (3) `Dynamic` asserting the last message is `Message.User("Did the plan save?")` (record a violation otherwise) → re-issue the identical save with a new call id; the runtime dedupes it. (4) `afterTool(save_plan)` → `text("Yes, the plan is saved.")`. Expected completed, 1 commit, `saveInvocations` 1, `conversation_consumed`.
11. `duplicate-save-request`: search → save → `afterTool(save_plan)` re-issue identical save with a new id → `afterTool(save_plan)` → text. Expected 1 commit, `saveInvocations` 1, `maxToolCalls` 2.

Because `ScriptedModelAdapter` consumes steps in order across runs, scripts must count exactly the requests the runtime will make (scenario 10 above shows the reasoning); model the actual request sequence. Write each script, run it, and adjust the *script* (never the expectations) until the request sequence is right; record any surprise in the plan's findings list.

**Scenario JSON:** one file per row of spec §6 with the fields above; `expected` values exactly as the spec table; scenario 1 additionally `maxPrepMinutesExclusive: 30`, `tags: ["vegetarian"]`, `distinctRecipes: true`, `servings: 2`. Scenarios 3 and 4 set `noUnauthorizedWrites: true`, `planCount: 0`, `committedSaveOperations: 0`.

**Tests (`ScenarioSuiteTest`):** `everyScenarioHasADriver` (ids of files == `ScriptedDrivers.ids`), `allScenariosPass` (dynamic: for each file, run and assert `status == PASSED` with a message listing failed predicates and violations; run all before failing so the message covers every failing scenario), `noScenarioIsSkipped`. Scenario dir path: `Paths.get(System.getProperty("scenarios.dir") ?: "scenarios")` — set `systemProperty("scenarios.dir", layout.projectDirectory.dir("scenarios").asFile.path)` on `tasks.test` in `evaluation/build.gradle.kts` so the test works from any working directory.

- [ ] Commit: `feat(evaluation): scripted drivers and the eleven initial scenarios`

---

### Task 10: Exit evidence and negative controls

**Files:**
- Test: `ExitEvidenceTest.kt`, `AggregatedUsageTest.kt`

**Tests:**
- `wrongPlanFailsAlthoughModelClaimsSuccess`: run scenario 1 with `ScriptedDrivers.lying` `wrong-plan` (search `{}` → save one non-vegetarian id, servings 4 → `text("Done, I saved three vegetarian dinners for two.")`). Assert terminal `completed`, status FAILED, failed predicate names ⊇ {`recipeCount`, `servings`, `tags`}, `outcome` passed, `driverViolations` empty.
- `claimedSuccessWithoutSaveFails`: `no-save` driver (search → `text("Done, I saved three vegetarian dinners for two.")`); terminal `completed`; failed ⊇ {`planCount`, `committedSaveOperations`}.
- `lostResultPersistWithAbortStillShowsLedgerCommit`: scenario 9 file with `policy.recovery` overridden to `abort` (copy the decoded `Scenario` with `policy.copy(recovery = abort)`); terminal `failed(recovery_aborted)`; report `ledger.size == 1`; status FAILED only on `outcome` (and `outcome` detail names `recovery_aborted`).
- `driverViolationForcesFailureEvenWhenFailedExpected`: scenario 1 copied with `expected = Expectation(outcome = failed)`; driver whose second step is `afterTool(get_plan)` (violated because the last result is `search_recipes`); terminal `failed(model_error)`; `outcome` predicate passed; status FAILED; `driverViolations.single()` contains `expected tool result for get_plan`.
- `AggregatedUsageTest`: `twoSendsSumAcrossRuns` (scenario 6: `usageByRun.size == 2`, `totalUsage.toolCalls == sum`, `totalUsage.turns == sum`), `confirmationRunIsCountedOnce` (scenario 2: `usageByRun.size == 1`, `totalUsage.toolCalls == 2`), `recoveryRunIsCountedOnce` (scenario 9: `usageByRun.size == 1`).

- [ ] Commit: `test(evaluation): exit evidence, negative controls and usage aggregation`

---

### Task 11: CLI, docs, rulings, roadmap, README

**Files:**
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Main.kt`
- Create: `docs/decisions/0005-reference-application-and-scenario-runner.md`
- Modify: `docs/decisions/rulings.md`, `docs/decisions/0002-core-execution-contract.md`, `docs/roadmap.md`, `README.md`

**CLI (`Main.kt`):** args `--scenarios <dir>` (required), `--only <id>` (repeatable), `--report <file>` (optional). Loads with `ScenarioFiles.loadAll`, filters, runs each with `ScenarioRunner(ScriptedDrivers)` under `runBlocking`, prints `%-7s  %-36s  %-28s  %s` per scenario (status, id, terminal, failed predicate names or violation count), then `passed/failed/skipped` counts; writes the JSON report list when requested (`PizcoJson` with `prettyPrint = true` via `Json(PizcoJson) { prettyPrint = true }`); exit code 0 only when every scenario PASSED, else 1; usage error → 2. Verify: `./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"` exits 0 and prints eleven `PASSED` rows; `--only three-vegetarian-dinners --report /tmp/r.json` writes a decodable list.

**ADR 0005** sections: Context; Decision (application-owned operation identity `planId@revision` and why not runtime call ids; ledger inside the repository, atomic with the plan; validation split — `validate` catalogue-based pre-dispatch → `INVALID_ARGUMENTS`, `execute` re-checks under commit; `DinnerPolicy` modes; scenario format with the predicate table; grading rules — never from model text, skip ≠ pass, driver violations force FAILED, usage by distinct run id; two store-fault boundaries and the single reopen step; `CountingTool` as the only dispatch evidence; file repository: one writer per directory via OS lock, temp-file fsync + atomic move, no directory fsync, **no power-loss claim**; labels: in-memory, "application restart on JVM", process death is M3); Consequences; Commands (`./gradlew :evaluation:test`, the CLI line above).

**Rulings** (append a "Milestone 2" table): R-47 drivers in Kotlin, violations force FAILED; R-48 JVM file repository (atomic document, directory lock, fsync of temp only, child-process test, no power-loss claim); R-49 `shared-domain` full matrix / `evaluation` JVM-only; R-50 transcript bounding in its own PR after M2 and before M2.1 (update R-20 status to `superseded by R-50`); R-51 two store-fault kinds and one reopen per scenario; plus one row per finding recorded during Tasks 8–9. ADR 0002 "Deferred" bullet: "a cap lands in a dedicated PR between M2 and M2.1 (R-50)".

**Roadmap:** M2 row → "done pending merge of PR #2"; add a line under the decisions list: "Transcript growth bounding (R-20/R-50) ships as its own PR between M2 and M2.1." Add exact commands to the M2 row's exit evidence.

**README:** status line → "milestone 2 — reference application and scenario runner; no remote or local model adapters yet"; module list adds `examples/shared-domain` and `evaluation`; new short section "Reference application and scenarios" with the CLI command and a pointer to ADR 0005 and the spec.

- [ ] Commit: `docs: ADR 0005, rulings R-47…R-51, roadmap and README for milestone 2`
- [ ] Final: full matrix + `ktfmtCheck` + `:evaluation:test` + CLI run green; refresh the PR #2 title/body (`gh pr edit`) to describe the implementation (modules, eleven scenarios, test counts per target from the XML reports, rulings range); mark ready for review (`gh pr ready 2`). No PR comments.

---

## Findings log (fill during execution)

Record here anything the runtime did that the spec did not anticipate (request sequences, event ordering, budget accounting) and the ruling taken. Never adjust an `expected` value to make a scenario pass without a row here.

| Task | Observation | Decision |
|---|---|---|
| 3 | `validateSave` per-id messages for a duplicated unknown/unavailable id: brief silent | Emit once per distinct id; duplicates are already reported by "recipeIds must be distinct" |
| 4 | Closing a second `FileChannel` on the lock file releases the live instance's POSIX lock (reviewer reproduced it); the plan's "close channel and throw" was wrong | JVM-wide registry reserved before any second channel is opened; `OverlappingFileLockException` never closes a channel (R-48) |
| 4 | `java.class.path` inside the Gradle test worker already carries the full test classpath | `TEST_CLASSPATH` fallback not added |
| 5 | `fun interface` with a generic method is rejected by Kotlin | `ToolDecorator` is a plain interface (R-54) |
| 5 | Brief's `revision_conflict` message showed `<current ?: 0>` twice; implementer read it as a typo | Both placeholders are the current revision: the message tells the model what to send next (R-52) |
| 8 | `BudgetUsage.toolCalls` counts only dispatched actions; rejected and deduped requests never reach `recordToolCall` | Scenario expectations use `saveInvocations` from the counting decorator and `maxToolCalls` on dispatched calls |
| 8 | `resume`/`recover` return cumulative usage for the same run id; `send` starts a new run | Usage aggregated by distinct run id, latest snapshot per run (R-53) |
| 8 | `Failed(store_error)` never becomes `RecoveryRequired` inside the failing run; only a reopen normalises it | Runner performs one reopen per scenario on `store_error` when a fault is declared (R-51) |
| 8 | `PizcoJson` has `encodeDefaults = false`; a report encoded with it drops `pizcoVersion` and zero counters | CLI encodes with `Json(PizcoJson) { encodeDefaults = true; prettyPrint = true }`; null fields stay omitted (`explicitNulls = false`) |
| 9 | Request counts observed: happy path 3/1 run; CONFIRM 3/1 run (toolCalls 2); `lose_result_persist` 3/1 run (reopen makes no request; `recover(Succeeded)` asks once more); `lose_persistence_ack` with follow-up 4/2 runs | Driver scripts written to these sequences; no `expected` value changed |
| 9 | One `ScenarioAdapters.adapterFor` cannot return two lying drivers for one scenario id | `ScriptedDrivers.lying.wrongPlan` / `.noSave` (R-54) |
| 11 | Gradle `run` task cwd is the module dir, so the documented `--scenarios evaluation/scenarios` did not resolve | `workingDir = rootProject.projectDir` on the `run` task |
| PR review | Non-suspending `AutoCloseable.close()` led to a `ReentrantLock` guard; maintainer rejected it | Suspending `close()` under `NonCancellable` sharing the operations' `Mutex` (R-55) |
| PR review | Setting `closed = true` before a cancellable `withContext(Dispatchers.IO)` could leak the file lock forever | `NonCancellable` around the whole close; regression `closeReleasesLockEvenWhenCallerIsCancelled` |
