# Milestone 4.2 — Browser consumer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Kotlin/JS browser application that consumes the published JS artifacts of `pizco-core`, `pizco-testing`, `pizco-model-http` and `shared-domain`, persists sessions and domain state in IndexedDB, and is proven by Karma headless-Chrome unit tests, a Playwright suite (two-tab CAS, repository replay, reload recovery, cancellation, recreation, CORS, streaming) and an opt-in live path.

**Architecture:** `examples/browser` is a single-project Kotlin/JS build mirroring `examples/android` (evidence mode via `-PpizcoRepo`, otherwise `includeBuild`). Storage is one IndexedDB database with callback-chained transactions bridged to coroutines by an outcome holder; the owner is a single-slot, cooperatively cancelled `BrowserSessionOwner`. Tests drive the page through the DOM and a `window.postMessage` command hook; HTTP goes through `ktor-client-js` to a TypeScript fault server on a second origin.

**Tech Stack:** Kotlin 2.4.10 Multiplatform `js(IR) { browser() }`, Ktor 3.5.2 (`ktor-client-js`), Arrow Raise, kotlinx-coroutines 1.11.0, Karma + ChromeHeadless (Kotlin Gradle plugin default), Playwright (TypeScript, yarn), Node 24.

**Spec:** `docs/superpowers/specs/2026-10-08-m4-2-browser-consumer-design.md`

## Global Constraints

- Every change passes `./gradlew ktfmtCheck` and the JVM suites; `commonMain` changes also pass `testAndroidHostTest iosSimulatorArm64Test jsNodeTest` and `iosArm64MainKlibrary` compiles (AGENTS.md).
- yarn, never npm. `examples/browser/e2e/yarn.lock` is committed; Playwright is pinned to an exact version in `package.json`.
- No JVM blocking locks around coroutine-visible state. The browser owner uses a plain nullable `Job` field on the single JS thread.
- Never publish a command in docs that was not run. Every command quoted in ADR 0012, the roadmap and the evidence record must have been run by the implementer.
- Conventional-commit subjects; no AI attribution trailers; one branch `m4-2-browser-consumer`, one PR (#13).
- Tests assert domain effects: ledger entries, plan revisions, stored revisions, fault-server request logs. Emitted text alone is never the assertion.
- No credential in the bundle, a query string, a Gradle property or a retained Playwright artifact. The live project runs with `trace`, `video`, `screenshot` and `recordHar` off.
- No sleeps and no retries in Playwright tests: `expect(...).toHaveText` / `toHaveAttribute` / `expect.poll` on DOM state only; `retries: 0`.
- Group `es.wiyarmir.pizco`, version `pizcoVersion` from the root `gradle.properties` (`0.1.0`); the consumer never declares its own version literal.
- Rulings taken during the build go to `docs/decisions/rulings.md` in the same PR (Task 11 collects them; each task's report lists its rulings).
- Any change to `pizco-testing` commonMain requires regenerating `spikes/swift-probe/direct-probe.log` with `spikes/swift-probe/run.sh` (R-270). This plan makes none; if a task finds it must, it runs the script and commits the log.

## Review Focus

1. **A transaction that issues no request** (e.g. `commit` with a replayed key that only reads): IndexedDB still fires `complete`; the holder must carry the result or the bridge fails with `Io`. Task 4's test `transactionCompletesWithRecordedResult` pins it.
2. **`get` callback that throws** (bad JSON in a stored record): the exception escapes the IDB callback, the transaction aborts with `AbortError`, and the caller must see `Io`, not a hang. Task 5's test `corruptRecordIsIo` pins it.
3. **Cancellation after `complete` already fired**: the continuation was resumed, `invokeOnCancellation` must not double-resume and `tx.abort()` must swallow `InvalidStateError`. Task 4's test `cancellationAfterCompleteIsHarmless` pins it.
4. **Second `send` while the first job is between `cancel()` and termination**: admission must refuse with `Busy`, not start a second run. Task 7's test `admissionStaysClosedUntilCancelledJobTerminates` pins it.
5. **A denied CORS preflight that the browser retries or the adapter retries**: the request log must show one `OPTIONS` and zero `POST`; Task 8's `corsDenied` test asserts exact counts from the fault server.

---

### Task 1: Idempotency-key replay across all `PlanRepository` implementations

**Files:**
- Modify: `examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/Plans.kt`
- Modify: `examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/InMemoryPlanRepository.kt`
- Modify: `examples/shared-domain/src/jvmMain/kotlin/es/wiyarmir/pizco/examples/dinner/FilePlanRepository.kt:98-128`
- Modify: `examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/DinnerTools.kt:58-64,183-210`
- Create: `examples/shared-domain/src/commonTest/kotlin/es/wiyarmir/pizco/examples/dinner/PlanRepositoryReplayContract.kt`
- Create: `examples/shared-domain/src/commonTest/kotlin/es/wiyarmir/pizco/examples/dinner/InMemoryPlanRepositoryReplayTest.kt`
- Create: `examples/shared-domain/src/jvmTest/kotlin/es/wiyarmir/pizco/examples/dinner/FilePlanRepositoryReplayTest.kt`
- Modify: `examples/shared-domain/src/commonTest/kotlin/es/wiyarmir/pizco/examples/dinner/DinnerServiceTest.kt` (one new tool-boundary test)

**Interfaces:**
- Consumes: `PlanRepository`, `SaveConflict`, `CommittedOperation`, `SaveOperation` (existing).
- Produces: `SaveConflict.IdempotencyKeyReused(idempotencyKey: String, original: CommittedOperation)`; `DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED = "idempotency_key_reused"`; `internal fun CommittedOperation.matches(op: SaveOperation): Boolean`; the replay rule every repository (including Task 6's IndexedDB one) follows.

- [ ] **Step 1: Add the conflict variant, the error code and the comparison helper**

In `Plans.kt` replace the `SaveConflict` block with:

```kotlin
public sealed interface SaveConflict {
  public data class RevisionMismatch(val planId: String, val current: Int?, val expected: Int) :
    SaveConflict

  /**
   * [idempotencyKey] already names a committed operation whose fields differ from the one offered.
   * A key must always carry the same operation; nothing is written.
   */
  public data class IdempotencyKeyReused(
    val idempotencyKey: String,
    val original: CommittedOperation,
  ) : SaveConflict
}

/**
 * Replay equality: the operation fields a key binds. `committedAtMillis` and `operationId` are
 * excluded — the first is the clock, the second is derived from planId and baseRevision.
 */
public fun CommittedOperation.matches(op: SaveOperation): Boolean =
  planId == op.planId &&
    revision == op.revision &&
    servings == op.servings &&
    recipeIds == op.recipeIds
```

In `DinnerTools.kt` add to `DinnerErrorCodes`:

```kotlin
  public const val IDEMPOTENCY_KEY_REUSED: String = "idempotency_key_reused"
```

- [ ] **Step 2: Write the contract test shared by every repository**

`PlanRepositoryReplayContract.kt` (commonTest):

```kotlin
package es.wiyarmir.pizco.examples.dinner

import arrow.core.Either
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The replay rule of spec §2.4, run against any [PlanRepository]. */
object PlanRepositoryReplayContract {
  private val ids = listOf(RecipeId("veg-chickpea-curry"))

  private fun op(base: Int = 0, servings: Int = 2) = SaveOperation("week-1", base, servings, ids)

  suspend fun sameKeyIdenticalOpReplays(repository: PlanRepository) {
    val first = repository.commit(op(), "k-1", nowMillis = 1L)
    val second = repository.commit(op(), "k-1", nowMillis = 2L)
    val a = assertIs<Either.Right<CommittedOperation>>(first).value
    val b = assertIs<Either.Right<CommittedOperation>>(second).value
    assertEquals(a, b)
    assertEquals(1, repository.ledger().size)
    assertEquals(1, repository.get("week-1")?.revision)
  }

  suspend fun sameKeyDifferentOpIsRejected(repository: PlanRepository) {
    val first = assertIs<Either.Right<CommittedOperation>>(repository.commit(op(), "k-1", 1L)).value
    val result = repository.commit(op(servings = 4), "k-1", nowMillis = 2L)
    assertEquals(
      SaveConflict.IdempotencyKeyReused("k-1", first),
      assertIs<Either.Left<SaveConflict>>(result).value,
    )
    assertEquals(1, repository.ledger().size)
    assertEquals(Plan("week-1", 2, ids, 1), repository.get("week-1"))
  }

  suspend fun nullKeyNeverReplays(repository: PlanRepository) {
    repository.commit(op(), null, 1L)
    val result = repository.commit(op(), null, 2L)
    assertEquals(
      SaveConflict.RevisionMismatch("week-1", current = 1, expected = 0),
      assertIs<Either.Left<SaveConflict>>(result).value,
    )
    assertEquals(1, repository.ledger().size)
    assertNull(repository.ledger().single().idempotencyKey)
  }

  suspend fun concurrentSameKeyCommitsWriteOnce(repository: PlanRepository) = coroutineScope {
    val results = (1..8).map { async { repository.commit(op(), "k-1", it.toLong()) } }.awaitAll()
    val committed = results.map { assertIs<Either.Right<CommittedOperation>>(it).value }
    assertEquals(1, committed.distinct().size)
    assertEquals(1, repository.ledger().size)
  }

  suspend fun keyReplayWinsOverStaleRevision(repository: PlanRepository) {
    // After the first commit the plan is at revision 1; the same key with the same op (base 0)
    // replays rather than reporting a revision mismatch: key lookup precedes the revision check.
    val first = assertIs<Either.Right<CommittedOperation>>(repository.commit(op(), "k-1", 1L)).value
    val again = assertIs<Either.Right<CommittedOperation>>(repository.commit(op(), "k-1", 2L)).value
    assertEquals(first, again)
  }
}
```

`InMemoryPlanRepositoryReplayTest.kt` (commonTest):

```kotlin
package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlinx.coroutines.test.runTest

class InMemoryPlanRepositoryReplayTest {
  @Test fun sameKeyIdenticalOpReplays() = runTest {
    PlanRepositoryReplayContract.sameKeyIdenticalOpReplays(InMemoryPlanRepository())
  }
  @Test fun sameKeyDifferentOpIsRejected() = runTest {
    PlanRepositoryReplayContract.sameKeyDifferentOpIsRejected(InMemoryPlanRepository())
  }
  @Test fun nullKeyNeverReplays() = runTest {
    PlanRepositoryReplayContract.nullKeyNeverReplays(InMemoryPlanRepository())
  }
  @Test fun concurrentSameKeyCommitsWriteOnce() = runTest {
    PlanRepositoryReplayContract.concurrentSameKeyCommitsWriteOnce(InMemoryPlanRepository())
  }
  @Test fun keyReplayWinsOverStaleRevision() = runTest {
    PlanRepositoryReplayContract.keyReplayWinsOverStaleRevision(InMemoryPlanRepository())
  }
}
```

`FilePlanRepositoryReplayTest.kt` (jvmTest) — read `FilePlanRepositoryTest.kt` first for how a repository is opened and closed on a temp directory and reuse that helper; then the same five tests plus:

```kotlin
  @Test
  fun replayHoldsAcrossReopen() = runTest {
    val dir = Files.createTempDirectory("pizco-replay")
    val first = FilePlanRepository.open(dir)
    val committed =
      assertIs<Either.Right<CommittedOperation>>(
          first.commit(SaveOperation("week-1", 0, 2, listOf(RecipeId("veg-chickpea-curry"))), "k-1", 1L)
        )
        .value
    first.close()
    val reopened = FilePlanRepository.open(dir)
    try {
      val again =
        reopened.commit(SaveOperation("week-1", 0, 2, listOf(RecipeId("veg-chickpea-curry"))), "k-1", 2L)
      assertEquals(committed, assertIs<Either.Right<CommittedOperation>>(again).value)
      val mismatched =
        reopened.commit(SaveOperation("week-1", 0, 3, listOf(RecipeId("veg-chickpea-curry"))), "k-1", 3L)
      assertIs<Either.Left<SaveConflict>>(mismatched)
      assertEquals(1, reopened.ledger().size)
    } finally {
      reopened.close()
    }
  }
```

(`FilePlanRepository.open(dir: Path)` is the companion factory and `close()` is a suspend function; both exist today.)

- [ ] **Step 3: Run the tests to verify they fail**

Run: `./gradlew :examples:shared-domain:jvmTest --tests '*ReplayTest' --rerun`
Expected: FAIL — `IdempotencyKeyReused` unresolved until Step 1 compiles, then the replay assertions fail (second commit returns `RevisionMismatch`).

- [ ] **Step 4: Implement replay in `InMemoryPlanRepository`**

Replace `commit`:

```kotlin
  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> = mutex.withLock {
    if (idempotencyKey != null) {
      val original = committed.firstOrNull { it.idempotencyKey == idempotencyKey }
      if (original != null) {
        return@withLock if (original.matches(op)) {
          Either.Right(original.detached())
        } else {
          Either.Left(SaveConflict.IdempotencyKeyReused(idempotencyKey, original.detached()))
        }
      }
    }
    val current = plans[op.planId]?.revision
    if ((current ?: 0) != op.baseRevision) {
      return@withLock Either.Left(
        SaveConflict.RevisionMismatch(op.planId, current, op.baseRevision)
      )
    }
    val recipeIds = op.recipeIds.toList()
    plans[op.planId] = Plan(op.planId, op.servings, recipeIds, op.revision)
    val entry =
      CommittedOperation(
        op.operationId,
        op.planId,
        op.revision,
        op.servings,
        recipeIds,
        idempotencyKey,
        nowMillis,
      )
    committed.add(entry)
    Either.Right(entry.detached())
  }
```

- [ ] **Step 5: Implement replay in `FilePlanRepository`**

In `commit`, after `val document = readDocument()` and before the revision check, insert:

```kotlin
    if (idempotencyKey != null) {
      val original = document.ledger.firstOrNull { it.idempotencyKey == idempotencyKey }
      if (original != null) {
        return@guarded if (original.matches(op)) {
          Either.Right(original.copy(recipeIds = original.recipeIds.toList()))
        } else {
          Either.Left(SaveConflict.IdempotencyKeyReused(idempotencyKey, original))
        }
      }
    }
```

- [ ] **Step 6: Exhaustive conflict handling in `SavePlanTool`**

Replace the `is SaveFailure.Conflict ->` branch:

```kotlin
          is SaveFailure.Conflict ->
            when (val conflict = failure.conflict) {
              is SaveConflict.RevisionMismatch ->
                raise(
                  ToolFailure.Failure(
                    DinnerErrorCodes.REVISION_CONFLICT,
                    "plan '${conflict.planId}' is at revision ${conflict.current ?: 0}, " +
                      "expected baseRevision ${conflict.current ?: 0}",
                    RetryHint.ADJUST_ARGUMENTS,
                  )
                )
              is SaveConflict.IdempotencyKeyReused ->
                raise(
                  ToolFailure.Failure(
                    DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED,
                    "idempotency key '${conflict.idempotencyKey}' already committed " +
                      "${conflict.original.operationId} with different arguments",
                    RetryHint.ADJUST_ARGUMENTS,
                  )
                )
            }
```

The `RevisionMismatch` message text is kept byte-for-byte (its `current` twice is a pre-existing oddity, out of scope).

- [ ] **Step 7: Tool-boundary test**

Add to `DinnerServiceTest.kt` (match the file's existing helpers for building a `ToolContext`; if there is none, call `service.save` directly and then the tool through `ToolsThroughCore`-style helper — read the file and the sibling `DinnerToolsTest` if present, and reuse whichever already executes `SavePlanTool.execute`):

```kotlin
  @Test
  fun reusedKeyWithDifferentArgumentsFailsTheToolWithItsOwnCode() = runTest {
    val repository = InMemoryPlanRepository()
    val service = DinnerService(RecipeCatalogues.V1, repository)
    repository.commit(SaveOperation("week-1", 0, 2, listOf(RecipeId("veg-chickpea-curry"))), "save_plan@1:week-1@1", 1L)
    val result =
      service.save(SaveOperation("week-1", 0, 3, listOf(RecipeId("veg-chickpea-curry"))), "save_plan@1:week-1@1", 2L)
    val conflict = assertIs<Either.Left<SaveFailure>>(result).value
    assertIs<SaveFailure.Conflict>(conflict)
    assertIs<SaveConflict.IdempotencyKeyReused>(conflict.conflict)
    assertEquals(1, repository.ledger().size)
  }
```

and, through the tool, assert `ToolFailure.Failure.code == DinnerErrorCodes.IDEMPOTENCY_KEY_REUSED` using the existing tool-execution helper in that test file.

- [ ] **Step 8: Run all shared-domain suites on every executing target**

Run: `./gradlew ktfmtFormat ktfmtCheck :examples:shared-domain:jvmTest :examples:shared-domain:testAndroidHostTest :examples:shared-domain:iosSimulatorArm64Test :examples:shared-domain:jsNodeTest :examples:shared-domain:iosArm64MainKlibrary`
Expected: all PASS; replay tests executed on each target (check `build/test-results`).

Also run `./gradlew jvmTest :evaluation:test` — the evaluation runner uses `InMemoryPlanRepository`; nothing should change because the runner passes distinct keys.

- [ ] **Step 9: Commit**

```bash
git add examples/shared-domain
git commit -m "feat(shared-domain): replay commits by idempotency key and reject key reuse with different arguments"
```

---

### Task 2: Publish `pizco-testing` and `shared-domain`; run the four library suites in headless Chrome

**Files:**
- Modify: `pizco-testing/build.gradle.kts`, `examples/shared-domain/build.gradle.kts` (add `maven-publish` block identical to `pizco-core`'s)
- Modify: `pizco-core/build.gradle.kts`, `pizco-testing/build.gradle.kts`, `pizco-model-http/build.gradle.kts`, `examples/shared-domain/build.gradle.kts` (`js(IR) { nodejs(); browser { testTask { useKarma { useChromeHeadless() } } } }`)
- Modify: `gradle/libs.versions.toml` (add `ktor-client-js`)
- Modify: `kotlin-js-store/yarn.lock` (regenerated by Gradle; commit the result)

**Interfaces:**
- Produces: `publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo=<dir>` publishes four modules; tasks `:pizco-core:jsBrowserTest`, `:pizco-testing:jsBrowserTest`, `:pizco-model-http:jsBrowserTest`, `:examples:shared-domain:jsBrowserTest`; catalogue alias `libs.ktor.client.js`.

- [ ] **Step 1: Catalogue entry**

In `gradle/libs.versions.toml` under the Ktor client lines add:

```toml
ktor-client-js = { module = "io.ktor:ktor-client-js", version.ref = "ktor" }
```

- [ ] **Step 2: Publication blocks**

In `pizco-testing/build.gradle.kts` and `examples/shared-domain/build.gradle.kts`, add `id("maven-publish")` to `plugins`, and after `ktfmt { googleStyle() }` insert exactly the block `pizco-core/build.gradle.kts` lines 13–29 use (`group`, `version`, `publishing { repositories { maven { name = "evidence" … } } }`).

- [ ] **Step 3: Browser test target on the four modules**

Replace each module's `js(IR) { nodejs() }` with:

```kotlin
  js(IR) {
    nodejs()
    browser { testTask { useKarma { useChromeHeadless() } } }
  }
```

For `pizco-model-http`, keep the Mocha timeout on Node and add the same 15 s to the browser run:

```kotlin
  js(IR) {
    nodejs { testTask { useMocha { timeout = "15s" } } }
    browser { testTask { useKarma { useChromeHeadless() }; timeout.set(java.time.Duration.ofSeconds(15)) } }
  }
```

If `timeout.set` on the Karma test task does not exist in Kotlin 2.4.10's DSL, read the compiler error, find the actual property (`KotlinJsTest` exposes a `timeout` from Gradle's `Test`-like task API; if it is absent use `karma { … }`'s `mocha` client config via a `karma.config.d/` file in the module), and record the shape as a ruling. Do not drop the timeout silently.

- [ ] **Step 4: Run the four browser suites and the publication**

Run (Chrome is at `/Applications/Google Chrome.app`; Karma finds it via `CHROME_BIN` if needed — export `CHROME_BIN="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"` only if the run says it cannot find Chrome, and record that in the report):

```bash
./gradlew :pizco-core:jsBrowserTest :pizco-testing:jsBrowserTest :pizco-model-http:jsBrowserTest :examples:shared-domain:jsBrowserTest --rerun
```

Expected: PASS on all four; note each task's duration from the Gradle output in the report (the evidence record needs them). If a timing test fails, diagnose its assumption (real clock, Mocha timeout, event-loop starvation); do not exclude or retry it.

```bash
repo=$(mktemp -d); ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q && ls "$repo/es/wiyarmir/pizco"
```

Expected: `pizco-core pizco-core-android pizco-core-iosarm64 … pizco-core-js pizco-model-http… pizco-model-llama… pizco-testing pizco-testing-js … shared-domain shared-domain-js …`.

- [ ] **Step 5: Node suites and probe log still green**

Run: `./gradlew jsNodeTest ktfmtCheck` and `spikes/swift-probe/run.sh && git diff --exit-code -- spikes/swift-probe/direct-probe.log`
Expected: PASS; log unchanged (no `pizco-testing` commonMain change).

- [ ] **Step 6: Commit**

```bash
git add gradle/libs.versions.toml pizco-core/build.gradle.kts pizco-testing/build.gradle.kts pizco-model-http/build.gradle.kts examples/shared-domain/build.gradle.kts kotlin-js-store/yarn.lock
git commit -m "build: publish pizco-testing and shared-domain, run the JS suites in headless Chrome"
```

---

### Task 3: Consumer build skeleton and `verifyPizcoResolution` for JS

**Files:**
- Create: `examples/browser/settings.gradle.kts`, `examples/browser/build.gradle.kts`, `examples/browser/gradle.properties`, `examples/browser/gradle/wrapper/*` (copy from `examples/android/gradle/wrapper`), `examples/browser/gradlew`, `examples/browser/gradlew.bat`, `examples/browser/.gitignore`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/Main.kt`
- Create: `examples/browser/src/jsMain/resources/index.html`
- Create: `examples/browser/src/jsTest/kotlin/es/wiyarmir/pizco/example/browser/PizcoArtifactTest.kt`

**Interfaces:**
- Produces: tasks `verifyPizcoResolution`, `jsBrowserTest`, `jsBrowserDistribution`; distribution directory (verified in Step 5); the `-PpizcoRepo` evidence mode.

- [ ] **Step 1: Settings**

`examples/browser/settings.gradle.kts` is `examples/android/settings.gradle.kts` with `rootProject.name = "pizco-browser-example"`, no `include(":app")`/`:deathtest` (single project), and the same `pizcoVersion` read, `exclusiveContent` repository under `-PpizcoRepo`, and `includeBuild("../..")` otherwise. Copy the file and edit only those lines; keep the comments.

`examples/browser/gradle.properties`:

```
org.gradle.jvmargs=-Xmx3g
org.gradle.caching=true
org.gradle.configuration-cache=true
kotlin.code.style=official
```

`.gitignore`: `build/`, `.gradle/`, `.kotlin/`, `e2e/node_modules/`, `e2e/test-results/`, `e2e/playwright-report/`.

- [ ] **Step 2: Build script**

`examples/browser/build.gradle.kts`:

```kotlin
import java.io.File
import java.security.MessageDigest
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

val pizcoVersion = project.extra["pizcoVersion"] as String
val pizcoEvidenceMode = project.extra["pizcoEvidenceMode"] as Boolean
val pizcoRepoPath = project.extra["pizcoRepoPath"] as String

kotlin {
  js(IR) {
    browser {
      commonWebpackConfig { outputFileName = "pizco-browser-example.js" }
      testTask { useKarma { useChromeHeadless() } }
    }
    binaries.executable()
  }
  sourceSets {
    jsMain.dependencies {
      implementation("es.wiyarmir.pizco:pizco-core:$pizcoVersion")
      implementation("es.wiyarmir.pizco:pizco-model-http:$pizcoVersion")
      implementation("es.wiyarmir.pizco:pizco-testing:$pizcoVersion")
      implementation("es.wiyarmir.pizco:shared-domain:$pizcoVersion")
      implementation(libs.ktor.client.js)
      implementation(libs.kotlinx.coroutines.core)
      implementation(libs.kotlinx.serialization.json)
      implementation(kotlin("dom-api-compat"))
    }
    jsTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}
```

Then the `verifyPizcoResolution` section: port `examples/android/app/build.gradle.kts` lines 207–420 with these changes only:

- `verifiedClasspaths = listOf("jsCompileClasspath", "jsRuntimeClasspath", "jsTestCompileClasspath", "jsTestRuntimeClasspath")`.
- The artifact view asks for `artifactType` `"klib"` (not `"aar"`); if the JS variants resolve with a different artifact type, read `./gradlew dependencies --configuration jsRuntimeClasspath` output and the resolved file extension, use that, and record it as a ruling.
- `requiredModules = setOf("pizco-core", "pizco-model-http", "pizco-testing", "shared-domain")` and the presence check accepts `module == required || module == "$required-js"`.
- `presenceRequiredClasspaths` = all four classpaths.
- Report file `layout.buildDirectory.file("pizco-resolution.txt")`.

Register:

```kotlin
tasks.register<VerifyPizcoResolution>("verifyPizcoResolution") {
  componentLines.set(verifiedClasspaths.map { componentLines(it) }.let { providers -> providers.first().zip(providers.drop(1).fold(provider { emptyList<String>() }) { acc, p -> acc.zip(p) { a, b -> a + b } }) { a, b -> a + b } })
  evidenceMode.set(pizcoEvidenceMode)
  evidenceRepo.set(pizcoRepoPath)
  expectedVersion.set(pizcoVersion)
  requiredModules.set(setOf("pizco-core", "pizco-model-http", "pizco-testing", "shared-domain"))
  presenceRequiredClasspaths.set(verifiedClasspaths)
  evidenceFiles.from(if (pizcoEvidenceMode) fileTree(pizcoRepoPath) { include("es/wiyarmir/pizco/**") } else files())
  report.set(layout.buildDirectory.file("pizco-resolution.txt"))
}
```

(Match the Android file's exact registration shape for `componentLines`; it already has a working fold — copy it rather than the sketch above.)

- [ ] **Step 3: Minimal application and page**

`src/jsMain/resources/index.html`:

```html
<!doctype html>
<html lang="en">
<head><meta charset="utf-8"><title>Pizco browser example</title></head>
<body><main id="app"></main><script src="pizco-browser-example.js"></script></body>
</html>
```

`Main.kt` (replaced in Task 7; for now it proves the artifacts load in a browser):

```kotlin
package es.wiyarmir.pizco.example.browser

import es.wiyarmir.pizco.Pizco
import kotlinx.browser.document

fun main() {
  val root = document.getElementById("app") ?: return
  root.innerHTML = "<p data-testid=\"phase\">idle</p><p data-testid=\"version\">${Pizco.VERSION}</p>"
}
```

`PizcoArtifactTest.kt` (jsTest):

```kotlin
package es.wiyarmir.pizco.example.browser

import es.wiyarmir.pizco.Pizco
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.browser.window

class PizcoArtifactTest {
  @Test
  fun theFourModulesAreOnTheClasspathInABrowser() {
    assertEquals("0.1.0", Pizco.VERSION)
    assertTrue(RecipeCatalogues.V1.recipes.isNotEmpty())
    assertEquals("scripted", ScriptedModelAdapter(emptyList()).identity.id)
    assertTrue(js("typeof window.indexedDB") as String == "object")
    assertTrue(window.location.href.startsWith("http"))
  }
}
```

- [ ] **Step 4: Evidence-mode run**

```bash
repo=$(mktemp -d)
./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q
cd examples/browser && ./gradlew -PpizcoRepo="$repo" verifyPizcoResolution jsBrowserTest jsBrowserDistribution --rerun
cat build/pizco-resolution.txt
```

Expected: all three tasks execute; the report lists four `MODULE` lines per classpath with SHA-256 matches; `jsBrowserTest` PASS with the one test.

Also run without `-PpizcoRepo`: `./gradlew jsBrowserTest` must pass through `includeBuild`, and `./gradlew verifyPizcoResolution` must FAIL with the "configured without -PpizcoRepo" message.

- [ ] **Step 5: Verify the served distribution task and path (maintainer instruction)**

Run `./gradlew -PpizcoRepo="$repo" jsBrowserDistribution --rerun` and then `find build/dist -type f`. Record in the report the task name that assembles the distribution and the exact directory holding `index.html` and `pizco-browser-example.js`. If `jsBrowserDistribution` is not the assembling task on Kotlin 2.4.10, find the one that is (`./gradlew tasks --all | grep -i dist`) and use it in Tasks 8 and 10. Record the result as a ruling.

- [ ] **Step 6: Commit**

```bash
git add examples/browser
git commit -m "feat(browser): consumer build skeleton resolving the four published JS artifacts"
```

---

### Task 4: IndexedDB externals and the coroutine bridge

**Files:**
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbExternals.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDb.kt`
- Create: `examples/browser/src/jsTest/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbBridgeTest.kt`

**Interfaces:**
- Produces:
  - `suspend fun openDatabase(name: String, version: Int, upgrade: (IDBDatabase, IDBVersionChangeEvent) -> Unit): IDBDatabase`
  - `suspend fun <F, T> transaction(db: IDBDatabase, stores: Array<String>, mode: String, body: (IDBTransaction, Outcome<F, T>) -> Unit): Either<F, T>`
  - `class Outcome<F, T> { fun succeed(value: T); fun fail(value: F) }`
  - `class IndexedDbException(message: String, val errorName: String?, cause: Throwable? = null) : Exception`
  - `suspend fun deleteDatabase(name: String)`
  - `fun jsObject(vararg pairs: Pair<String, Any?>): dynamic` (omits pairs whose value is null)

- [ ] **Step 1: Externals**

`IndexedDbExternals.kt`:

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget

external interface IDBFactory {
  fun open(name: String, version: Int): IDBOpenDBRequest
  fun deleteDatabase(name: String): IDBOpenDBRequest
}

external interface IDBRequest : EventTarget {
  val result: dynamic
  val error: dynamic
  var onsuccess: ((Event) -> Unit)?
  var onerror: ((Event) -> Unit)?
}

external interface IDBOpenDBRequest : IDBRequest {
  var onupgradeneeded: ((IDBVersionChangeEvent) -> Unit)?
  var onblocked: ((Event) -> Unit)?
}

external interface IDBVersionChangeEvent : Event {
  val oldVersion: Int
  val newVersion: Int?
}

external interface IDBDatabase : EventTarget {
  val name: String
  val version: Int
  fun createObjectStore(name: String, options: dynamic = definedExternally): IDBObjectStore
  fun transaction(storeNames: Array<String>, mode: String): IDBTransaction
  fun close()
  var onversionchange: ((Event) -> Unit)?
}

external interface IDBTransaction : EventTarget {
  val error: dynamic
  fun objectStore(name: String): IDBObjectStore
  fun abort()
  var oncomplete: ((Event) -> Unit)?
  var onabort: ((Event) -> Unit)?
  var onerror: ((Event) -> Unit)?
}

external interface IDBObjectStore {
  fun get(key: dynamic): IDBRequest
  fun getAll(): IDBRequest
  fun put(value: dynamic): IDBRequest
  fun add(value: dynamic): IDBRequest
  fun index(name: String): IDBIndex
  fun createIndex(name: String, keyPath: String, options: dynamic = definedExternally): IDBIndex
}

external interface IDBIndex {
  fun get(key: dynamic): IDBRequest
}

val indexedDb: IDBFactory
  get() = js("window.indexedDB").unsafeCast<IDBFactory>()

/** A plain JS object from the non-null pairs; a null value leaves the property absent. */
fun jsObject(vararg pairs: Pair<String, Any?>): dynamic {
  val o = js("({})")
  for ((k, v) in pairs) if (v != null) o[k] = v
  return o
}
```

- [ ] **Step 2: Failing bridge tests**

`IndexedDbBridgeTest.kt`:

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class IndexedDbBridgeTest {
  private var counter = 0

  private suspend fun fresh(): IDBDatabase {
    val name = "bridge-${counter++}-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    return openDatabase(name, 1) { db, _ -> db.createObjectStore("kv", jsObject("keyPath" to "k")) }
  }

  @Test
  fun transactionCompletesWithRecordedResult() = runTest {
    val db = fresh()
    val r =
      transaction<Nothing, Int>(db, arrayOf("kv"), "readwrite") { tx, out ->
        val put = tx.objectStore("kv").put(jsObject("k" to "a", "v" to 1))
        put.onsuccess = { out.succeed(42) }
      }
    assertEquals(Either.Right(42), r)
    val read =
      transaction<Nothing, Int?>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result?.v as? Int) }
      }
    assertEquals(Either.Right(1), read)
  }

  @Test
  fun readOnlyTransactionWithoutWritesStillCompletes() = runTest {
    val db = fresh()
    val r =
      transaction<Nothing, String>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("missing")
        get.onsuccess = { out.succeed(if (get.result == undefined) "absent" else "present") }
      }
    assertEquals(Either.Right("absent"), r)
  }

  @Test
  fun deliberateAbortDeliversTheRecordedFailureAndWritesNothing() = runTest {
    val db = fresh()
    val r =
      transaction<String, Int>(db, arrayOf("kv"), "readwrite") { tx, out ->
        val put = tx.objectStore("kv").put(jsObject("k" to "a", "v" to 1))
        put.onsuccess = {
          out.fail("conflict")
          tx.abort()
        }
      }
    assertEquals(Either.Left("conflict"), r)
    val read =
      transaction<Nothing, Boolean>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result != undefined) }
      }
    assertEquals(Either.Right(false), read)
  }

  @Test
  fun aFailingRequestAbortsAsIndexedDbException() = runTest {
    val db = fresh()
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, out ->
          val store = tx.objectStore("kv")
          store.add(jsObject("k" to "dup"))
          val second = store.add(jsObject("k" to "dup"))
          second.onsuccess = { out.succeed(Unit) }
        }
      }
    assertEquals("ConstraintError", e.errorName)
  }

  @Test
  fun aThrowingCallbackAbortsAsIndexedDbException() = runTest {
    val db = fresh()
    assertFailsWith<IndexedDbException> {
      transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, _ ->
        val get = tx.objectStore("kv").get("x")
        get.onsuccess = { throw IllegalStateException("corrupt") }
      }
    }
  }

  @Test
  fun aThrowingBodyIsDeliveredAfterTheAbortEventAndWritesNothing() = runTest {
    val db = fresh()
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, _ ->
          tx.objectStore("kv").put(jsObject("k" to "a"))
          tx.objectStore("missing") // NotFoundError thrown synchronously after a request was issued
        }
      }
    assertEquals("NotFoundError", e.errorName)
    val read =
      transaction<Nothing, Boolean>(db, arrayOf("kv"), "readonly") { tx, out ->
        val get = tx.objectStore("kv").get("a")
        get.onsuccess = { out.succeed(get.result != undefined) }
      }
    assertEquals(Either.Right(false), read)
  }

  @Test
  fun missingResultOnCompleteIsIndexedDbException() = runTest {
    val db = fresh()
    assertFailsWith<IndexedDbException> {
      transaction<Nothing, Unit>(db, arrayOf("kv"), "readonly") { _, _ -> }
    }
  }

  @Test
  fun synchronousCreationFailureIsIndexedDbException() = runTest {
    val db = fresh()
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(db, arrayOf("no-such-store"), "readonly") { _, out -> out.succeed(Unit) }
      }
    assertEquals("NotFoundError", e.errorName)
  }

  @Test
  fun cancellationWhileSuspendedRethrowsCancellation() = runTest {
    val db = fresh()
    val job = async {
      transaction<Nothing, Unit>(db, arrayOf("kv"), "readwrite") { tx, out ->
        // A long chain: each success issues another put, so the transaction stays open.
        var n = 0
        fun next() {
          val put = tx.objectStore("kv").put(jsObject("k" to "k$n", "v" to n))
          put.onsuccess = { if (++n < 5000) next() else out.succeed(Unit) }
        }
        next()
      }
    }
    yield()
    job.cancel()
    assertFailsWith<CancellationException> { job.await() }
  }

  @Test
  fun cancellationAfterCompleteIsHarmless() = runTest {
    val db = fresh()
    val job = async {
      transaction<Nothing, Int>(db, arrayOf("kv"), "readwrite") { tx, out ->
        tx.objectStore("kv").put(jsObject("k" to "a")).onsuccess = { out.succeed(7) }
      }
    }
    assertEquals(Either.Right(7), job.await())
    job.cancel()
    assertTrue(job.isCompleted)
  }

  @Test
  fun versionChangeClosesTheOlderConnectionAndItsNextTransactionFails() = runTest {
    val name = "bridge-vc-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val first = openDatabase(name, 1) { db, _ -> db.createObjectStore("kv", jsObject("keyPath" to "k")) }
    var upgraded = false
    val second = openDatabase(name, 2) { db, _ -> upgraded = true; db.createObjectStore("other", jsObject("keyPath" to "k")) }
    assertTrue(upgraded)
    val e =
      assertFailsWith<IndexedDbException> {
        transaction<Nothing, Unit>(first, arrayOf("kv"), "readonly") { _, out -> out.succeed(Unit) }
      }
    assertEquals("InvalidStateError", e.errorName)
    second.close()
  }

  @Test
  fun openingAnOlderSchemaVersionIsVersionError() = runTest {
    val name = "bridge-ver-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    openDatabase(name, 2) { db, _ -> db.createObjectStore("kv", jsObject("keyPath" to "k")) }.close()
    val e = assertFailsWith<IndexedDbException> { openDatabase(name, 1) { _, _ -> } }
    assertEquals("VersionError", e.errorName)
  }
}
```

Run: `cd examples/browser && ./gradlew jsBrowserTest --tests '*IndexedDbBridgeTest*'`
Expected: FAIL to compile (`openDatabase`, `transaction` undefined).

- [ ] **Step 3: Bridge implementation**

`IndexedDb.kt`:

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** A DOM failure surfaced from IndexedDB; [errorName] is the `DOMException.name` when known. */
class IndexedDbException(message: String, val errorName: String?, cause: Throwable? = null) :
  Exception(message, cause)

/**
 * Filled by request callbacks inside a transaction; read only after the transaction terminates.
 * [succeed] records the value `complete` will deliver; [fail] records the deliberate outcome an
 * `abort` will deliver, and the callback that recorded it calls `tx.abort()` itself.
 */
class Outcome<F, T> {
  internal var result: T? = null
  internal var hasResult = false
  internal var failure: F? = null
  internal var hasFailure = false

  fun succeed(value: T) {
    result = value
    hasResult = true
  }

  fun fail(value: F) {
    failure = value
    hasFailure = true
  }
}

private fun errorName(error: dynamic): String? = (error?.name as? String)

private fun errorMessage(error: dynamic, fallback: String): String =
  (error?.message as? String) ?: fallback

/**
 * Runs [body] synchronously to issue the transaction's first requests; later requests are issued
 * from earlier requests' `onsuccess` callbacks. Nothing is delivered to the caller until the
 * transaction's `complete` or `abort` event. Cancellation of the caller aborts the transaction on
 * a best-effort basis and rethrows the cancellation; if `complete` had already fired the write
 * stands and the next read establishes it (spec §2.1).
 */
suspend fun <F, T> transaction(
  db: IDBDatabase,
  stores: Array<String>,
  mode: String,
  body: (IDBTransaction, Outcome<F, T>) -> Unit,
): Either<F, T> = suspendCancellableCoroutine { cont ->
  val tx =
    try {
      db.transaction(stores, mode)
    } catch (e: dynamic) {
      cont.resumeWithException(
        IndexedDbException(errorMessage(e, "transaction could not be created"), errorName(e))
      )
      return@suspendCancellableCoroutine
    }
  val outcome = Outcome<F, T>()
  var requestError: dynamic = null
  // A synchronous throw from `body` (a request that could not be issued) is recorded here and
  // delivered from `onabort`, so the caller still resumes only on a terminal transaction event.
  var setupFailure: Throwable? = null
  tx.onerror = { event -> requestError = event.target.asDynamic().error }
  tx.oncomplete = {
    if (cont.isActive) {
      if (outcome.hasResult) {
        @Suppress("UNCHECKED_CAST") cont.resume(Either.Right(outcome.result as T))
      } else {
        cont.resumeWithException(
          IndexedDbException("transaction completed without a recorded result", null)
        )
      }
    }
  }
  tx.onabort = {
    if (cont.isActive) {
      val setup = setupFailure
      if (outcome.hasFailure) {
        @Suppress("UNCHECKED_CAST") cont.resume(Either.Left(outcome.failure as F))
      } else if (setup != null) {
        cont.resumeWithException(
          IndexedDbException("request could not be issued: ${setup.message}", errorName(setup.asDynamic()), setup)
        )
      } else {
        val error = tx.error ?: requestError
        cont.resumeWithException(
          IndexedDbException(errorMessage(error, "transaction aborted"), errorName(error))
        )
      }
    }
  }
  cont.invokeOnCancellation { abortQuietly(tx) }
  try {
    body(tx, outcome)
  } catch (e: Throwable) {
    setupFailure = e
    if (!abortQuietly(tx) && cont.isActive) {
      // The transaction had already finished, so no abort event will come: deliver directly.
      cont.resumeWithException(IndexedDbException("request could not be issued: ${e.message}", null, e))
    }
  }
}

/** Aborts if the transaction is still live; false when it had already finished. */
private fun abortQuietly(tx: IDBTransaction): Boolean =
  try {
    tx.abort()
    true
  } catch (_: dynamic) {
    // InvalidStateError: the transaction already finished.
    false
  }

/**
 * Opens [name] at [version]. `blocked` is logged and the open stays pending; the delivered
 * connection closes itself on `versionchange`; if the caller was cancelled before delivery the
 * connection is closed on arrival. A `VersionError` (stored schema newer than [version]) is an
 * [IndexedDbException] with that name, which the stores map to `Io` (spec §2.2).
 */
suspend fun openDatabase(
  name: String,
  version: Int,
  upgrade: (IDBDatabase, IDBVersionChangeEvent) -> Unit,
): IDBDatabase = suspendCancellableCoroutine { cont ->
  val request =
    try {
      indexedDb.open(name, version)
    } catch (e: dynamic) {
      cont.resumeWithException(IndexedDbException(errorMessage(e, "open failed"), errorName(e)))
      return@suspendCancellableCoroutine
    }
  request.onblocked = { console.warn("indexeddb: open of '$name' is blocked by another connection") }
  request.onupgradeneeded = { event ->
    val db = request.result.unsafeCast<IDBDatabase>()
    upgrade(db, event)
  }
  request.onsuccess = {
    val db = request.result.unsafeCast<IDBDatabase>()
    db.onversionchange = { db.close() }
    if (cont.isActive) cont.resume(db) else db.close()
  }
  request.onerror = { event ->
    event.preventDefault()
    if (cont.isActive) {
      val error = request.error
      cont.resumeWithException(IndexedDbException(errorMessage(error, "open failed"), errorName(error)))
    }
  }
}

suspend fun deleteDatabase(name: String): Unit = suspendCancellableCoroutine { cont ->
  val request = indexedDb.deleteDatabase(name)
  request.onsuccess = { if (cont.isActive) cont.resume(Unit) }
  request.onblocked = { console.warn("indexeddb: delete of '$name' is blocked") }
  request.onerror = { if (cont.isActive) cont.resumeWithException(IndexedDbException("delete failed", errorName(request.error))) }
}
```

Notes for the implementer: `catch (e: dynamic)` is how Kotlin/JS catches a thrown DOMException (not a `Throwable`); if the compiler rejects it, catch `Throwable` and read `e.asDynamic()` — JS exceptions arrive wrapped. Verify with the `synchronousCreationFailureIsIndexedDbException` test and record the working shape. A `ConstraintError` on the second `add` fires `error` on the request and then `abort` on the transaction; `event.preventDefault()` is **not** called there, which is what lets the abort happen.

- [ ] **Step 4: Run bridge tests**

Run: `cd examples/browser && ./gradlew jsBrowserTest --rerun`
Expected: all `IndexedDbBridgeTest` cases PASS in headless Chrome.

- [ ] **Step 5: Commit**

```bash
git add examples/browser/src
git commit -m "feat(browser): IndexedDB externals and a callback-chained transaction bridge"
```

---

### Task 5: `IndexedDbSessionStore`

**Files:**
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/storage/PizcoDatabase.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbSessionStore.kt`
- Create: `examples/browser/src/jsTest/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbSessionStoreTest.kt`

**Interfaces:**
- Consumes: Task 4 bridge.
- Produces: `object PizcoDatabase { const val SESSIONS = "sessions"; const val PLANS = "plans"; const val LEDGER = "ledger"; const val KEY_INDEX = "idempotencyKey"; const val VERSION = 1; suspend fun open(name: String = "pizco"): IDBDatabase }`; `class IndexedDbSessionStore(db: IDBDatabase) : SessionStore`.

- [ ] **Step 1: Database definition**

```kotlin
package es.wiyarmir.pizco.example.browser.storage

object PizcoDatabase {
  const val SESSIONS = "sessions"
  const val PLANS = "plans"
  const val LEDGER = "ledger"
  const val KEY_INDEX = "idempotencyKey"
  const val VERSION = 1

  suspend fun open(name: String = "pizco"): IDBDatabase =
    openDatabase(name, VERSION) { db, _ ->
      db.createObjectStore(SESSIONS, jsObject("keyPath" to "id"))
      db.createObjectStore(PLANS, jsObject("keyPath" to "planId"))
      val ledger = db.createObjectStore(LEDGER, jsObject("keyPath" to "operationId"))
      ledger.createIndex(KEY_INDEX, KEY_INDEX, jsObject("unique" to true))
    }
}
```

- [ ] **Step 2: Failing store tests**

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import arrow.core.raise.either
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

class IndexedDbSessionStoreTest {
  private suspend fun fresh(): IDBDatabase {
    val name = "store-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    return PizcoDatabase.open(name)
  }

  private val id = SessionId("s-1")

  // The same minimal state the Android FileSessionStoreTest uses.
  private fun state(marker: String): SessionState =
    SessionState(sessionId = id, modelId = "scripted", transcript = listOf(Message.User(marker)))

  @Test
  fun createThenUpdateReturnsRevisionsAndReadsBack() = runTest {
    val store = IndexedDbSessionStore(fresh())
    val r1 = either { store.compareAndSet(id, null, state("a")) }
    assertEquals(1L, r1.getOrNull())
    val r2 = either { store.compareAndSet(id, 1L, state("b")) }
    assertEquals(2L, r2.getOrNull())
    val loaded = either { store.load(id) }.getOrNull()
    assertEquals(2L, loaded?.revision)
    assertEquals(state("b"), loaded?.value)
  }

  @Test
  fun staleRevisionIsConflictCarryingCurrent() = runTest {
    val store = IndexedDbSessionStore(fresh())
    either { store.compareAndSet(id, null, state("a")) }
    either { store.compareAndSet(id, 1L, state("b")) }
    val r = either { store.compareAndSet(id, 1L, state("c")) }
    val conflict = assertIs<StoreFailure.Conflict>(r.leftOrNull())
    assertEquals(Versioned(2L, state("b")), conflict.current)
    assertEquals(state("b"), either { store.load(id) }.getOrNull()?.value)
  }

  @Test
  fun createWhenPresentIsConflict() = runTest {
    val store = IndexedDbSessionStore(fresh())
    either { store.compareAndSet(id, null, state("a")) }
    val r = either { store.compareAndSet(id, null, state("b")) }
    assertIs<StoreFailure.Conflict>(r.leftOrNull())
  }

  @Test
  fun updateOfMissingIsConflictWithNullCurrent() = runTest {
    val store = IndexedDbSessionStore(fresh())
    val r = either { store.compareAndSet(id, 3L, state("a")) }
    assertEquals(StoreFailure.Conflict(null), r.leftOrNull())
  }

  @Test
  fun loadOfMissingIsNull() = runTest {
    assertNull(either { IndexedDbSessionStore(fresh()).load(id) }.getOrNull())
  }

  @Test
  fun formatVersionMismatchIsIncompatibleFormat() = runTest {
    val db = fresh()
    transaction<Nothing, Unit>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
      tx.objectStore(PizcoDatabase.SESSIONS)
        .put(jsObject("id" to id.value, "revision" to 1, "state" to "{\"formatVersion\":99}"))
        .onsuccess = { out.succeed(Unit) }
    }
    val r = either { IndexedDbSessionStore(db).load(id) }
    assertEquals(StoreFailure.IncompatibleFormat(99, SESSION_FORMAT_VERSION), r.leftOrNull())
  }

  @Test
  fun corruptRecordIsIo() = runTest {
    val db = fresh()
    transaction<Nothing, Unit>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
      tx.objectStore(PizcoDatabase.SESSIONS)
        .put(jsObject("id" to id.value, "revision" to 1, "state" to "not json"))
        .onsuccess = { out.succeed(Unit) }
    }
    assertIs<StoreFailure.Io>(either { IndexedDbSessionStore(db).load(id) }.leftOrNull())
  }

  @Test
  fun closedConnectionIsIo() = runTest {
    val db = fresh()
    db.close()
    assertIs<StoreFailure.Io>(either { IndexedDbSessionStore(db).load(id) }.leftOrNull())
  }

  @Test
  fun cancelledWriteLeavesEitherOldOrNewRevisionNeverTorn() = runTest {
    val db = fresh()
    val store = IndexedDbSessionStore(db)
    either { store.compareAndSet(id, null, state("a")) }
    val job = async { either { store.compareAndSet(id, 1L, state("b")) } }
    yield()
    job.cancel()
    try { job.await() } catch (_: CancellationException) {}
    val loaded = either { store.load(id) }.getOrNull()!!
    val ok = (loaded.revision == 1L && loaded.value == state("a")) || (loaded.revision == 2L && loaded.value == state("b"))
    assertEquals(true, ok, "loaded $loaded")
  }

  @Test
  fun twoStoresOnTwoConnectionsSeeOneWinner() = runTest {
    val name = "store-race-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val a = IndexedDbSessionStore(PizcoDatabase.open(name))
    val b = IndexedDbSessionStore(PizcoDatabase.open(name))
    either { a.compareAndSet(id, null, state("base")) }
    val ra = async { either { a.compareAndSet(id, 1L, state("A")) } }
    val rb = async { either { b.compareAndSet(id, 1L, state("B")) } }
    val results = listOf(ra.await(), rb.await())
    assertEquals(1, results.count { it.isRight() })
    assertEquals(1, results.count { it.leftOrNull() is StoreFailure.Conflict })
    assertEquals(2L, either { a.load(id) }.getOrNull()?.revision)
  }
}
```

Add `import es.wiyarmir.pizco.Message` (read `pizco-core/.../Messages.kt` for the exact package of `Message.User`).

- [ ] **Step 3: Implement the store**

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.catch
import arrow.core.raise.context.raise
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SESSION_FORMAT_VERSION
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Sessions in the `sessions` store: `{ id, revision, state }`, state is PizcoJson text. */
class IndexedDbSessionStore(private val db: IDBDatabase) : SessionStore {

  private class Stale(val raw: dynamic)

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? {
    val raw =
      io {
        transaction<Nothing, dynamic>(db, arrayOf(PizcoDatabase.SESSIONS), "readonly") { tx, out ->
          val get = tx.objectStore(PizcoDatabase.SESSIONS).get(id.value)
          get.onsuccess = { out.succeed(get.result ?: null) }
        }
      }
        .getOrNull()
    if (raw == null || raw == undefined) return null
    return Versioned((raw.revision as Number).toLong(), decode(raw.state as String))
  }

  context(_: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    val encoded = PizcoJson.encodeToString(SessionState.serializer(), state)
    val result =
      io {
        transaction<Stale, Long>(db, arrayOf(PizcoDatabase.SESSIONS), "readwrite") { tx, out ->
          val store = tx.objectStore(PizcoDatabase.SESSIONS)
          val get = store.get(id.value)
          get.onsuccess = {
            val current = get.result
            val present = current != undefined && current != null
            val currentRevision = if (present) (current.revision as Number).toLong() else null
            val conflict =
              if (expectedRevision == null) present else currentRevision != expectedRevision
            if (conflict) {
              out.fail(Stale(if (present) current else null))
              tx.abort()
            } else {
              val newRevision = (currentRevision ?: 0L) + 1
              store.put(jsObject("id" to id.value, "revision" to newRevision.toInt(), "state" to encoded))
              out.succeed(newRevision)
            }
          }
        }
      }
    return when (result) {
      is Either.Right -> result.value
      is Either.Left -> {
        val raw = result.value.raw
        val current =
          if (raw == null) null
          else Versioned((raw.revision as Number).toLong(), decode(raw.state as String))
        raise(StoreFailure.Conflict(current))
      }
    }
  }

  context(_: Raise<StoreFailure>)
  private suspend fun <T> io(block: suspend () -> T): T =
    catch({ block() }) { e: IndexedDbException ->
      raise(StoreFailure.Io(e.message ?: "indexeddb failure", e))
    }

  context(_: Raise<StoreFailure>)
  private fun decode(json: String): SessionState =
    catch({
      val element = PizcoJson.parseToJsonElement(json).jsonObject
      val formatVersion =
        element["formatVersion"]?.jsonPrimitive?.intOrNull ?: SESSION_FORMAT_VERSION
      if (formatVersion != SESSION_FORMAT_VERSION) {
        raise(StoreFailure.IncompatibleFormat(formatVersion, SESSION_FORMAT_VERSION))
      }
      PizcoJson.decodeFromJsonElement(SessionState.serializer(), element)
    }) { e ->
      raise(StoreFailure.Io("corrupt session state", e))
    }
}
```

Revision is stored as a JS number (`toInt()` is fine below 2^31 and the test asserts round-trip); `Stale` carries the raw record so decoding, which may raise `IncompatibleFormat`, happens outside the callback. `arrow.core.raise.catch` with a typed lambda parameter catches only `IndexedDbException`; a `CancellationException` passes through.

- [ ] **Step 4: Run**

Run: `cd examples/browser && ./gradlew jsBrowserTest --rerun`
Expected: all `IndexedDbSessionStoreTest` PASS.

- [ ] **Step 5: Commit**

```bash
git add examples/browser/src
git commit -m "feat(browser): IndexedDB session store with compare-and-set in one transaction"
```

---

### Task 6: `IndexedDbPlanRepository` with replay

**Files:**
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbPlanRepository.kt`
- Create: `examples/browser/src/jsTest/kotlin/es/wiyarmir/pizco/example/browser/storage/IndexedDbPlanRepositoryTest.kt`

**Interfaces:**
- Consumes: Task 1's `matches`, `SaveConflict.IdempotencyKeyReused`; Task 4/5.
- Produces: `class IndexedDbPlanRepository(db: IDBDatabase) : PlanRepository`; throws `IndexedDbException` for storage failures (the tool boundary turns an exception into `ToolFailure.Uncertain` through core's existing handling of a throwing WRITE).

- [ ] **Step 1: Failing tests (the Task 1 contract, duplicated here because commonTest is not published)**

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.SaveConflict
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class IndexedDbPlanRepositoryTest {
  private val ids = listOf(RecipeId("veg-chickpea-curry"))
  private fun op(base: Int = 0, servings: Int = 2) = SaveOperation("week-1", base, servings, ids)

  private suspend fun fresh(): IndexedDbPlanRepository {
    val name = "repo-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    return IndexedDbPlanRepository(PizcoDatabase.open(name))
  }

  @Test fun createAtBaseZero() = runTest {
    val r = fresh()
    val c = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), null, 1L)).value
    assertEquals("week-1@1", c.operationId)
    assertEquals(Plan("week-1", 2, ids, 1), r.get("week-1"))
    assertEquals(listOf(c), r.ledger())
  }

  @Test fun staleBaseIsConflictAndWritesNothing() = runTest {
    val r = fresh()
    r.commit(op(), null, 1L)
    val c = r.commit(op(base = 0), null, 2L)
    assertEquals(SaveConflict.RevisionMismatch("week-1", 1, 0), assertIs<Either.Left<SaveConflict>>(c).value)
    assertEquals(1, r.ledger().size)
  }

  @Test fun sameKeyIdenticalOpReplays() = runTest {
    val r = fresh()
    val a = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), "k-1", 1L)).value
    val b = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), "k-1", 2L)).value
    assertEquals(a, b)
    assertEquals(1, r.ledger().size)
  }

  @Test fun sameKeyDifferentOpIsRejected() = runTest {
    val r = fresh()
    val a = assertIs<Either.Right<CommittedOperation>>(r.commit(op(), "k-1", 1L)).value
    val c = r.commit(op(servings = 4), "k-1", 2L)
    assertEquals(SaveConflict.IdempotencyKeyReused("k-1", a), assertIs<Either.Left<SaveConflict>>(c).value)
    assertEquals(1, r.ledger().size)
    assertEquals(Plan("week-1", 2, ids, 1), r.get("week-1"))
  }

  @Test fun nullKeyNeverReplaysAndIsNotIndexed() = runTest {
    val r = fresh()
    r.commit(op(), null, 1L)
    val c = r.commit(op(), null, 2L)
    assertIs<SaveConflict.RevisionMismatch>(assertIs<Either.Left<SaveConflict>>(c).value)
    assertNull(r.ledger().single().idempotencyKey)
  }

  @Test fun concurrentSameKeyCommitsWriteOnce() = runTest {
    val r = fresh()
    val results = (1..8).map { async { r.commit(op(), "k-1", it.toLong()) } }.awaitAll()
    assertEquals(1, results.map { assertIs<Either.Right<CommittedOperation>>(it).value }.distinct().size)
    assertEquals(1, r.ledger().size)
  }

  @Test fun listAndLedgerSurviveReopen() = runTest {
    val name = "repo-reopen-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val first = IndexedDbPlanRepository(PizcoDatabase.open(name))
    first.commit(op(), "k-1", 1L)
    val second = IndexedDbPlanRepository(PizcoDatabase.open(name))
    assertEquals(1, second.list().size)
    assertEquals("k-1", second.ledger().single().idempotencyKey)
  }
}
```

- [ ] **Step 2: Implementation**

```kotlin
package es.wiyarmir.pizco.example.browser.storage

import arrow.core.Either
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.Plan
import es.wiyarmir.pizco.examples.dinner.PlanRepository
import es.wiyarmir.pizco.examples.dinner.SaveConflict
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.examples.dinner.matches

/**
 * Plans in `plans` as `{ planId, json }`, ledger entries in `ledger` as
 * `{ operationId, idempotencyKey?, json }` with a unique index on the key property, which is
 * absent for a null key (spec §2, §2.4). Every commit is one readwrite transaction over both.
 */
class IndexedDbPlanRepository(private val db: IDBDatabase) : PlanRepository {

  private fun decodePlan(raw: dynamic): Plan =
    PizcoJson.decodeFromString(Plan.serializer(), raw.json as String)

  private fun decodeEntry(raw: dynamic): CommittedOperation =
    PizcoJson.decodeFromString(CommittedOperation.serializer(), raw.json as String)

  override suspend fun get(planId: String): Plan? =
    transaction<Nothing, Plan?>(db, arrayOf(PizcoDatabase.PLANS), "readonly") { tx, out ->
        val get = tx.objectStore(PizcoDatabase.PLANS).get(planId)
        get.onsuccess = { out.succeed(if (get.result == undefined) null else decodePlan(get.result)) }
      }
      .getOrNull()

  override suspend fun list(): List<Plan> =
    transaction<Nothing, List<Plan>>(db, arrayOf(PizcoDatabase.PLANS), "readonly") { tx, out ->
        val all = tx.objectStore(PizcoDatabase.PLANS).getAll()
        all.onsuccess = { out.succeed((all.result as Array<dynamic>).map(::decodePlan)) }
      }
      .getOrNull()!!

  override suspend fun ledger(): List<CommittedOperation> =
    transaction<Nothing, List<CommittedOperation>>(db, arrayOf(PizcoDatabase.LEDGER), "readonly") { tx, out ->
        val all = tx.objectStore(PizcoDatabase.LEDGER).getAll()
        all.onsuccess = {
          out.succeed((all.result as Array<dynamic>).map(::decodeEntry).sortedBy { it.committedAtMillis })
        }
      }
      .getOrNull()!!

  override suspend fun commit(
    op: SaveOperation,
    idempotencyKey: String?,
    nowMillis: Long,
  ): Either<SaveConflict, CommittedOperation> {
    val entry =
      CommittedOperation(op.operationId, op.planId, op.revision, op.servings, op.recipeIds.toList(), idempotencyKey, nowMillis)
    val newPlan = Plan(op.planId, op.servings, op.recipeIds.toList(), op.revision)
    val entryJson = PizcoJson.encodeToString(CommittedOperation.serializer(), entry)
    val planJson = PizcoJson.encodeToString(Plan.serializer(), newPlan)
    return transaction(db, arrayOf(PizcoDatabase.PLANS, PizcoDatabase.LEDGER), "readwrite") { tx, out ->
      val plans = tx.objectStore(PizcoDatabase.PLANS)
      val ledger = tx.objectStore(PizcoDatabase.LEDGER)
      fun checkRevisionAndWrite() {
        val get = plans.get(op.planId)
        get.onsuccess = {
          val current = if (get.result == undefined) null else decodePlan(get.result).revision
          if ((current ?: 0) != op.baseRevision) {
            out.fail(SaveConflict.RevisionMismatch(op.planId, current, op.baseRevision))
            tx.abort()
          } else {
            plans.put(jsObject("planId" to op.planId, "json" to planJson))
            val add = ledger.add(jsObject("operationId" to op.operationId, "idempotencyKey" to idempotencyKey, "json" to entryJson))
            add.onsuccess = { out.succeed(entry) }
          }
        }
      }
      if (idempotencyKey == null) {
        checkRevisionAndWrite()
      } else {
        val lookup = ledger.index(PizcoDatabase.KEY_INDEX).get(idempotencyKey)
        lookup.onsuccess = {
          if (lookup.result == undefined) {
            checkRevisionAndWrite()
          } else {
            val original = decodeEntry(lookup.result)
            if (original.matches(op)) {
              out.succeed(original)
            } else {
              out.fail(SaveConflict.IdempotencyKeyReused(idempotencyKey, original))
              tx.abort()
            }
          }
        }
      }
    }
  }
}
```

`jsObject` drops the `idempotencyKey` pair when null, so the unique index never sees a null key. Two concurrent same-key commits serialise on the readwrite transaction; the second finds the entry and replays.

- [ ] **Step 3: Run**

Run: `cd examples/browser && ./gradlew jsBrowserTest --rerun`
Expected: all `IndexedDbPlanRepositoryTest` PASS (plus earlier suites).

- [ ] **Step 4: Commit**

```bash
git add examples/browser/src
git commit -m "feat(browser): IndexedDB plan repository with idempotency-key replay"
```

---

### Task 7: `BrowserSessionOwner`, UI, config, test hook and the `afterCommit` gate

**Files:**
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/session/BrowserSessionOwner.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/session/UiState.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/ui/Renderer.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/config/Config.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/config/Adapters.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/testing/TestHook.kt`
- Create: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/testing/GatedTools.kt`
- Modify: `examples/browser/src/jsMain/kotlin/es/wiyarmir/pizco/example/browser/Main.kt`
- Modify: `examples/browser/src/jsMain/resources/index.html`
- Create: `examples/browser/src/jsTest/kotlin/es/wiyarmir/pizco/example/browser/session/BrowserSessionOwnerTest.kt`

**Interfaces:**
- Consumes: `Session`, `SessionConfig`, `RunResult`, `RecoveryResolution`, `ConfirmationDecision`, `DinnerTools.registry`, `DinnerService`, `ToolDecorator`, `ScriptedModelAdapter`, `OpenAiChatAdapter`, `OpenAiChatConfig`, `HttpClient(Js)`; Tasks 5–6.
- Produces:
  - `class BrowserSessionOwner(scope: CoroutineScope, store: SessionStore, repository: PlanRepository, adapter: ModelAdapter, sessionId: SessionId, decorator: ToolDecorator, onState: (UiState) -> Unit)` with `fun open(): Job`, `fun send(text: String): Admission`, `fun answer(text: String): Admission`, `fun approve(): Admission`, `fun reject(): Admission`, `fun recoverFromLedger(): Admission`, `fun recreate(): Admission`, `suspend fun cancel()`, `val state: UiState`, `val session: Session`.
  - `enum class Admission { Started, Busy }`
  - `data class UiState(phase: String, detail: String, revision: Long?, streamed: String, ledgerSize: Int, planRevision: Int?, busyRefusals: Int, pendingActionKey: ActionKey?, pendingQuestion: String?, lastResultCode: String?, ready: String?)` — `phase` ∈ `idle, opening, running, cancelling, completed, awaiting_input, awaiting_confirmation, recovery_required, cancelled, failed, closed`.
  - DOM `data-testid`s: `phase`, `detail`, `revision`, `streamed`, `ledger`, `plan-revision`, `busy-refusals`, `last-result`, `prompt`, `send`, `cancel`, `recreate`, `answer-text`, `answer`, `approve`, `reject`, `recover`, `api-key`, `remember-key`, `hook-result`, `hook-read`; root `<main data-ready="…">`.
  - Query parameters: `baseUrl`, `model`, `adapter=scripted|http`, `script=<name>`, `session=<id>`, `gate=afterCommit`, `db=<name>`.
  - `window.postMessage` commands (see the ruling in Step 4): `{type:"cas", marker}`, `{type:"commit", key, planId, baseRevision, servings, recipeIds}`; results in `hook-result` as JSON text; `hook-read` holds the last loaded revision; `marker` shows the last `marker:` transcript message.

- [ ] **Step 1: Failing owner tests (scripted adapter, in-memory store from core)**

```kotlin
package es.wiyarmir.pizco.example.browser.session

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class BrowserSessionOwnerTest {
  private val saveCall =
    ActionRequest(
      ActionId("call-1"),
      "save_plan",
      buildJsonObject {
        put("planId", JsonPrimitive("week-1"))
        put("baseRevision", JsonPrimitive(0))
        put("servings", JsonPrimitive(2))
        put("recipeIds", JsonArray(listOf(JsonPrimitive("veg-chickpea-curry"))))
      },
    )

  private fun owner(
    steps: List<ScriptedStep>,
    repository: InMemoryPlanRepository = InMemoryPlanRepository(),
    store: InMemorySessionStore = InMemorySessionStore(),
    decorator: ToolDecorator = PassThrough,
  ): BrowserSessionOwner =
    BrowserSessionOwner(
      scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
      store = store,
      repository = repository,
      adapter = ScriptedModelAdapter(steps),
      sessionId = SessionId("t"),
      decorator = decorator,
      onState = {},
    )

  private suspend fun BrowserSessionOwner.awaitPhase(vararg phases: String) {
    while (state.phase !in phases) yield()
  }

  @Test
  fun aSaveRunCommitsOnceAndReportsCompleted() = runTest {
    val repository = InMemoryPlanRepository()
    val o = owner(listOf(
      ScriptedStep.Respond(ModelResponse("", listOf(saveCall), FinishReason.TOOL_CALLS)),
      ScriptedStep.Respond(ModelResponse("Saved.", emptyList(), FinishReason.STOP), deltas = listOf("Sav", "ed.")),
    ), repository)
    o.open().join()
    assertEquals(Admission.Started, o.send("save it"))
    o.awaitPhase("completed")
    assertEquals(1, repository.ledger().size)
    assertEquals(1, repository.get("week-1")?.revision)
    assertEquals("Saved.", o.state.streamed)
    assertEquals(1, o.state.ledgerSize)
  }

  @Test
  fun secondSendWhileRunningIsBusyAndNeverReachesCore() = runTest {
    val o = owner(listOf(ScriptedStep.Hang))
    o.open().join()
    o.send("one")
    o.awaitPhase("running")
    assertEquals(Admission.Busy, o.send("two"))
    assertEquals(1, o.state.busyRefusals)
    o.cancel()
    o.awaitPhase("cancelled")
  }

  @Test
  fun admissionStaysClosedUntilCancelledJobTerminates() = runTest {
    val o = owner(listOf(ScriptedStep.Hang, ScriptedStep.Respond(ModelResponse("ok", emptyList(), FinishReason.STOP))))
    o.open().join()
    o.send("one")
    o.awaitPhase("running")
    val cancel = kotlinx.coroutines.async { o.cancel() }
    // Between cancel() and termination the slot is still held.
    assertEquals(Admission.Busy, o.send("two"))
    cancel.await()
    o.awaitPhase("cancelled")
    assertEquals(Admission.Started, o.send("three"))
    o.awaitPhase("completed")
  }

  @Test
  fun recreateReplacesOnlyTheSessionAndReopensTheRevision() = runTest {
    val o = owner(listOf(ScriptedStep.Respond(ModelResponse("hi", emptyList(), FinishReason.STOP))))
    o.open().join()
    o.send("x"); o.awaitPhase("completed")
    val before = o.session
    val revision = o.state.revision
    assertEquals(Admission.Started, o.recreate())
    o.awaitPhase("idle")
    assertEquals(false, before === o.session)
    assertEquals(revision, o.state.revision)
  }

  @Test
  fun recoverFromLedgerResolvesAnUnresolvedWriteWithoutASecondCommit() = runTest {
    // A run whose tool committed but whose result was never persisted: the afterCommit gate holds
    // save_plan after its commit; the owner is abandoned like a lost tab (cancelled, not joined);
    // a fresh owner over the same store and repository must report recovery_required and resolve
    // it from the ledger with exactly one durable effect.
    val store = InMemorySessionStore()
    val repository = InMemoryPlanRepository()
    val held =
      owner(
        listOf(ScriptedStep.Respond(ModelResponse("", listOf(saveCall), FinishReason.TOOL_CALLS))),
        repository,
        store,
        AfterCommitGate {},
      )
    held.open().join()
    held.send("save it")
    while (repository.ledger().isEmpty()) yield()
    held.cancelWithoutJoin()
    val fresh =
      owner(
        listOf(ScriptedStep.Respond(ModelResponse("Done.", emptyList(), FinishReason.STOP))),
        repository,
        store,
      )
    fresh.open().join()
    assertEquals("recovery_required", fresh.state.phase)
    assertEquals(Admission.Started, fresh.recoverFromLedger())
    fresh.awaitPhase("completed")
    assertEquals(1, repository.ledger().size)
    assertEquals(1, repository.get("week-1")?.revision)
  }

  @Test
  fun cancellationOverIndexedDbStoresPublishesCancelledAndRefreshesTheDomain() = runTest {
    // The real browser stores: a suspension inside the cancelled coroutine would throw again, so
    // the owner must publish "cancelled" before any store access and refresh under NonCancellable.
    val name = "owner-cancel-${kotlin.random.Random.nextInt()}"
    deleteDatabase(name)
    val db = PizcoDatabase.open(name)
    val repository = IndexedDbPlanRepository(db)
    repository.commit(SaveOperation("week-1", 0, 2, listOf(RecipeId("veg-chickpea-curry"))), null, 1L)
    val o =
      BrowserSessionOwner(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        IndexedDbSessionStore(db),
        repository,
        ScriptedModelAdapter(listOf(ScriptedStep.Hang, ScriptedStep.Respond(ModelResponse("ok", emptyList(), FinishReason.STOP)))),
        SessionId("t"),
        PassThrough,
      ) {}
    o.open().join()
    o.send("one")
    o.awaitPhase("running")
    o.cancel()
    assertEquals("cancelled", o.state.phase)
    assertEquals(1, o.state.ledgerSize)
    assertEquals(Admission.Started, o.send("two"))
    o.awaitPhase("completed")
  }
}
```

`PassThrough` and `AfterCommitGate` are defined in Step 4 (`GatedTools.kt`); the test file imports them from `es.wiyarmir.pizco.example.browser.testing`. A cancelled held owner's tool is cancelled at `release.await()` after the commit; core records the WRITE as unresolved, and the fresh `open()` reports `recovery_required` from its normalisation. If core instead reports it through the first `send`, read `Session.open`'s normalisation and assert the real phase; the ledger and plan assertions are the point.

Run: `cd examples/browser && ./gradlew jsBrowserTest --tests '*BrowserSessionOwnerTest*'`
Expected: compile FAIL.

- [ ] **Step 2: `UiState`**

```kotlin
package es.wiyarmir.pizco.example.browser.session

import es.wiyarmir.pizco.ActionKey

data class UiState(
  val phase: String = "idle",
  val detail: String = "",
  val revision: Long? = null,
  val streamed: String = "",
  val ledgerSize: Int = 0,
  val planRevision: Int? = null,
  val busyRefusals: Int = 0,
  val pendingActionKey: ActionKey? = null,
  /** "recover" (active run, `Session.recover`), "reconcile" (archived record, `Session.reconcile`) or "confirm". */
  val pendingKind: String? = null,
  val pendingQuestion: String? = null,
  val lastResultCode: String? = null,
  /** Published to `data-ready`; "checkpointed" after open, "committed" from the afterCommit gate. */
  val ready: String? = null,
)

enum class Admission { Started, Busy }
```

- [ ] **Step 3: The owner**

```kotlin
package es.wiyarmir.pizco.example.browser.session

import arrow.core.Either
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.PlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SavedPlan
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.PizcoJson
import kotlin.js.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One admitted operation at a time (spec §3). The slot is a plain field: the browser's event loop
 * is single-threaded, so the check-and-set below cannot interleave with another admission.
 * Cancellation is cooperative — `cancel()` joins the job and the slot stays occupied until it
 * terminates; no deadline is claimed. Recreation replaces only the [Session].
 */
class BrowserSessionOwner(
  private val scope: CoroutineScope,
  private val store: SessionStore,
  private val repository: PlanRepository,
  private val adapter: ModelAdapter,
  private val sessionId: SessionId,
  decorator: ToolDecorator,
  private val onState: (UiState) -> Unit,
) {
  private val clock = EpochClock { Date.now().toLong() }
  private val service = DinnerService(RecipeCatalogues.V1, repository)
  private val tools = DinnerTools.registry(service, clock, decorator)

  var state: UiState = UiState()
    private set

  var session: Session = newSession()
    private set

  private var active: Job? = null

  private fun newSession() =
    Session(sessionId, SessionConfig(adapter = adapter, tools = tools, instructions = DinnerInstructions.SYSTEM, store = store, epochClock = clock))

  private fun publish(transform: UiState.() -> UiState) {
    state = state.transform()
    onState(state)
  }

  private val sink = EventSink { event ->
    when (event) {
      is RunEvent.TextDelta -> publish { copy(streamed = streamed + event.text) }
      else -> {}
    }
  }

  /** The first open; not admitted (it would refuse the first send), but every operation joins it. */
  fun open(): Job {
    publish { copy(phase = "opening") }
    val job = scope.launch { openSession() }
    opening = job
    return job
  }

  private var opening: Job? = null

  /**
   * What a reopened state is waiting for. An active run in RECOVERY_REQUIRED is resolved with
   * [Session.recover]; an active run awaiting confirmation keeps that phase; an unresolved WRITE
   * archived in `completedActions` (a run that already finished) is resolved with
   * [Session.reconcile]. The three are different APIs and are never conflated.
   */
  private sealed interface Pending {
    val key: ActionKey
    val record: ActionRecord?

    data class Recover(override val key: ActionKey, override val record: ActionRecord?) : Pending

    data class Confirm(override val key: ActionKey) : Pending {
      override val record: ActionRecord? get() = null
    }

    data class Reconcile(override val key: ActionKey, override val record: ActionRecord) : Pending
  }

  private fun pendingOf(state: SessionState): Pending? {
    val run = state.activeRun
    if (run != null) {
      when (run.phase) {
        RunPhase.RECOVERY_REQUIRED ->
          run.recoveryActionKey?.let { key -> return Pending.Recover(key, run.actions.lastOrNull { it.key == key }) }
        RunPhase.AWAITING_CONFIRMATION ->
          run.pendingConfirmation?.let { return Pending.Confirm(it.actionKey) }
        else -> {}
      }
    }
    state.completedActions
      .lastOrNull { it.status is ActionStatus.Started || it.status is ActionStatus.Uncertain }
      ?.let { return Pending.Reconcile(it.key, it) }
    return null
  }

  private fun phaseOf(pending: Pending?): String =
    when (pending) {
      null -> "idle"
      is Pending.Recover -> "recovery_required"
      is Pending.Confirm -> "awaiting_confirmation"
      is Pending.Reconcile -> "reconcile_required"
    }

  private suspend fun openSession() {
    when (val opened = session.open()) {
      is Either.Left -> publish { copy(phase = "failed", detail = "store: ${opened.value}", lastResultCode = "store_error") }
      is Either.Right -> {
        val snapshot = opened.value
        val pending = pendingOf(snapshot.state)
        refreshDomain()
        publish {
          copy(
            phase = phaseOf(pending),
            revision = snapshot.revision,
            pendingActionKey = pending?.key,
            pendingKind = pending?.let { it::class.simpleName!!.lowercase() },
            ready = "checkpointed",
          )
        }
      }
    }
  }

  private suspend fun refreshDomain() {
    val ledger = repository.ledger()
    val plan = repository.get("week-1")
    publish { copy(ledgerSize = ledger.size, planRevision = plan?.revision) }
  }

  fun send(text: String): Admission = admit { session.send(text, sink) }

  fun answer(text: String): Admission = admit { session.send(text, sink) }

  fun approve(): Admission {
    val key = state.pendingActionKey ?: return Admission.Busy
    return admit { session.resume(ConfirmationDecision.Approve(key), sink) }
  }

  fun reject(): Admission {
    val key = state.pendingActionKey ?: return Admission.Busy
    return admit { session.resume(ConfirmationDecision.Reject(key), sink) }
  }

  /**
   * Resolves the pending WRITE from durable evidence: the ledger entry under the record's
   * idempotency key proves the commit; its absence proves nothing happened. An active run is
   * resolved with [Session.recover] and continues; an archived record is resolved with
   * [Session.reconcile], which touches no transcript and starts no run.
   */
  fun recoverFromLedger(): Admission {
    val state = session.snapshots.value?.state ?: return Admission.Busy
    val pending = pendingOf(state) ?: return Admission.Busy
    suspend fun resolution(): RecoveryResolution {
      val record = pending.record
      val entry = record?.let { r -> repository.ledger().firstOrNull { it.idempotencyKey == r.idempotencyKey } }
      return if (entry != null) {
        RecoveryResolution.Succeeded(PizcoJson.encodeToJsonElement(SavedPlan.serializer(), SavedPlan(entry.planId, entry.revision, entry.recipeIds.size)))
      } else {
        RecoveryResolution.DidNotHappen("no ledger entry for ${record?.idempotencyKey}")
      }
    }
    return when (pending) {
      is Pending.Recover -> admit { session.recover(pending.key, resolution(), sink) }
      is Pending.Reconcile ->
        admitUnit {
          when (val r = session.reconcile(pending.key, resolution())) {
            is Either.Left -> publish { copy(phase = "failed", detail = "reconcile: ${r.value}", lastResultCode = "reconcile_failed") }
            is Either.Right -> {
              refreshDomain()
              publish { copy(phase = "idle", revision = r.value.revision, pendingActionKey = null, pendingKind = null) }
            }
          }
        }
      is Pending.Confirm -> Admission.Busy
    }
  }

  fun recreate(): Admission =
    admitUnit {
      session = newSession()
      publish { copy(streamed = "", pendingActionKey = null, pendingQuestion = null) }
      openSession()
    }

  suspend fun cancel() {
    val job = active ?: return
    publish { copy(phase = "cancelling") }
    job.cancelAndJoin()
  }

  private fun admit(block: suspend () -> RunResult): Admission = admitUnit { runOperation(block) }

  private fun admitUnit(block: suspend () -> Unit): Admission {
    if (active != null) {
      publish { copy(busyRefusals = busyRefusals + 1) }
      return Admission.Busy
    }
    val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
      opening?.join()
      block()
    }
    active = job
    job.invokeOnCompletion { if (active === job) active = null }
    job.start()
    return Admission.Started
  }

  private suspend fun runOperation(block: suspend () -> RunResult) {
    publish { copy(phase = "running", streamed = "", lastResultCode = null, pendingQuestion = null) }
    val result =
      try {
        block()
      } catch (e: CancellationException) {
        // Termination is published first and without suspending: the coroutine is already
        // cancelled, so any suspension here (an IndexedDB read included) throws again and would
        // leave the UI at "cancelling". The domain refresh is best-effort under NonCancellable.
        publish { copy(phase = "cancelled", revision = session.snapshots.value?.revision ?: revision, lastResultCode = "cancelled") }
        withContext(NonCancellable) {
          try {
            refreshDomain()
          } catch (refresh: Throwable) {
            if (refresh is CancellationException) throw refresh
            console.warn("domain refresh after cancellation failed: $refresh")
          }
        }
        throw e
      }
    refreshDomain()
    val revision = session.snapshots.value?.revision
    publish {
      when (result) {
        is RunResult.Completed -> copy(phase = "completed", detail = result.text, revision = revision, lastResultCode = "completed", pendingActionKey = null, pendingKind = null)
        is RunResult.AwaitingInput -> copy(phase = "awaiting_input", pendingQuestion = result.question, revision = revision, lastResultCode = "awaiting_input")
        is RunResult.AwaitingConfirmation -> copy(phase = "awaiting_confirmation", pendingActionKey = result.pending.actionKey, pendingKind = "confirm", revision = revision, lastResultCode = "awaiting_confirmation")
        is RunResult.RecoveryRequired -> copy(phase = "recovery_required", pendingActionKey = result.action.key, pendingKind = "recover", revision = revision, lastResultCode = "recovery_required")
        is RunResult.Exhausted -> copy(phase = "failed", detail = "exhausted: ${result.limit}", revision = revision, lastResultCode = "exhausted")
        is RunResult.Failed -> copy(phase = "failed", detail = result.failure.message, revision = revision, lastResultCode = result.failure.code)
        is RunResult.Busy -> copy(phase = "failed", detail = "another run owns the session", revision = revision, lastResultCode = "busy")
      }
    }
  }
}
```

Read `RunFailure` (`pizco-core` `runtime/RunResult.kt`) for the exact field names (`code`, `message`) and `PendingConfirmation.actionKey`; adjust to the real names. The owner never touches `window`; the renderer does.

- [ ] **Step 4: `GatedTools`, `TestHook`, `Config`, `Adapters`, `Renderer`, `Main`**

`testing/GatedTools.kt`:

```kotlin
package es.wiyarmir.pizco.example.browser.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import kotlinx.coroutines.CompletableDeferred

object PassThrough : ToolDecorator {
  override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> = tool
}

/**
 * The browser's equivalent of Android's `ToolHooks.afterCommit` (spec §5.2): `save_plan` suspends
 * after its domain commit completed and before it returns to core, so the tool result is never
 * persisted while held. [onHeld] runs when the hold begins; the page uses it to publish
 * `data-ready="committed"`.
 */
class AfterCommitGate(private val onHeld: () -> Unit) : ToolDecorator {
  private val release = CompletableDeferred<Unit>()

  fun release() { release.complete(Unit) }

  override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> {
    if (tool.name != DinnerToolNames.SAVE_PLAN) return tool
    return object : Tool<I, O> by tool {
      context(_: Raise<ToolFailure>)
      override suspend fun execute(input: I, context: ToolContext): O {
        val out = tool.execute(input, context)
        onHeld()
        release.await()
        return out
      }
    }
  }
}
```

If interface delegation with a context-parameter member does not compile (`by tool` with `context(_: Raise<ToolFailure>)`), implement every `Tool` member explicitly by forwarding; read the `Tool` interface and record the shape as a ruling.

`testing/TestHook.kt` — a `window` message listener. **Ruling to record:** the spec names `BroadcastChannel("pizco-test")` for commands, but a `BroadcastChannel` message reaches every tab of the origin, so a `cas` posted to tab A would also run in tab B. Commands therefore arrive through `window.postMessage` on the target page (Playwright's `page.evaluate` posts to that page only); nothing else in the spec's hook changes.

```kotlin
package es.wiyarmir.pizco.example.browser.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.example.browser.storage.IndexedDbPlanRepository
import es.wiyarmir.pizco.example.browser.storage.IndexedDbSessionStore
import es.wiyarmir.pizco.examples.dinner.RecipeId
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import kotlin.js.Date
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.w3c.dom.MessageEvent

/** Commands from Playwright (spec §5.2). Results are written to `[data-testid=hook-result]`. */
class TestHook(
  private val scope: CoroutineScope,
  private val sessionId: SessionId,
  private val store: IndexedDbSessionStore,
  private val repository: IndexedDbPlanRepository,
  private val lastLoaded: () -> Pair<Long, SessionState>?,
) {
  fun install() {
    window.addEventListener("message", { event ->
      val data = (event as MessageEvent).data.asDynamic()
      when (data?.type as? String) {
        "cas" ->
          scope.launch {
            val (revision, state) = lastLoaded() ?: return@launch result("""{"error":"nothing loaded"}""")
            val marked = state.copy(transcript = state.transcript + Message.User("marker:" + (data.marker as String)))
            val r = either { store.compareAndSet(sessionId, revision, marked) }
            result(
              r.fold(
                { f -> """{"outcome":"conflict","current":${(f as? StoreFailure.Conflict)?.current?.revision}}""" },
                { rev -> """{"outcome":"ok","revision":$rev}""" },
              )
            )
          }
        "commit" ->
          scope.launch {
            val ids = (data.recipeIds as Array<String>).map(::RecipeId)
            val op = SaveOperation(data.planId as String, (data.baseRevision as Number).toInt(), (data.servings as Number).toInt(), ids)
            val r = repository.commit(op, data.key as String?, Date.now().toLong())
            result(
              r.fold(
                { c -> """{"outcome":"conflict","kind":"${c::class.simpleName}"}""" },
                { c -> """{"outcome":"ok","operationId":"${c.operationId}","revision":${c.revision}}""" },
              )
            )
          }
        else -> {}
      }
    })
  }

  private fun result(json: String) {
    document.querySelector("[data-testid=hook-result]")?.textContent = json
  }
}
```

The `cas` marker is a trailing `Message.User("marker:X")` on the transcript; the renderer shows the last transcript message whose text starts with `marker:` under `data-testid="marker"` (empty otherwise), read from the loaded snapshot.

`config/Config.kt`:

```kotlin
package es.wiyarmir.pizco.example.browser.config

import kotlinx.browser.window
import org.w3c.dom.url.URLSearchParams

data class Config(
  val adapter: String,
  val script: String?,
  val baseUrl: String?,
  val model: String?,
  val sessionId: String,
  val gate: String?,
  val dbName: String,
) {
  companion object {
    fun fromLocation(): Config {
      val p = URLSearchParams(window.location.search)
      return Config(
        adapter = p.get("adapter") ?: "http",
        script = p.get("script"),
        baseUrl = p.get("baseUrl"),
        model = p.get("model"),
        sessionId = p.get("session") ?: "browser-session",
        gate = p.get("gate"),
        dbName = p.get("db") ?: "pizco",
      )
    }
  }
}
```

`config/Adapters.kt`:

```kotlin
package es.wiyarmir.pizco.example.browser.config

import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.testing.ScriptedModelAdapter
import es.wiyarmir.pizco.testing.ScriptedStep
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

private val saveCall =
  ActionRequest(
    ActionId("call-1"),
    "save_plan",
    buildJsonObject {
      put("planId", JsonPrimitive("week-1"))
      put("baseRevision", JsonPrimitive(0))
      put("servings", JsonPrimitive(2))
      put("recipeIds", JsonArray(listOf(JsonPrimitive("veg-chickpea-curry"))))
    },
  )

private fun text(s: String, deltas: List<String> = listOf(s)) =
  ScriptedStep.Respond(ModelResponse(s, emptyList(), FinishReason.STOP), deltas = deltas)

private fun saveCall(baseRevision: Int) =
  ActionRequest(
    ActionId("call-${baseRevision + 1}"),
    "save_plan",
    buildJsonObject {
      put("planId", JsonPrimitive("week-1"))
      put("baseRevision", JsonPrimitive(baseRevision))
      put("servings", JsonPrimitive(2 + baseRevision))
      put("recipeIds", JsonArray(listOf(JsonPrimitive("veg-chickpea-curry"))))
    },
  )

/**
 * Request-aware save: a request whose last message is the save tool's result is answered with
 * text; any other request asks for the next save from the revision the transcript proves, counted
 * from the save results already in it. A reload builds a fresh adapter, so the script cannot rely
 * on a step counter: it reads the transcript core sends (spec §5.2 reload recovery, recreation).
 */
private val saveStep =
  ScriptedStep.Dynamic { request ->
    val last = request.messages.lastOrNull()
    if (last is Message.ToolResult && last.toolName == "save_plan") {
      text("Saved.", listOf("Sav", "ed."))
    } else {
      val saves = request.messages.count { it is Message.ToolResult && it.toolName == "save_plan" }
      ScriptedStep.Respond(ModelResponse("", listOf(saveCall(saves)), FinishReason.TOOL_CALLS))
    }
  }

/** Deterministic scripts selected by `?script=`. Unknown names fall back to `text`. */
fun scriptedAdapter(name: String): ModelAdapter {
  val steps =
    when (name) {
      "save" -> List(16) { saveStep }
      "hang" -> listOf(ScriptedStep.Hang)
      "save-then-hang" -> listOf(saveStep, ScriptedStep.Hang)
      else -> listOf(text("Hello", listOf("Hel", "lo")), text("Hello again"))
    }
  return ScriptedModelAdapter(steps)
}

/**
 * Builds the real HTTP adapter on first use, so the API key is read from the password field at
 * runtime and never from the bundle, a query parameter or a build property (spec §4.3).
 */
class LazyHttpAdapter(private val config: Config, private val apiKey: () -> String?) : ModelAdapter {
  override val identity: ModelIdentity = ModelIdentity("openai-chat")
  override val capabilities: ModelCapabilities = ModelCapabilities(structuredActions = true, streaming = true)
  private var delegate: OpenAiChatAdapter? = null

  override fun generate(request: ModelRequest): Flow<ModelEvent> {
    val adapter =
      delegate
        ?: OpenAiChatAdapter(
            HttpClient(Js),
            OpenAiChatConfig(
              baseUrl = requireNotNull(config.baseUrl) { "baseUrl query parameter is required" },
              model = requireNotNull(config.model) { "model query parameter is required" },
              apiKey = apiKey()?.takeIf { it.isNotBlank() },
            ),
          )
          .also { delegate = it }
    return adapter.generate(request)
  }
}
```

Read `OpenAiChatAdapter.identity` and copy its exact id into `LazyHttpAdapter.identity` (the session's `modelId` is taken from it, so the two must agree). The `api-key` password field is read by `apiKey()`; the `remember-key` checkbox, when checked, writes the value to `localStorage["pizco.apiKey"]` and the field is pre-filled from there on load. Nothing writes the key anywhere else.

`ui/Renderer.kt` renders `UiState` into the `#app` element with the `data-testid`s listed in Interfaces, sets `data-ready` on `<main>` from `state.ready`, and wires buttons to the owner: `send` → `owner.send(prompt)`, `cancel` → `scope.launch { owner.cancel() }`, `recreate`, `answer` → `owner.answer(answerText)`, `approve`, `reject`, `recover` → `owner.recoverFromLedger()`. Plain `document.createElement`; no framework.

`Main.kt`:

```kotlin
fun main() {
  val scope = MainScope()
  val config = Config.fromLocation()
  scope.launch {
    val db = PizcoDatabase.open(config.dbName)
    val store = IndexedDbSessionStore(db)
    val repository = IndexedDbPlanRepository(db)
    var lastLoaded: Pair<Long, SessionState>? = null
    val gate = if (config.gate == "afterCommit") AfterCommitGate { document.querySelector("main")?.setAttribute("data-ready", "committed") } else null
    lateinit var owner: BrowserSessionOwner
    val renderer = Renderer(document.getElementById("app")!!, scope) { owner }
    val adapter = when (config.adapter) { "scripted" -> scriptedAdapter(config.script ?: "text"); else -> LazyHttpAdapter(config) { renderer.apiKey() } }
    owner = BrowserSessionOwner(scope, store, repository, adapter, SessionId(config.sessionId), gate ?: PassThrough) { state ->
      renderer.render(state)
      owner.session.snapshots.value?.let { lastLoaded = it.revision to it.state; document.querySelector("[data-testid=hook-read]")?.textContent = it.revision.toString() }
    }
    TestHook(scope, SessionId(config.sessionId), store, repository) { lastLoaded }.install()
    window.addEventListener("pagehide", { owner.cancelWithoutJoin() })
    owner.open()
  }
}
```

Add `fun cancelWithoutJoin() { active?.cancel() }` to the owner (spec §3 unload). `LazyHttpAdapter` is a `ModelAdapter` that builds the real `OpenAiChatAdapter` on first `generate` from the base URL, model and the current password field value, so the key is read at runtime only. The hold in `AfterCommitGate` is released by nothing in the page — the reload destroys the context (that is the test).

- [ ] **Step 5: Run all consumer tests and build the distribution**

Run: `cd examples/browser && ./gradlew jsBrowserTest --rerun && ./gradlew jsBrowserDistribution`
Expected: all consumer suites PASS; distribution builds.

- [ ] **Step 6: Commit**

```bash
git add examples/browser/src
git commit -m "feat(browser): session owner, DOM renderer, runtime config and the Playwright test hook"
```

---

### Task 8: Playwright scaffolding, fault server, CORS and streaming tests

**Files:**
- Create: `examples/browser/e2e/package.json`, `examples/browser/e2e/yarn.lock`, `examples/browser/e2e/tsconfig.json`, `examples/browser/e2e/playwright.config.ts`, `examples/browser/e2e/global-setup.ts`, `examples/browser/e2e/static-server.ts`, `examples/browser/e2e/fault-server/server.ts`, `examples/browser/e2e/fault-server/scripts.ts`, `examples/browser/e2e/tests/http.spec.ts`, `examples/browser/e2e/tests/helpers.ts`

**Interfaces:**
- Produces: `yarn playwright test` (project `deterministic`), fault server on `http://127.0.0.1:4174`, static server on `http://localhost:4173`; `helpers.ts` exports `openApp(page, params)`, `requests(script, instance)`, `release(script, instance)`, `instance()`; `test-results/browser-version.txt` from `global-setup.ts`.

- [ ] **Step 1: Package and config**

`package.json` (pin the exact version `yarn add -D @playwright/test` installs at the time; do not use `^`):

```json
{
  "name": "pizco-browser-e2e",
  "private": true,
  "scripts": {
    "static": "node --experimental-strip-types static-server.ts",
    "fault": "node --experimental-strip-types fault-server/server.ts",
    "test": "playwright test"
  },
  "devDependencies": { "@playwright/test": "<exact>", "@types/node": "<exact>", "typescript": "<exact>" }
}
```

Run `yarn install` then `yarn playwright install chromium`. Node 24 runs `.ts` with `--experimental-strip-types` (verify with `node --version`; if type stripping needs a different flag on the installed Node, use it and record it).

`playwright.config.ts`:

```ts
import { defineConfig } from '@playwright/test';

const live = !!process.env.PIZCO_LIVE;

export default defineConfig({
  testDir: './tests',
  retries: 0,
  workers: 1,
  globalSetup: './global-setup.ts',
  reporter: [['list'], ['json', { outputFile: 'test-results/report.json' }]],
  use: { baseURL: 'http://localhost:4173' },
  webServer: [
    { command: 'yarn static', url: 'http://localhost:4173/index.html', reuseExistingServer: false },
    { command: 'yarn fault', url: 'http://127.0.0.1:4174/__health', reuseExistingServer: false },
  ],
  projects: [
    {
      name: 'deterministic',
      testIgnore: /live\//,
      use: { trace: 'retain-on-failure', video: 'retain-on-failure', screenshot: 'only-on-failure' },
    },
    {
      name: 'live',
      testMatch: /live\/.*\.spec\.ts/,
      use: { trace: 'off', video: 'off', screenshot: 'off' },
    },
  ],
});
```

`global-setup.ts` launches Chromium once and writes `browser.version()` to `test-results/browser-version.txt`.

`static-server.ts`: serves `../build/dist/js/productionExecutable` (or the directory Task 3 Step 5 recorded) on 4173 with `Content-Type` by extension; `404` otherwise. Fails at start if `index.html` is absent — the bundle must come from the evidence build.

- [ ] **Step 2: Fault server**

`fault-server/scripts.ts` — SSE frames per script, each a function of the request ordinal:

```ts
export type Frame = string;            // one "data: …\n\n" line
export type Script = { frames: (ordinal: number) => Frame[]; holdAfter?: number };

const delta = (content: string) => `data: ${JSON.stringify({ choices: [{ index: 0, delta: { content } }] })}\n\n`;
const stop = `data: ${JSON.stringify({ choices: [{ index: 0, delta: {}, finish_reason: 'stop' }] })}\n\n`;
const done = 'data: [DONE]\n\n';
const toolCall = (args: object) => `data: ${JSON.stringify({ choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: 'call_1', function: { name: 'save_plan', arguments: JSON.stringify(args) } }] } }] })}\n\n`;
const toolStop = `data: ${JSON.stringify({ choices: [{ index: 0, delta: {}, finish_reason: 'tool_calls' }] })}\n\n`;
const save = { planId: 'week-1', baseRevision: 0, servings: 2, recipeIds: ['veg-chickpea-curry'] };

export const scripts: Record<string, Script> = {
  text: { frames: () => [delta('Hello'), delta(' world'), stop, done] },
  streaming: { frames: () => [delta('first'), delta(' second'), stop, done], holdAfter: 1 },
  save: { frames: (n) => (n === 0 ? [toolCall(save), toolStop, done] : [delta('Saved.'), stop, done]) },
  'save-then-hang': { frames: (n) => (n === 0 ? [toolCall(save), toolStop, done] : [delta('…')]), holdAfter: 1 },
};
```

`fault-server/server.ts`: `http.createServer` on `127.0.0.1:4174`. Routes:

- `GET /__health` → 200.
- `OPTIONS /{allowed|denied}/{script}/{instance}/v1/chat/completions` → `204`; for `allowed`, headers `Access-Control-Allow-Origin: http://localhost:4173`, `Access-Control-Allow-Methods: POST`, `Access-Control-Allow-Headers: authorization, content-type, accept`, `Access-Control-Max-Age: 0`; for `denied`, none.
- `POST …/allowed/…` → `200`, `Content-Type: text/event-stream`, `Cache-Control: no-cache`, the same `Access-Control-Allow-Origin`; writes `frames(ordinal)` one by one with `res.write` + `res.flushHeaders()` first; if `holdAfter` is set, after writing that many frames it awaits the instance's release promise before writing the rest. Every error response (e.g. 500 for an unknown script) also carries the allow-origin header.
- `POST …/denied/…` → same body as allowed but without CORS headers (the browser never lets it through; if it does, the request log proves it).
- `GET /__requests/{script}/{instance}` → JSON `[{method, path, headers, bodyLength}]` for that instance (OPTIONS and POST both recorded, in arrival order).
- `POST /__release/{script}/{instance}` → resolves the hold.

- [ ] **Step 3: Helpers and the HTTP tests**

`tests/helpers.ts`:

```ts
import { expect, Page, request } from '@playwright/test';
export const FAULT = 'http://127.0.0.1:4174';
export const instance = () => Math.random().toString(36).slice(2, 10);
export async function openApp(page: Page, params: Record<string, string>) {
  const q = new URLSearchParams(params).toString();
  await page.goto(`/index.html?${q}`);
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'checkpointed');
}
export async function requests(script: string, instance: string) {
  const ctx = await request.newContext();
  const r = await ctx.get(`${FAULT}/__requests/${script}/${instance}`);
  return (await r.json()) as { method: string; path: string }[];
}
export async function release(script: string, instance: string) {
  const ctx = await request.newContext();
  await ctx.post(`${FAULT}/__release/${script}/${instance}`);
}
export const phase = (page: Page) => page.getByTestId('phase');
```

`tests/http.spec.ts`:

```ts
import { test, expect } from '@playwright/test';
import { openApp, requests, release, instance, FAULT, phase } from './helpers';

test('CORS allowed: preflight then POST, run completes', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/text/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  await expect(page.getByTestId('streamed')).toHaveText('Hello world');
  const log = await requests('text', id);
  expect(log.map((r) => r.method)).toEqual(['OPTIONS', 'POST']);
  await context.close();
});

test('CORS denied: preflight rejected, zero POSTs, run fails as model_error', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/denied/text/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('failed');
  await expect(page.getByTestId('last-result')).toHaveText('model_error');
  const log = await requests('text', id);
  expect(log.map((r) => r.method)).toEqual(['OPTIONS']);
  await context.close();
});

test('streaming: the first delta is visible before the server releases the rest', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/streaming/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(page.getByTestId('streamed')).toHaveText('first');
  await expect(phase(page)).toHaveText('running');
  await release('streaming', id);
  await expect(phase(page)).toHaveText('completed');
  await expect(page.getByTestId('streamed')).toHaveText('first second');
  await context.close();
});
```

The `last-result` test id shows `UiState.lastResultCode`; the adapter maps a fetch failure to a `transport` model failure which core reports as `FailureCodes.MODEL_ERROR` — verify by reading `TurnEngine`'s mapping of `ModelEvent.Failed`; if the code the DOM shows is different, assert the real one and record it.

- [ ] **Step 4: Run**

```bash
repo=$(mktemp -d); (cd ../.. && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)
cd examples/browser && ./gradlew -PpizcoRepo="$repo" jsBrowserDistribution --rerun
cd e2e && yarn install --frozen-lockfile && yarn playwright test --project deterministic
```

Expected: 3 passed; `test-results/report.json` and `browser-version.txt` exist.

- [ ] **Step 5: Commit**

```bash
git add examples/browser/e2e examples/browser/.gitignore
git commit -m "test(browser): Playwright scaffolding, HTTP fault server, CORS and streaming evidence"
```

---

### Task 9: Playwright lifecycle tests

**Files:**
- Create: `examples/browser/e2e/tests/lifecycle.spec.ts`

**Interfaces:**
- Consumes: Task 7's hook commands and `data-ready`, Task 8 helpers.

- [ ] **Step 1: Tests**

```ts
import { test, expect } from '@playwright/test';
import { openApp, instance, FAULT, phase, release } from './helpers';

const post = (page, msg: object) => page.evaluate((m) => window.postMessage(m, '*'), msg);
const hookResult = async (page) => JSON.parse(await page.getByTestId('hook-result').textContent());

test('two-tab session CAS: one success, one conflict, winner stored', async ({ browser }) => {
  const context = await browser.newContext();
  const id = instance();
  const params = { adapter: 'scripted', script: 'text', session: `s-${id}`, db: `db-${id}` };
  const a = await context.newPage(); await openApp(a, params);
  const b = await context.newPage(); await openApp(b, params);
  const ra = await a.getByTestId('hook-read').textContent();
  const rb = await b.getByTestId('hook-read').textContent();
  expect(ra).toEqual(rb);
  const r = Number(ra);
  await Promise.all([post(a, { type: 'cas', marker: 'A' }), post(b, { type: 'cas', marker: 'B' })]);
  await expect(a.getByTestId('hook-result')).not.toHaveText('');
  await expect(b.getByTestId('hook-result')).not.toHaveText('');
  const [xa, xb] = [await hookResult(a), await hookResult(b)];
  const outcomes = [xa.outcome, xb.outcome].sort();
  expect(outcomes).toEqual(['conflict', 'ok']);
  const winner = xa.outcome === 'ok' ? 'A' : 'B';
  const ok = xa.outcome === 'ok' ? xa : xb;
  const conflict = xa.outcome === 'ok' ? xb : xa;
  expect(ok.revision).toBe(r + 1);
  expect(conflict.current).toBe(r + 1);
  const c = await context.newPage(); await openApp(c, params);
  await expect(c.getByTestId('hook-read')).toHaveText(String(r + 1));
  await expect(c.getByTestId('marker')).toHaveText(`marker:${winner}`);
  await context.close();
});
```

The `marker` test id is rendered by Task 7 from the loaded snapshot's last `marker:` transcript message.

```ts
test('two-tab repository replay: same key commits once', async ({ browser }) => {
  const context = await browser.newContext();
  const id = instance();
  const params = { adapter: 'scripted', script: 'text', session: `s-${id}`, db: `db-${id}` };
  const a = await context.newPage(); await openApp(a, params);
  const b = await context.newPage(); await openApp(b, params);
  const cmd = { type: 'commit', key: `k-${id}`, planId: 'week-1', baseRevision: 0, servings: 2, recipeIds: ['veg-chickpea-curry'] };
  await Promise.all([post(a, cmd), post(b, cmd)]);
  await expect(a.getByTestId('hook-result')).not.toHaveText('');
  await expect(b.getByTestId('hook-result')).not.toHaveText('');
  const [xa, xb] = [await hookResult(a), await hookResult(b)];
  expect(xa).toEqual(xb);
  expect(xa.outcome).toBe('ok');
  const c = await context.newPage(); await openApp(c, params);
  await expect(c.getByTestId('ledger')).toHaveText('1');
  await expect(c.getByTestId('plan-revision')).toHaveText('1');
  await context.close();
});

test('reload recovery: committed-but-unpersisted write is recovered from the ledger once', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  const params = { adapter: 'scripted', script: 'save', session: `s-${id}`, db: `db-${id}`, gate: 'afterCommit' };
  await openApp(page, params);
  await page.getByTestId('prompt').fill('save it');
  await page.getByTestId('send').click();
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'committed');
  await page.reload();
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'checkpointed');
  await expect(phase(page)).toHaveText('recovery_required');
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await page.getByTestId('recover').click();
  await expect(phase(page)).toHaveText('completed');
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await expect(page.getByTestId('plan-revision')).toHaveText('1');
  await context.close();
});
```

`page.reload()` keeps `gate=afterCommit`, which is fine: recovery does not call the tool again (that is the assertion). The reload constructs a fresh scripted adapter, so the script cannot be a step counter: the request-aware `save` script (Task 7) sees the recovered tool result as the last message and answers with text, which is what lets the recovered run complete without a second save.

```ts
test('reload persistence: completed run survives reload', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  const params = { adapter: 'scripted', script: 'save', session: `s-${id}`, db: `db-${id}` };
  await openApp(page, params);
  await page.getByTestId('prompt').fill('save it');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  const revision = await page.getByTestId('revision').textContent();
  await page.reload();
  await expect(page.locator('main')).toHaveAttribute('data-ready', 'checkpointed');
  await expect(page.getByTestId('revision')).toHaveText(revision!);
  await expect(page.getByTestId('ledger')).toHaveText('1');
  await expect(page.getByTestId('plan-revision')).toHaveText('1');
  await context.close();
});

test('cancellation after the first delta: no ledger entry, slot released', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'http', baseUrl: `${FAULT}/allowed/streaming/${id}/v1`, model: 'm', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('hi');
  await page.getByTestId('send').click();
  await expect(page.getByTestId('streamed')).toHaveText('first');
  await page.getByTestId('cancel').click();
  await expect(phase(page)).toHaveText('cancelled');
  await expect(page.getByTestId('ledger')).toHaveText('0');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('running');
  await release('streaming', id);
  await expect(phase(page)).toHaveText('completed');
  await context.close();
});

test('session recreation: the new session starts from the persisted revision', async ({ browser }) => {
  const context = await browser.newContext();
  const page = await context.newPage();
  const id = instance();
  await openApp(page, { adapter: 'scripted', script: 'save', session: `s-${id}`, db: `db-${id}` });
  await page.getByTestId('prompt').fill('save it');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  const revision = Number(await page.getByTestId('revision').textContent());
  await page.getByTestId('recreate').click();
  await expect(phase(page)).toHaveText('idle');
  await expect(page.getByTestId('revision')).toHaveText(String(revision));
  await page.getByTestId('prompt').fill('again');
  await page.getByTestId('send').click();
  await expect(phase(page)).toHaveText('completed');
  // The request-aware `save` script asks for a second, distinct save from the persisted revision
  // (baseRevision 1, servings 3): the recreated session performs another domain commit.
  await expect(page.getByTestId('ledger')).toHaveText('2');
  await expect(page.getByTestId('plan-revision')).toHaveText('2');
  await expect(page.getByTestId('revision')).not.toHaveText(String(revision));
  await context.close();
});
```

- [ ] **Step 2: Run the whole deterministic project**

Run: `cd examples/browser/e2e && yarn playwright test --project deterministic`
Expected: 9 passed, 0 skipped.

- [ ] **Step 3: Commit**

```bash
git add examples/browser/e2e/tests/lifecycle.spec.ts examples/browser/src
git commit -m "test(browser): two-tab CAS and replay, reload recovery and persistence, cancellation, recreation"
```

---

### Task 10: `build.sh`, `live.sh`, the live project and CI

**Files:**
- Create: `examples/browser/build.sh`, `examples/browser/live.sh`, `examples/browser/e2e/tests/live/live.spec.ts`, `examples/browser/tests/build-gate-test.sh`
- Modify: `.github/workflows/ci.yml`

**Interfaces:**
- Produces: `examples/browser/build.sh` (evidence run), `examples/browser/live.sh` (opt-in), CI steps "JS (headless Chrome) tests" and "Browser consumer".

- [ ] **Step 1: `build.sh`**

```bash
#!/usr/bin/env bash
# Evidence run for the Kotlin/JS browser consumer (spec §7).
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

command -v yarn >/dev/null || { echo "yarn is required (brew install yarn)" >&2; exit 2; }
chrome="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
[[ -x "$chrome" ]] || { echo "Google Chrome is required at $chrome for Karma" >&2; exit 2; }

repo="$(mktemp -d)"; log="$(mktemp)"
trap 'rm -rf "$repo" "$log"' EXIT
echo "== evidence repository: $repo"
(cd "$root" && ./gradlew publishAllPublicationsToEvidenceRepository -PpizcoEvidenceRepo="$repo" -q)

rm -rf "$here/build/dist"
echo "== resolution check, unit tests in headless Chrome, production bundle"
(cd "$here" && ./gradlew -PpizcoRepo="$repo" verifyPizcoResolution jsBrowserTest --rerun jsBrowserDistribution --rerun) | tee "$log"

for task in :jsBrowserTest :jsBrowserDistribution; do
  if grep -qE "^> Task $task (UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE)" "$log"; then
    echo "$task did not execute" >&2; exit 1
  fi
  grep -qE "^> Task $task\$" "$log" || { echo "$task does not appear in the Gradle output" >&2; exit 1; }
done
dist="$here/build/dist/js/productionExecutable"   # the directory Task 3 Step 5 recorded
[[ -s "$dist/pizco-browser-example.js" && -s "$dist/index.html" ]] || { echo "no bundle under $dist" >&2; exit 1; }

unit_results="$here/build/test-results/jsBrowserTest"
python3 - "$unit_results" <<'PY'
import glob, os, sys, xml.etree.ElementTree as ET
files = glob.glob(os.path.join(sys.argv[1], "*.xml"))
if not files: sys.exit("no JUnit XML under %s" % sys.argv[1])
total = failed = skipped = 0
for path in files:
    for case in ET.parse(path).getroot().iter("testcase"):
        total += 1
        if case.find("failure") is not None or case.find("error") is not None: failed += 1
        if case.find("skipped") is not None: skipped += 1
print(f"unit (Karma): executed {total - skipped}, skipped {skipped}, failures {failed}")
if total < 30 or failed or skipped: sys.exit("unit suite did not execute as expected")
PY

echo "== Playwright"
(cd "$here/e2e" && yarn install --frozen-lockfile && rm -rf test-results && yarn playwright test --project deterministic)
python3 - "$here/e2e/test-results/report.json" <<'PY'
import json, sys
r = json.load(open(sys.argv[1]))
expected = {"CORS allowed", "CORS denied", "streaming", "two-tab session CAS", "two-tab repository replay", "reload recovery", "reload persistence", "cancellation after the first delta", "session recreation"}
seen = {}
def walk(suite):
    for s in suite.get("suites", []): walk(s)
    for spec in suite.get("specs", []):
        for t in spec["tests"]:
            seen[spec["title"]] = t["status"]
for s in r["suites"]: walk(s)
missing = [e for e in expected if not any(k.startswith(e) for k in seen)]
bad = {k: v for k, v in seen.items() if v != "expected"}
print("playwright:", {k: v for k, v in seen.items()})
if missing or bad: sys.exit(f"missing {missing}, not passed {bad}")
PY

echo
echo "=============================== evidence record ==============================="
echo "revision:            $(cd "$root" && git rev-parse HEAD)"
echo "working tree:        $(cd "$root" && { git diff --quiet && git diff --cached --quiet && echo clean || echo dirty; })"
echo "resolved coordinates (from examples/browser/build/pizco-resolution.txt):"; sed 's/^/  /' "$here/build/pizco-resolution.txt"
echo "Karma browser:       Google Chrome $("$chrome" --version | sed 's/Google Chrome //')"
echo "Playwright:          $(cd "$here/e2e" && yarn -s playwright --version)"
echo "Playwright browser:  $(cat "$here/e2e/test-results/browser-version.txt")"
echo "jsBrowserTest duration: $(grep -E 'jsBrowserTest' "$log" | tail -1)"
echo "==============================================================================="
```

The unit-count floor (`30`) is the number of consumer tests at the end of Task 7 minus a margin; set it to the actual count minus zero, and state the count in the report. `tests/build-gate-test.sh` feeds a fixture `report.json` with one test `skipped` and asserts the Playwright check exits non-zero (same pattern as Android's dry-run gate).

- [ ] **Step 2: `live.sh` and the live spec**

`live.sh`: requires `PIZCO_LIVE=1`, `PIZCO_LIVE_BASE_URL`, `PIZCO_LIVE_MODEL`; `PIZCO_LIVE_API_KEY` optional; missing required → exit 2 with a message; builds the distribution in evidence mode exactly as `build.sh` does (reuse by sourcing a shared `common.sh` if the duplication exceeds twenty lines), then `yarn playwright test --project live`, then checks `report.json` holds the four live specs with status `expected` and none skipped.

`tests/live/live.spec.ts`: four tests mirroring Android's live subset — a prompt asking for a save calls the tool and leaves a ledger entry (`ledger` → `1`); the model streams (`streamed` non-empty before `completed`); a cancel after the first delta ends with `cancelled` and `ledger` unchanged; a recreated session reopens the persisted revision and the next run advances it. `test.skip(!process.env.PIZCO_LIVE, 'PIZCO_LIVE not set')` at the top. The key is injected with `await page.getByTestId('api-key').fill(process.env.PIZCO_LIVE_API_KEY ?? '')` after `openApp`; the base URL and model go in the query string. Do not run this locally unless a server is available; the plan does not require a live run for the PR.

- [ ] **Step 3: CI**

In `.github/workflows/ci.yml` after "JS (Node) tests":

```yaml
      - name: JS (headless Chrome) tests
        run: |
          "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" --version
          ./gradlew :pizco-core:jsBrowserTest :pizco-testing:jsBrowserTest :pizco-model-http:jsBrowserTest :examples:shared-domain:jsBrowserTest
```

After "Android consumer":

```yaml
      - name: Yarn
        shell: bash
        run: |
          command -v yarn >/dev/null || brew install yarn
          yarn --version

      # Publishes into a fresh evidence repository, verifies the four JS artifacts resolve from
      # it alone, runs the consumer's unit tests in Karma (installed Chrome) and the Playwright
      # suite (bundled Chromium). The two browsers are recorded separately (spec §7).
      - name: Browser consumer
        run: examples/browser/build.sh

      - name: Browser consumer reports
        if: failure()
        uses: actions/upload-artifact@v4
        with:
          name: browser-e2e
          path: |
            examples/browser/e2e/test-results
            examples/browser/e2e/playwright-report
```

- [ ] **Step 4: Run `build.sh` locally, then the gate test**

Run: `examples/browser/build.sh` and `examples/browser/tests/build-gate-test.sh`
Expected: evidence record printed with both browser versions; the gate test exits 0 after proving the check refuses a skipped report. Keep the full `build.sh` output in the report file (the Task 11 evidence record is written from it).

- [ ] **Step 5: Commit**

```bash
git add examples/browser/build.sh examples/browser/live.sh examples/browser/tests examples/browser/e2e/tests/live .github/workflows/ci.yml
git commit -m "ci: browser consumer evidence run, headless Chrome library suites, opt-in live path"
```

---

### Task 11: Documentation, ADRs, rulings, roadmap, evidence record

**Files:**
- Create: `docs/decisions/0012-browser-consumer-and-indexeddb-persistence.md`
- Modify: `docs/decisions/0009-android-consumer-and-maven-packaging.md:59-75` (publications paragraph)
- Modify: `docs/decisions/rulings.md` (new "Milestone 4.2" section with every ruling from Tasks 1–10 reports)
- Modify: `docs/roadmap.md:16` (row 4.2) and a new "Milestone 4.2 follow-ups" section
- Modify: `docs/testing-strategy.md:184`
- Create: `docs/evidence/2026-10-XX-browser-consumer.md` (dated the day `build.sh` ran) and a row in `docs/evidence/README.md`
- Modify: `examples/browser/README.md` (create: how to run `build.sh`, `live.sh`, the dev loop with `includeBuild`)

- [ ] **Step 1: ADR 0012**

Sections: Context (strategy Layer 4, roadmap 4.2, spec link); Decision — Kotlin/JS consumer resolving four published modules; IndexedDB layout and the bridge contract (§2.1 of the spec, condensed, including "cancellation remains cancellation"); open semantics and the `VersionError` → `Io` mapping; the replay contract and `IdempotencyKeyReused`; owner admission and cooperative cancellation; HTTP/CORS/credentials; evidence labels ("Karma / headless Chrome <version>", "Playwright / bundled Chromium <version>", "reload recovery" vs "reload persistence", "tab or process termination: not claimed"); Consequences; Commands (only commands run in this build, copied from the task reports).

- [ ] **Step 2: ADR 0009 amendment**

Replace the paragraph "`shared-domain` and `pizco-testing` are not published…" with: "`shared-domain` and `pizco-testing` are published since milestone 4.2 (ADR 0012); their JS variants, and those of `pizco-core` and `pizco-model-http`, are consumed and checksum-verified by the browser consumer. `jvm` and Apple Maven artifacts remain produced, not evidenced." Keep the rest.

- [ ] **Step 3: Rulings**

Add `## Milestone 4.2 (2026-10-08, plan docs/superpowers/plans/2026-10-08-m4-2-browser-consumer.md)` with the table header and one row per ruling in the task reports (Karma timeout shape, artifact type for the JS resolution view, distribution task and path, `catch (e: dynamic)` shape, `Tool` delegation shape, the `cas` marker field, the model-error code shown on CORS denial, Node type-stripping flag, anything else recorded). Number from R-271.

- [ ] **Step 4: Roadmap, strategy, README, evidence**

- Row 4.2: `**4.2** — done (PR #13, <sha after merge: write "pending merge">)`, deliverable "Kotlin/JS browser consumer (`examples/browser`), IndexedDB persistence, headless-Chrome library suites, Playwright lifecycle and HTTP evidence; live path opt-in".
- "Milestone 4.2 follow-ups": the `SavePlanTool` revision-mismatch message prints `current` twice (pre-existing, out of scope); plain JavaScript/TypeScript consumption; tab/process termination evidence; eviction/power-loss durability; a JVM Maven consumer (carried from 0009).
- `docs/testing-strategy.md` line 184: append "Milestone 4.2 runs the library suites in Karma headless Chrome and the consumer's lifecycle scenarios in Playwright's Chromium; the two are labelled separately (ADR 0012)."
- Evidence record: from the `build.sh` output of Task 10 Step 4 — revision, both browser versions, Playwright version, resolved coordinates, test counts per suite, per-module `jsBrowserTest` durations from Task 2, the list of scenarios executed, and the explicit "not claimed" list. Label: "agent run on the maintainer's macOS host (the CI runner), pending maintainer acceptance (R-213)". README row added.

- [ ] **Step 5: Verify docs commands and formatting**

Every command in ADR 0012 and the README must appear in a task report as executed. Run `./gradlew ktfmtCheck` (no Kotlin changed here, but the check is cheap) and `git diff --stat`.

- [ ] **Step 6: Commit**

```bash
git add docs examples/browser/README.md
git commit -m "docs: ADR 0012 browser consumer, rulings, roadmap 4.2, evidence record"
```

---

## Final verification (controller, after Task 11)

```bash
./gradlew ktfmtCheck jvmTest testAndroidHostTest iosSimulatorArm64Test jsNodeTest iosArm64MainKlibrary :evaluation:test
./gradlew :pizco-core:jsBrowserTest :pizco-testing:jsBrowserTest :pizco-model-http:jsBrowserTest :examples:shared-domain:jsBrowserTest
examples/browser/build.sh
spikes/swift-probe/run.sh && git diff --exit-code -- spikes/swift-probe/direct-probe.log
```

Then push, mark PR #13 ready, and let the required `build` check run.

## Findings log

- 2026-11-04 (maintainer review of PR #13 at `d120795`): the Task 4 code and the note at the
  `IndexedDbSessionStore` step ("`toInt()` is fine below 2^31") were wrong: `compareAndSet`
  returned 2147483648 while storing -2147483648. The revision is now stored with `toDouble()`
  (R-319). Two further gaps the plan did not cover: a failed `PizcoDatabase.open` escaped `main`'s
  launch with no rendered status (R-320), and a failed post-run domain refresh escaped
  `runOperation` and left the phase at `running` (R-321).
