# Pizco M1.1 — Rename, Version Bump, Arrow Typed Errors

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rename the library to `es.wiyarmir.pizco`, move to the latest compatible stable toolchain, and replace exception-based control flow with Arrow typed errors using Kotlin context parameters, without changing runtime semantics (every existing contract test keeps passing with only type-level edits).

**Architecture:** Errors become sealed values: `ToolFailure` raised by tools, `StoreFailure` raised by stores, `ModelFailure` emitted by adapters, and the engine's terminal `RunResult` raised as the early-exit channel instead of a signal exception. Exceptions remain only for coroutine cancellation, construction-time preconditions, and unexpected throwables caught once at the boundary with Arrow's `catch`. The host surface stays `RunResult`-valued; `Session.open()` returns `Either<StoreFailure, SessionSnapshot>`.

**Tech Stack:** Kotlin 2.4.10 (context parameters, no extra flag), Arrow 2.2.3 via `arrow-stack` BOM (`arrow-core` only), coroutines 1.11.0, serialization 1.11.0, AGP 9.4.0, Gradle 9.7.1, JDK 21, Turbine 1.2.1.

**Spec:** `docs/implementation-guide.md` (unchanged semantics), maintainer directives recorded as R-22…R-26 in `docs/decisions/rulings.md`, and the house style in `/Volumes/sourcecode/backend/android/solana-data/src/main/kotlin/net/avianlabs/app/solana/SolanaService.kt` (read-only reference).

## Global Constraints

- Package and group: `es.wiyarmir.pizco` everywhere (Kotlin packages, directories, Android namespaces `es.wiyarmir.pizco.core` / `es.wiyarmir.pizco.testing`, Gradle `group`, README, ADRs). No trace of the previous package name may remain in the repo except in `docs/decisions/rulings.md` history rows.
- Versions verbatim in `gradle/libs.versions.toml`: kotlin = "2.4.10", coroutines = "1.11.0", serialization = "1.11.0", agp = "9.4.0", turbine = "1.2.1", arrow = "2.2.3". Gradle wrapper stays 9.7.1. JDK 21, jvmTarget 17, compileSdk 36, minSdk 26.
- Arrow style (house style, binding): context parameter form `context(_: Raise<E>)` on functions; `raise`, `ensure`, `ensureNotNull`, `bind` imported from `arrow.core.raise.context`; `either { }` / `recover` / `fold` only at module boundaries (public API returning `Either`, or the engine's top-level loop); exception wrapping via `catch({ block() }) { e -> raise(mapped(e)) }` from `arrow.core.raise`; error types are `sealed interface` of `data class` / `data object`. No `Either` on hot-path internal functions when a `Raise` context will do.
- Exceptions allowed after this plan (R-25): `CancellationException` handling (unchanged), `require`/`check` for construction-time programmer errors (duplicate tool name), and Arrow `catch` boundaries that convert unexpected non-fatal throwables to typed failures. Arrow's non-fatal semantics apply: `CancellationException` and JVM `VirtualMachineError`s propagate. Every other `throw`, `try`/`catch`, and exception class in `commonMain` is removed. Grep gate: `grep -rn "throw \|catch (\|Exception(" pizco-core/src/commonMain pizco-testing/src/commonMain` returns only the cancellation handlers and `require` calls listed in the ADR.
- Semantics are frozen: every test in `pizco-testing` and `pizco-core` keeps its assertions, edited only to match new types (e.g. `assertFailsWith<IncompatibleSessionFormatException>` becomes an `Either.Left(StoreFailure.IncompatibleFormat)` assertion). No behaviour change to budgets, enforcement, cancellation, confirmation, recovery, dedupe, or reopen normalisation.
- explicit API mode stays on. All four targets green after every task: `./gradlew jvmTest testAndroidHostTest iosArm64MainKlibrary iosSimulatorArm64Test jsNodeTest`. Conventional commits, no AI trailer.

---

### Task 1: Rename, versions, Arrow dependency, context-parameter smoke

**Files:** all `*.kt` under both modules (package + directory move), `gradle/libs.versions.toml`, root and module `build.gradle.kts`, `README.md`, `docs/decisions/0001-toolchain-and-targets.md`, `docs/decisions/0002-core-execution-contract.md`, `docs/decisions/rulings.md`, `.github/workflows/ci.yml` (only if needed).

- [ ] Move the sources from the previous package directory to `pizco-core/src/*/kotlin/es/wiyarmir/pizco` for every source set (commonMain, commonTest) and the same for `pizco-testing`; `git mv` so history follows. Replace the previous package name with `es.wiyarmir.pizco` in every file (`grep -rl <previous package> . --exclude-dir=.git --exclude-dir=build --exclude-dir=.gradle`). Android `namespace`s and `group` too. Leave `rulings.md` history rows untouched.
- [ ] Versions: kotlin 2.4.10, agp 9.4.0, add `arrow = "2.2.3"`, catalog libraries `arrow-stack = { module = "io.arrow-kt:arrow-stack", version.ref = "arrow" }` and `arrow-core = { module = "io.arrow-kt:arrow-core" }`. In `pizco-core` commonMain: `api(project.dependencies.platform(libs.arrow.stack))` and `api(libs.arrow.core)`. `pizco-testing` gets them transitively via `api(project(":pizco-core"))`.
- [ ] Smoke: add `pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/ArrowSmoke.kt` with
```kotlin
package es.wiyarmir.pizco
import arrow.core.raise.Raise
import arrow.core.raise.context.ensure
internal object ArrowSmoke {
    context(_: Raise<String>)
    fun positive(n: Int): Int { ensure(n > 0) { "not positive: $n" }; return n }
}
```
and a commonTest `ArrowSmokeTest` asserting `either { ArrowSmoke.positive(-1) } == "not positive: -1".left()` and `either { ArrowSmoke.positive(2) } == 2.right()`. If the compiler demands `-Xcontext-parameters`, add it to both modules' `compilerOptions.freeCompilerArgs` and record that in ADR 0001; otherwise record that no flag is needed. Delete the smoke file in Task 6 (it exists only to prove the toolchain).
- [ ] Update ADR 0001 (versions, Arrow, package), README (coordinates, package in snippet), rulings R-22/R-23 status → `implemented`. Run the full matrix. Commit: `build: rename to es.wiyarmir.pizco, bump toolchain, add Arrow`.

### Task 2: Tool API on `Raise<ToolFailure>`

**Files:** `tool/Tool.kt`, `tool/ToolRegistry.kt`, `pizco-testing/.../FakeTools.kt`, tests `ToolRegistryTest.kt`, and every test/fake constructing tools.

**Interfaces (exact, package `es.wiyarmir.pizco.tool`):**
```kotlin
public sealed interface ToolFailure {
    public data class Failure(val code: String, val message: String, val retry: RetryHint = RetryHint.NEVER) : ToolFailure
    /** The tool cannot tell whether its side effect committed. Only meaningful for WRITE tools. */
    public data class Uncertain(val message: String) : ToolFailure
}
public sealed interface DecodeFailure {
    public data class Malformed(val message: String) : DecodeFailure   // serializer failed
    public data class Invalid(val message: String) : DecodeFailure     // Tool.validate said Invalid
}
public interface Tool<I, O> {
    public val name: String; public val version: Int; public val description: String
    public val kind: ToolKind get() = ToolKind.READ
    public val inputSerializer: KSerializer<I>; public val outputSerializer: KSerializer<O>
    public val inputSchema: Schema.Obj
    public fun validate(input: I): ValidationResult = ValidationResult.Valid
    context(_: Raise<ToolFailure>)
    public suspend fun execute(input: I, context: ToolContext): O
}
public interface RegisteredTool {
    public val spec: ToolSpec; public val kind: ToolKind
    public fun validateSchema(arguments: JsonObject): List<SchemaViolation>
    context(_: Raise<DecodeFailure>)
    public fun decode(arguments: JsonObject): Any?
    /** Runs decode-validated input; unexpected non-fatal throwables become Failure(TOOL_ERROR) for READ and Uncertain for WRITE (Arrow catch); output encoding happens inside the same catch. */
    context(_: Raise<ToolFailure>)
    public suspend fun execute(decoded: Any?, context: ToolContext): JsonElement
}
```
`ToolResult` and `DecodeResult` are deleted. `RecordingTool`'s behaviour parameter becomes `suspend Raise<ToolFailure>.(I, ToolContext) -> O` (receiver form, because context parameters on function types are not used in the house style); `echoTool(kind, behaviour)` default `{ i, _ -> EchoOutput(i.text) }`. Tests that previously returned `ToolResult.Failure(...)` now `raise(ToolFailure.Failure(...))`; `ToolResult.Uncertain` → `raise(ToolFailure.Uncertain(...))`. Registry tests assert via `either { registered.execute(...) }`.

- [ ] Rewrite `RegisteredToolImpl` with `catch` per house style. Keep the seven registry tests' assertions (schema-vs-serializer, validation, exception mapping READ/WRITE, cancellation propagation, encoding failures READ/WRITE, duplicate registration `require`). Update `TurnEngine` call sites minimally (`either { }` around `execute`/`decode` where the engine consumes them) so the matrix stays green; the full engine rewrite is Task 5. Commit: `refactor(core): tool execution raises ToolFailure`.

### Task 3: Store API on `Raise<StoreFailure>`

**Files:** `session/SessionStore.kt`, `pizco-testing/.../FaultInjectingSessionStore.kt`, `runtime/Session.kt` (`open()`), `runtime/RunResult.kt` (`FailureCodes.STORE_INCOMPATIBLE_FORMAT = "store_incompatible_format"`), tests `InMemorySessionStoreTest`, `FaultInjectingSessionStoreTest`, `RecoveryTest` (format-version test), README error table.

**Interfaces (exact, package `es.wiyarmir.pizco.session`):**
```kotlin
public sealed interface StoreFailure {
    public data class IncompatibleFormat(val found: Int, val expected: Int) : StoreFailure
    /** expectedRevision did not match, or create-if-absent found an existing session. */
    public data class Conflict(val current: Versioned<SessionState>?) : StoreFailure
    public data class Io(val message: String, val cause: Throwable? = null) : StoreFailure
}
public interface SessionStore {
    context(_: Raise<StoreFailure>)
    public suspend fun load(id: SessionId): Versioned<SessionState>?
    /** expectedRevision == null means create; returns the new revision. */
    context(_: Raise<StoreFailure>)
    public suspend fun compareAndSet(id: SessionId, expectedRevision: Long?, state: SessionState): Long
}
```
`CasResult`, `IncompatibleSessionFormatException`, `FaultInjectedException` deleted. `FaultInjectingSessionStore` raises `StoreFailure.Io("injected fault before write #k")` / `("… after write #k")`. `Session.open(): Either<StoreFailure, SessionSnapshot>`. Engine mapping (minimal edits this task, full rewrite in Task 5): `Conflict` → `Failed(STORE_CONFLICT)`, `Io` → `Failed(STORE_ERROR, cause)`, `IncompatibleFormat` → `Failed(STORE_INCOMPATIBLE_FORMAT)`. The former "format exception propagates" test becomes: `open()` returns `Left(IncompatibleFormat(2, 1))` and `send()` returns `Failed(STORE_INCOMPATIBLE_FORMAT)`.

- [ ] Commit: `refactor(core): session store raises StoreFailure`.

### Task 4: Model adapter failures as events

**Files:** `model/ModelAdapter.kt`, `pizco-testing/.../ScriptedModelAdapter.kt`, `ScriptedModelAdapterTest`, `EnforcementTest` (MODEL_ERROR case), engine call site (minimal).

**Interfaces (exact):**
```kotlin
public data class ModelFailure(val code: String, val message: String, val retryable: Boolean = false, val cause: Throwable? = null)
public sealed interface ModelEvent {
    public data class TextDelta(val text: String) : ModelEvent
    public data class Complete(val response: ModelResponse) : ModelEvent
    public data class Failed(val failure: ModelFailure) : ModelEvent
}
/** Emits zero or more TextDelta then exactly one terminal event (Complete or Failed). A flow that throws a non-fatal exception is treated by the runtime as Failed(MODEL_ERROR, cause). */
```
`ModelException` deleted. `ScriptedStep.Fail(failure: ModelFailure, afterDeltas)`; script exhaustion emits `Failed(ModelFailure("script_exhausted", "…"))` instead of throwing. Engine: a `Failed` event → `Failed(MODEL_ERROR)` exactly as the old exception path (same `RunFailure.cause` semantics: cause = `failure.cause`), and any thrown non-fatal exception from the flow → `Failed(MODEL_ERROR, cause = e)` via `catch`.

- [ ] Commit: `refactor(core): model adapters signal failures as events`.

### Task 5: Engine termination via `Raise`, no signal exception

**Files:** `runtime/TurnEngine.kt`, `runtime/ReopenNormalisation.kt`, `runtime/Session.kt`.

**Design (binding):**
- `private class RunFinishedSignal` deleted. Every internal engine function that may terminate the run declares `context(_: Raise<RunResult>)`; `finish(result)` persists (as today) then `raise(result)`. `runLoop` becomes `recover({ loop() }) { terminal: RunResult -> terminal }` where `loop()` has return type `Nothing`.
- `persist { }` is `context(_: Raise<RunResult>) suspend fun persist(transform): SessionState` and converts `StoreFailure` with `withError`/`recover` into `raise(Failed(...))` using the Task 3 mapping; `persistBestEffort` folds `StoreFailure` to a no-op (`either { … }.getOrNull()`), never raises.
- Entry points: `send`/`resume`/`recover` wrap the loop in Arrow `catch({ … }) { e -> hostFailure(e) }` replacing the manual `catch (e: Exception)`; cancellation `try/catch` blocks with `NonCancellable` remain exactly as they are (they are the documented exception). `hostFailure` behaviour unchanged (pause-preserving).
- Tool execution and decode use the Task 2 `Raise` APIs directly inside the engine's `Raise<RunResult>` scope via `recover({ registered.execute(...) }) { f: ToolFailure -> … }` (no `either {}` on the hot path).
- The grep gate in Global Constraints must pass after this task: only cancellation handlers remain as `catch (`.
- All suites unchanged in assertions. Commit: `refactor(core): engine termination via Raise; remove signal exception`.

### Task 6: Docs and cleanup

- [ ] Delete `ArrowSmoke.kt`/test. ADR 0003 `docs/decisions/0003-typed-errors-with-arrow.md`: Status Accepted, Date 2026-09-06; Context (maintainer directive, exception inventory before/after with the grep output), Decision (the four error types, house style, what stays an exception), Consequences (host surface, Swift facade note: context parameters do not export; the facade will wrap `either`), Alternatives (keep exceptions; `Result`). Update ADR 0002 wording where `ToolResult`/exceptions are mentioned; README usage snippet + `ReadmeExampleTest` (tool `execute` with `context(_: Raise<ToolFailure>)`, `open()` returning `Either`), error tables (add `store_incompatible_format`), coordinates. Rulings R-24…R-26 status → `implemented`, R-25 wording updated to Arrow non-fatal semantics. Full matrix. Commit: `docs: typed-error ADR, README for es.wiyarmir.pizco`.

### Task 7: Code style — ktfmt (Google style, 2-space) and editorconfig

**Files:** `gradle/libs.versions.toml`, root `build.gradle.kts`, `pizco-core/build.gradle.kts`, `pizco-testing/build.gradle.kts`, new `.editorconfig`, `.github/workflows/ci.yml`, `README.md` (Building section), every `*.kt` (reformatted), `docs/decisions/rulings.md` (R-27 → implemented).

- [ ] Add the ktfmt Gradle plugin `com.ncorti.ktfmt.gradle` (latest stable from the Gradle plugin portal; record the version) to the catalog and apply it to both modules with `ktfmt { googleStyle() }` (Google style = 2-space indentation, 100 columns). Do not use `kotlinlangStyle()`.
- [ ] `.editorconfig` at the repo root:
```
root = true

[*]
charset = utf-8
end_of_line = lf
indent_size = 2
indent_style = space
insert_final_newline = true
trim_trailing_whitespace = true
max_line_length = 100

[*.md]
trim_trailing_whitespace = false
```
- [ ] Run `./gradlew ktfmtFormat` once and commit the reformat as its own commit (`style: apply ktfmt google style`) so the config commit stays reviewable. Ensure every tracked text file ends with a newline (`git ls-files -z | xargs -0 -I{} sh -c 'tail -c1 "{}" | read -r _ || echo "{}"'` lists offenders; fix them).
- [ ] CI: add `./gradlew ktfmtCheck` as the first Gradle step. README "Building": mention `./gradlew ktfmtFormat` / `ktfmtCheck`.
- [ ] Verify `./gradlew ktfmtCheck` passes and the full matrix is green. Commits: `build: enforce ktfmt google style and editorconfig` then `style: apply ktfmt google style`.
