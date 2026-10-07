# Milestone 4.1 — Generated Operation Sequences Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A kotest-property suite in `pizco-testing` that drives `Session` with generated host operations, scheduled faults and policy conditions, and checks ADR 0002/0004 guarantees against effects recorded by independent fixtures, on five executing targets.

**Architecture:** Two new commonMain fixtures (`LedgerTool`, `CountingStore`) record effects. In commonTest, symbolic `Operation`s are produced by an `Interpreter` from a kotest choice list, executed by a `Harness` over a fresh session per candidate, and judged by a `ReferenceModel` that advances only from operations, conditions and fixture observations, plus `Checks` for per-operation outcomes, trace invariants I1–I6 and the refusal table.

**Tech Stack:** Kotlin 2.4.10 multiplatform, kotlinx-coroutines-test `runTest`, kotest-property 6.2.5 (already pinned on the branch), kotlin.test assertions, existing `Barrier*` fixtures.

**Spec:** `docs/superpowers/specs/2026-10-07-m4-1-generated-sequences-design.md`

## Global Constraints

- Every change passes `./gradlew ktfmtCheck` (run `./gradlew ktfmtFormat` before committing) and `:pizco-testing:jvmTest`; commonMain/commonTest changes also pass `:pizco-testing:testAndroidHostTest :pizco-testing:iosSimulatorArm64Test :pizco-testing:macosArm64Test :pizco-testing:jsNodeTest` and `:pizco-testing:compileTestKotlinIosArm64`.
- No core (`pizco-core`) change unless a defect is found; then it gets its own ruling (spec §5). No new `StoreFailure` subtype; refusals are `StoreFailure.Io("fixture:<slot>")`.
- Public guarantees only: tests use `Session.send/resume/recover/reconcile/open`, `snapshots`, and the fixtures. Nothing `internal` from core.
- The model never reads `SessionSnapshot` to advance; it may capture an `ActionKey` binding from a public result after predicting the pause.
- `ActionId`s are unique across a whole sequence (`call-<n>` from one counter).
- A `StoreRefusal` is never generated in a `CancelRun` script; it targets the first persist after a successful handler return; the next operation after a fired refusal is `Reopen`.
- Random property: `Arb.list(Arb.int(0..255), 1..64)`, `iterations = 200`, `PropTestConfig(seed = 41)`, JVM override via system property `PIZCO_SEQUENCE_SEED`.
- Virtual-time watchdog `withTimeout(10.seconds)` around every barrier await and job join; `runTest(timeout = 120.seconds)` on the property test.
- Conventional-commit subjects. No AI attribution trailers. Decisions go to `docs/decisions/rulings.md`; never into memory or chat only.

## Review Focus

Inputs the spec implies but which the happy paths do not exercise; each has its pinning test in the named task:

1. A `Write` turn with policy `Confirm` whose confirmation is then `Reject`ed and the *same* `op` is written again in a later run with `Allow`: the second attempt must execute (rejection is not a permanent barrier). Pinned in Task 5 (`rejectThenAllowExecutesAgain`).
2. `ThrowAfterCommit` under `deduplicateWrites = false`, recovered with `Succeeded`, then the same `op` written again: a second commit is legal and I3's dedupe-off branch must accept it, while I5 must still find one record per commit. Pinned in Task 5 (`dedupeOffAllowsSecondCommitWithDistinctRecords`).
3. `CancelRun` at *persistence begins* targeted at the `Started` checkpoint, where the delegate never sees the `Started` state: on reopen there may be no record at all for the attempt and the handler was never entered; the guarantee must accept "no execution". The mirror case, *persistence commits*, has a durable `Started` record and no handler entry; the oracle must inspect that record rather than skip the attempt. Pinned in Task 5 (`cancelBeforeStartedPersistLeavesNoExecution`, `cancelAtPersistCommitsInspectsDurableStartedRecord`).
4. An empty or single-integer choice list: the interpreter must produce a one-operation or zero-operation sequence without throwing, and the harness must run it. Pinned in Task 6 (`shortChoiceListsInterpret`).
5. A `Reopen` directly after `Recover(Abort)`: the aborted barrier sits in `completedActions`, the model phase is `Idle`, and a `Reconcile` binding to that step must resolve to the aborted key, not to the run's confirmation key. Pinned in Task 5 (`reconcileAfterAbortBindsAbortedKey`).

---

## File structure

commonMain (`pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/`):

- `LedgerTool.kt` — WRITE tool with append-only event log, fault slots and three barrier hooks.
- `CountingStore.kt` — `SessionStore` decorator: persist count, one-shot refusal, durable read.

commonTest (`pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/`):

- `Operations.kt` — symbolic operation, turn, condition, binding and sequence types; pretty printer.
- `ReferenceModel.kt` — abstract state, `predict`, `advance`.
- `Harness.kt` — programmable adapter, generated policy, fixture stack, executing one operation, observations, bindings, cleanup, diagnostics.
- `Checks.kt` — outcome checks, invariants I1–I6, refusal table, cancellation guarantee.
- `Interpreter.kt` — choice list → `Sequence`, with reachability.
- `Coverage.kt` — required-event counter.
- `GeneratedSequenceTest.kt` — mandatory prefixes, random property, coverage assertion, shrink proof.
- `SeedOverride.kt` (commonTest `expect`) with actuals in `jvmTest`, `androidHostTest`, `appleTest`, `jsTest`.
- `GeneratedRegressionTest.kt` — only if Task 9 finds a defect.

Unit tests for fixtures live next to the existing ones in `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/`.

---

### Task 1: `LedgerTool` fixture

**Files:**
- Create: `pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/LedgerTool.kt`
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/LedgerToolTest.kt`

**Interfaces:**
- Consumes: `Tool`, `ToolContext`, `ToolFailure`, `ToolKind`, `Schema`, `Barrier` (existing).
- Produces:
  - `@Serializable data class LedgerInput(val op: String, val payload: Int)`
  - `@Serializable data class LedgerOutput(val op: String, val ordinal: Int)`
  - `enum class LedgerFault { FAILURE_BEFORE_COMMIT, THROW_BEFORE_COMMIT, THROW_AFTER_COMMIT }`
  - `sealed interface LedgerEvent { val op; val ordinal; val actionId; val runId }` with `Entry(payload)`, `Commit(payload)`, `Return`, `Fault(fault)`
  - `class LedgerTool : Tool<LedgerInput, LedgerOutput>` with `schedule(op, ordinal, fault)`, `fired(op, ordinal): Boolean`, `events: List<LedgerEvent>`, `entries/commits/returns`, `onEntry(op, ordinal): Barrier`, `afterCommit(op, ordinal): Barrier`, `beforeReturn(op, ordinal): Barrier`, `ordinalOf(op): Int` (entries so far for `op`), `ledgerArgs(op, payload): JsonObject`.

- [ ] **Step 1: Write the failing test**

```kotlin
package es.wiyarmir.pizco.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.BudgetSnapshot
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class LedgerToolTest {
  private fun context(actionId: String) =
    ToolContext(
      sessionId = SessionId("s"),
      runId = RunId("r1"),
      actionId = ActionId(actionId),
      idempotencyKey = "ledger_write@1:A",
      budget = BudgetSnapshot(),
    )

  @Test
  fun successRecordsEntryCommitReturnInOrder() = runTest {
    val tool = LedgerTool()
    val out = either { tool.execute(LedgerInput("A", 7), context("c1")) }
    assertEquals(LedgerOutput("A", 0), out.getOrNull())
    val kinds = tool.events.map { it::class.simpleName }
    assertEquals(listOf("Entry", "Commit", "Return"), kinds)
    assertEquals(ActionId("c1"), tool.commits.single().actionId)
    assertEquals(1, tool.ordinalOf("A"))
    assertEquals(0, tool.ordinalOf("B"))
  }

  @Test
  fun failureBeforeCommitRaisesAndDoesNotCommit() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 0, LedgerFault.FAILURE_BEFORE_COMMIT)
    val out = either { tool.execute(LedgerInput("A", 1), context("c1")) }
    assertIs<ToolFailure.Failure>(out.leftOrNull())
    assertTrue(tool.commits.isEmpty())
    assertTrue(tool.fired("A", 0))
    assertEquals(listOf("Entry", "Fault"), tool.events.map { it::class.simpleName })
  }

  @Test
  fun throwAfterCommitCommitsThenThrows() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 0, LedgerFault.THROW_AFTER_COMMIT)
    assertFailsWith<LedgerFaultException> {
      either { tool.execute(LedgerInput("A", 1), context("c1")) }
    }
    assertEquals(1, tool.commits.size)
    assertTrue(tool.returns.isEmpty())
    assertTrue(tool.fired("A", 0))
  }

  @Test
  fun unscheduledSlotIsNotFiredAndSecondOrdinalIsIndependent() = runTest {
    val tool = LedgerTool()
    tool.schedule("A", 1, LedgerFault.THROW_BEFORE_COMMIT)
    either { tool.execute(LedgerInput("A", 1), context("c1")) }
    assertEquals(false, tool.fired("A", 0))
    assertEquals(false, tool.fired("A", 1))
    assertFailsWith<LedgerFaultException> {
      either { tool.execute(LedgerInput("A", 2), context("c2")) }
    }
    assertTrue(tool.fired("A", 1))
    assertEquals(1, tool.commits.size)
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :pizco-testing:jvmTest --tests '*LedgerToolTest*' -q`
Expected: compilation error, `LedgerTool` unresolved.

- [ ] **Step 3: Write the fixture**

```kotlin
package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.Tool
import es.wiyarmir.pizco.tool.ToolContext
import es.wiyarmir.pizco.tool.ToolFailure
import es.wiyarmir.pizco.tool.ToolKind
import es.wiyarmir.pizco.tool.ValidationResult
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable public data class LedgerInput(val op: String, val payload: Int)

@Serializable public data class LedgerOutput(val op: String, val ordinal: Int)

public val LEDGER_SCHEMA: Schema.Obj =
  Schema.Obj(mapOf("op" to Schema.Str(maxLength = 8), "payload" to Schema.Int()))

public fun ledgerArgs(op: String, payload: Int): JsonObject = buildJsonObject {
  put("op", op)
  put("payload", payload)
}

public enum class LedgerFault {
  FAILURE_BEFORE_COMMIT,
  THROW_BEFORE_COMMIT,
  THROW_AFTER_COMMIT,
}

/** Thrown by [LedgerTool] for the two `THROW_*` slots; the runtime converts it to `Uncertain`. */
public class LedgerFaultException(public val op: String, public val ordinal: Int) :
  RuntimeException("ledger fault on $op#$ordinal")

public sealed interface LedgerEvent {
  public val op: String
  public val ordinal: Int
  public val actionId: ActionId
  public val runId: RunId

  public data class Entry(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
    val payload: Int,
  ) : LedgerEvent

  public data class Commit(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
    val payload: Int,
  ) : LedgerEvent

  public data class Return(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
  ) : LedgerEvent

  public data class Fault(
    override val op: String,
    override val ordinal: Int,
    override val actionId: ActionId,
    override val runId: RunId,
    val fault: LedgerFault,
  ) : LedgerEvent
}

/**
 * A WRITE tool whose domain effect is an append-only commit log. Per execution it records Entry,
 * then fires a scheduled before-commit fault, then Commit, then a scheduled after-commit fault,
 * then Return. Nothing is keyed, overwritten or deduplicated, so a duplicate runtime write is
 * visible as two Commit events for one `op`. Operation identity is `op` alone (via
 * [operationKey]); the payload varies freely. Assumes the single-threaded `runTest` dispatcher,
 * like [Barrier].
 */
public class LedgerTool : Tool<LedgerInput, LedgerOutput> {
  override val name: String = "ledger_write"
  override val version: Int = 1
  override val description: String = "appends to the test ledger"
  override val kind: ToolKind = ToolKind.WRITE
  override val inputSerializer: KSerializer<LedgerInput> = LedgerInput.serializer()
  override val outputSerializer: KSerializer<LedgerOutput> = LedgerOutput.serializer()
  override val inputSchema: Schema.Obj = LEDGER_SCHEMA

  private val _events = mutableListOf<LedgerEvent>()
  private val slots = HashMap<Pair<String, Int>, LedgerFault>()
  private val firedSlots = HashSet<Pair<String, Int>>()
  private val entryBarriers = HashMap<Pair<String, Int>, Barrier>()
  private val commitBarriers = HashMap<Pair<String, Int>, Barrier>()
  private val returnBarriers = HashMap<Pair<String, Int>, Barrier>()

  public val events: List<LedgerEvent>
    get() = _events

  public val entries: List<LedgerEvent.Entry>
    get() = _events.filterIsInstance<LedgerEvent.Entry>()

  public val commits: List<LedgerEvent.Commit>
    get() = _events.filterIsInstance<LedgerEvent.Commit>()

  public val returns: List<LedgerEvent.Return>
    get() = _events.filterIsInstance<LedgerEvent.Return>()

  /** Number of handler entries recorded for [op] so far; the next entry gets this ordinal. */
  public fun ordinalOf(op: String): Int = entries.count { it.op == op }

  public fun schedule(op: String, ordinal: Int, fault: LedgerFault) {
    slots[op to ordinal] = fault
  }

  public fun fired(op: String, ordinal: Int): Boolean = (op to ordinal) in firedSlots

  public fun onEntry(op: String, ordinal: Int): Barrier =
    Barrier().also { entryBarriers[op to ordinal] = it }

  public fun afterCommit(op: String, ordinal: Int): Barrier =
    Barrier().also { commitBarriers[op to ordinal] = it }

  public fun beforeReturn(op: String, ordinal: Int): Barrier =
    Barrier().also { returnBarriers[op to ordinal] = it }

  override fun validate(input: LedgerInput): ValidationResult = ValidationResult.Valid

  override fun operationKey(input: LedgerInput): String = input.op

  context(raise: Raise<ToolFailure>)
  override suspend fun execute(input: LedgerInput, context: ToolContext): LedgerOutput {
    val op = input.op
    val ordinal = ordinalOf(op)
    val slot = op to ordinal
    _events += LedgerEvent.Entry(op, ordinal, context.actionId, context.runId, input.payload)
    entryBarriers.remove(slot)?.arrive()
    val fault = slots[slot]
    if (fault == LedgerFault.FAILURE_BEFORE_COMMIT) {
      fire(slot, fault, context)
      raise.raise(
        ToolFailure.Failure(code = "ledger_refused", message = "scheduled failure before commit")
      )
    }
    if (fault == LedgerFault.THROW_BEFORE_COMMIT) {
      fire(slot, fault, context)
      throw LedgerFaultException(op, ordinal)
    }
    _events += LedgerEvent.Commit(op, ordinal, context.actionId, context.runId, input.payload)
    commitBarriers.remove(slot)?.arrive()
    if (fault == LedgerFault.THROW_AFTER_COMMIT) {
      fire(slot, fault, context)
      throw LedgerFaultException(op, ordinal)
    }
    returnBarriers.remove(slot)?.arrive()
    _events += LedgerEvent.Return(op, ordinal, context.actionId, context.runId)
    return LedgerOutput(op, ordinal)
  }

  private fun fire(slot: Pair<String, Int>, fault: LedgerFault, context: ToolContext) {
    firedSlots += slot
    _events += LedgerEvent.Fault(slot.first, slot.second, context.actionId, context.runId, fault)
  }
}
```

Note the `BudgetSnapshot()` call in the test: check `pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/budget/Budgets.kt` for its constructor; if it has no no-arg constructor, construct it with the defaults that file shows (all counters zero).

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*LedgerToolTest*' -q`
Expected: PASS, four tests.

- [ ] **Step 5: Commit**

```bash
git add pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/LedgerTool.kt pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/LedgerToolTest.kt
git commit -m "test: add LedgerTool fixture with append-only commit log and fault slots"
```

---

### Task 2: `CountingStore` fixture

**Files:**
- Create: `pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/CountingStore.kt`
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/CountingStoreTest.kt`

**Interfaces:**
- Consumes: `SessionStore`, `StoreFailure`, `Versioned`, `SessionState`, `InMemorySessionStore`.
- Produces: `class CountingStore(delegate: SessionStore) : SessionStore` with `persistCount: Int`, `lastAcknowledgedRevision: Long?`, `refuseNext(slotId: String)`, `refusals: List<String>` (fired slot ids), `suspend fun durable(id: SessionId): Versioned<SessionState>?`.

- [ ] **Step 1: Write the failing test**

```kotlin
package es.wiyarmir.pizco.testing

import arrow.core.raise.either
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class CountingStoreTest {
  private val id = SessionId("s")
  private fun state(n: Int) = SessionState(sessionId = id, modelId = "m", droppedMessages = n)

  @Test
  fun countsAcknowledgedPersistsAndExposesDurableState() = runTest {
    val store = CountingStore(InMemorySessionStore())
    val first = either { store.compareAndSet(id, null, state(1)) }
    assertEquals(1, store.persistCount)
    assertEquals(first.getOrNull()!!.revision, store.lastAcknowledgedRevision)
    assertEquals(1, store.durable(id)!!.value.droppedMessages)
  }

  @Test
  fun refuseNextFiresOnceAndDoesNotWrite() = runTest {
    val store = CountingStore(InMemorySessionStore())
    either { store.compareAndSet(id, null, state(1)) }
    val rev = store.lastAcknowledgedRevision
    store.refuseNext("slot-1")
    val refused = either { store.compareAndSet(id, rev, state(2)) }
    val failure = assertIs<StoreFailure.Io>(refused.leftOrNull())
    assertEquals("fixture:slot-1", failure.message)
    assertEquals(listOf("slot-1"), store.refusals)
    assertEquals(1, store.persistCount)
    assertEquals(1, store.durable(id)!!.value.droppedMessages)
    val ok = either { store.compareAndSet(id, rev, state(3)) }
    assertNull(ok.leftOrNull())
    assertEquals(2, store.persistCount)
  }
}
```

Check `SessionStore.compareAndSet`'s exact parameter list in `pizco-core/src/commonMain/kotlin/es/wiyarmir/pizco/session/SessionStore.kt:59` before writing; the test above assumes `(id, expectedRevision: Long?, state)` returning `Versioned<SessionState>`. Adjust the test to the real signature, not the other way round.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :pizco-testing:jvmTest --tests '*CountingStoreTest*' -q`
Expected: compilation error, `CountingStore` unresolved.

- [ ] **Step 3: Write the fixture**

```kotlin
package es.wiyarmir.pizco.testing

import arrow.core.raise.Raise
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned

/**
 * Counts acknowledged persists, refuses the next persist on demand with a recognisable
 * `StoreFailure.Io("fixture:<slot>")`, and exposes the delegate's durable state directly so a test
 * can tell what was written from what the engine was told. Composable under [BarrierStore].
 * Assumes the single-threaded `runTest` dispatcher.
 */
public class CountingStore(private val delegate: SessionStore) : SessionStore {
  private var pendingRefusal: String? = null
  private val _refusals = mutableListOf<String>()

  public var persistCount: Int = 0
    private set

  public var lastAcknowledgedRevision: Long? = null
    private set

  public val refusals: List<String>
    get() = _refusals

  public fun refuseNext(slotId: String) {
    pendingRefusal = slotId
  }

  /** The delegate's current durable state, bypassing refusals and any wrapping barrier. */
  public suspend fun durable(id: SessionId): Versioned<SessionState>? =
    arrow.core.raise.either { delegate.load(id) }.getOrNull()

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? = delegate.load(id)

  context(raise: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Versioned<SessionState> {
    pendingRefusal?.let { slot ->
      pendingRefusal = null
      _refusals += slot
      raise.raise(StoreFailure.Io("fixture:$slot"))
    }
    val result = delegate.compareAndSet(id, expectedRevision, state)
    persistCount += 1
    lastAcknowledgedRevision = result.revision
    return result
  }
}
```

Match `compareAndSet`'s parameter names and return type to `SessionStore` exactly.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*CountingStoreTest*' -q`
Expected: PASS, two tests.

- [ ] **Step 5: Commit**

```bash
git add pizco-testing/src/commonMain/kotlin/es/wiyarmir/pizco/testing/CountingStore.kt pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/CountingStoreTest.kt
git commit -m "test: add CountingStore fixture with one-shot refusal and durable read"
```

---

### Task 3: Symbolic operations and the reference model

**Files:**
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/Operations.kt`
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/ReferenceModel.kt`
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/ReferenceModelTest.kt`

**Interfaces:**
- Consumes: `LedgerFault` (Task 1).
- Produces: everything in `Operations.kt` below, and `ReferenceModel` with `predict(step, op): Prediction`, `advance(step, op, prediction, obs: Observations)`, `phase`, `attempts`, `authorizations`, `legalKinds()`, `bind(step, key)`, `keyOf(binding)`.

- [ ] **Step 1: Write `Operations.kt`** (pure data; no test of its own beyond the model test)

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault

enum class Policy { ALLOW, DENY, CONFIRM }

sealed interface Fault {
  data object NoFault : Fault

  data class Ledger(val fault: LedgerFault) : Fault

  /** The first persist after this attempt's successful return is refused. */
  data object StoreRefusal : Fault
}

sealed interface Turn {
  data object Text : Turn

  data object Ask : Turn

  data object Read : Turn

  data class Write(val op: String, val policy: Policy, val fault: Fault) : Turn

  data object ModelError : Turn
}

/** One run's adapter programme. Always ends with Text, Ask or ModelError. */
data class Script(val turns: List<Turn>) {
  init {
    require(turns.isNotEmpty())
    require(turns.last() is Turn.Text || turns.last() is Turn.Ask || turns.last() is Turn.ModelError)
  }
}

enum class Resolution { SUCCEEDED, DID_NOT_HAPPEN, ABORT }

enum class BarrierPoint {
  WRITE_STARTS,
  DOMAIN_COMMITS,
  TOOL_RETURNS,
  PERSIST_BEGINS,
  PERSIST_COMMITS,
  RESULT_DELIVERED,
}

/** How a decision names the thing it targets. Steps are 1-based indices into the sequence. */
sealed interface Binding {
  /** The key captured at [step] (a confirmation, a recovery or an aborted barrier). */
  data class FromStep(val step: Int) : Binding

  /** A key that no record carries. */
  data object Unknown : Binding
}

sealed interface Operation {
  data class Send(val script: Script) : Operation

  data class Approve(val confirmation: Binding) : Operation

  data class Reject(val confirmation: Binding) : Operation

  data class Recover(val recovery: Binding, val resolution: Resolution) : Operation

  data class Reconcile(val target: Binding, val resolution: Resolution) : Operation

  /** [overlap] is an optional illegal call issued while the run is held at the barrier. */
  data class CancelRun(val script: Script, val barrier: BarrierPoint, val overlap: Operation?) :
    Operation

  data object Reopen : Operation
}

data class Sequence(val dedupe: Boolean, val operations: List<Operation>)

fun Sequence.render(): String = buildString {
  appendLine("dedupe = ${if (dedupe) "on" else "off"}")
  operations.forEachIndexed { i, op -> appendLine("${i + 1}. $op") }
}
```

- [ ] **Step 2: Write the failing model test**

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReferenceModelTest {
  private fun write(op: String, policy: Policy = Policy.ALLOW, fault: Fault = Fault.NoFault) =
    Turn.Write(op, policy, fault)

  private fun script(vararg turns: Turn) = Script(turns.toList() + Turn.Text)

  @Test
  fun allowedWriteIsPredictedToEnterAndCommit() {
    val m = ReferenceModel(dedupe = true)
    val p = m.predict(1, Operation.Send(script(write("A"))))
    assertEquals(listOf(PredictedEntry("A", 0, commits = true, fault = Fault.NoFault)), p.entries)
    assertEquals(Phase.IDLE, p.phaseAfter)
    m.advance(1, Operation.Send(script(write("A"))), p, Observations.of(p))
    assertEquals(AttemptStatus.COMMITTED, m.attempts.single().status)
  }

  @Test
  fun confirmPausesAndApproveExecutes() {
    val m = ReferenceModel(dedupe = true)
    val send = Operation.Send(script(write("A", Policy.CONFIRM)))
    val p1 = m.predict(1, send)
    assertTrue(p1.entries.isEmpty())
    assertEquals(Phase.AWAITING_CONFIRMATION, p1.phaseAfter)
    m.advance(1, send, p1, Observations.of(p1))
    m.bind(1, ActionKey("k1"))
    assertEquals(setOf(Kind.APPROVE, Kind.REJECT, Kind.RECONCILE, Kind.SEND, Kind.RECOVER, Kind.REOPEN), m.legalKinds())
    val approve = Operation.Approve(Binding.FromStep(1))
    val p2 = m.predict(2, approve)
    assertEquals(1, p2.entries.size)
    assertEquals(Phase.IDLE, p2.phaseAfter)
    m.advance(2, approve, p2, Observations.of(p2))
    assertEquals(Authorization.APPROVED, m.authorizations[1])
  }

  @Test
  fun unresolvedBarrierRefusesRepeatRegardlessOfDedupe() {
    for (dedupe in listOf(true, false)) {
      val m = ReferenceModel(dedupe)
      val s1 = Operation.Send(script(write("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT))))
      val p1 = m.predict(1, s1)
      assertEquals(Phase.RECOVERY_REQUIRED, p1.phaseAfter)
      m.advance(1, s1, p1, Observations.of(p1))
      m.bind(1, ActionKey("k1"))
      val abort = Operation.Recover(Binding.FromStep(1), Resolution.ABORT)
      val p2 = m.predict(2, abort)
      m.advance(2, abort, p2, Observations.of(p2))
      assertEquals(AttemptStatus.UNRESOLVED, m.attempts.single().status)
      val s2 = Operation.Send(script(write("A")))
      val p3 = m.predict(3, s2)
      assertTrue(p3.entries.isEmpty(), "dedupe=$dedupe")
      assertEquals(listOf("unresolved_write"), p3.refusedCodes)
    }
  }

  @Test
  fun dedupeOnReusesCommittedAndDedupeOffExecutesAgain() {
    val on = ReferenceModel(dedupe = true)
    val off = ReferenceModel(dedupe = false)
    for (m in listOf(on, off)) {
      val s = Operation.Send(script(write("A")))
      val p = m.predict(1, s)
      m.advance(1, s, p, Observations.of(p))
    }
    val again = Operation.Send(script(write("A")))
    assertTrue(on.predict(2, again).entries.isEmpty())
    assertEquals(1, on.predict(2, again).reused.size)
    assertEquals(1, off.predict(2, again).entries.size)
    assertEquals(1, off.predict(2, again).entries.single().ordinal)
  }

  @Test
  fun illegalApproveWhenIdleIsPredictedAsRefusal() {
    val m = ReferenceModel(dedupe = true)
    val p = m.predict(1, Operation.Approve(Binding.Unknown))
    assertEquals(Refusal.INVALID_RESUME, p.refusal)
    assertFalse(p.entries.isNotEmpty())
  }
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `./gradlew :pizco-testing:jvmTest --tests '*ReferenceModelTest*' -q`
Expected: compilation error, `ReferenceModel` unresolved.

- [ ] **Step 4: Write `ReferenceModel.kt`**

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.testing.LedgerFault

enum class Phase {
  IDLE,
  AWAITING_CONFIRMATION,
  RECOVERY_REQUIRED,
  HELD,
}

enum class Kind {
  SEND,
  APPROVE,
  REJECT,
  RECOVER,
  RECONCILE,
  CANCEL_RUN,
  REOPEN,
}

enum class Authorization {
  PENDING,
  APPROVED,
  REJECTED,
  SUPERSEDED,
}

enum class AttemptStatus {
  IN_FLIGHT,
  COMMITTED,
  NOT_COMMITTED,
  REFUSED,
  UNRESOLVED,
  REUSED,
}

/** One predicted or recorded attempt at executing an `op`. [step] is the step that authorised it. */
data class Attempt(
  val op: String,
  val ordinal: Int,
  val step: Int,
  var status: AttemptStatus,
  var refusedCode: String? = null,
  /** The step whose captured key identifies this attempt's record (confirmation or recovery). */
  var keyStep: Int? = null,
  /** Whether a domain commit was observed (or, in a simulation, predicted) for this attempt. */
  var committed: Boolean = false,
  /** For an approved write, the confirmation step whose authorization permitted it. */
  val authorizedBy: Int? = null,
)

enum class Refusal {
  INVALID_RESUME,
  BUSY,
  RECONCILE_BUSY,
  RECONCILE_NOT_FOUND,
  RECONCILE_NOT_UNRESOLVED,
}

data class PredictedEntry(val op: String, val ordinal: Int, val commits: Boolean, val fault: Fault)

/** What one Write turn of the active script is predicted to do, keyed by its absolute turn index. */
sealed interface TurnOutcome {
  data class Entry(val entry: PredictedEntry) : TurnOutcome

  data object Reused : TurnOutcome

  data class Refused(val code: String) : TurnOutcome

  data object Confirm : TurnOutcome
}

/**
 * What the model expects an operation to do, computed before it runs from the model state and the
 * operation's conditions. [storeRefusalFires] is true when the executed path reaches a successful
 * return of a `StoreRefusal` write. [turnOutcomes] is keyed by absolute index into the active
 * script, so the harness can program exactly the turns from [startIndex] onward and schedule
 * faults for exactly the entries predicted; turns after a pause are absent.
 */
data class Prediction(
  val refusal: Refusal? = null,
  val entries: List<PredictedEntry> = emptyList(),
  val reused: List<String> = emptyList(),
  val refusedCodes: List<String> = emptyList(),
  val phaseAfter: Phase,
  /** The entry (if any) whose ledger fault fires and pauses the run. */
  val pausesOn: PredictedEntry? = null,
  val storeRefusalFires: Boolean = false,
  /** A new confirmation or recovery binding will be captured at this step. */
  val captures: Boolean = false,
  val turnOutcomes: Map<Int, TurnOutcome> = emptyMap(),
  /** First script index the harness must program for this operation (0 for a new run). */
  val startIndex: Int = 0,
  /** Script index the run pauses at, when [phaseAfter] is a paused phase. */
  val pauseIndex: Int? = null,
)

/** Fixture observations the harness collected while one operation ran. */
data class Observations(
  val entries: List<Pair<String, Int>>,
  val commits: List<Pair<String, Int>>,
  val returns: List<Pair<String, Int>>,
  val ledgerFaultsFired: List<Pair<String, Int>>,
  val storeRefusalsFired: Int,
  val persistAcks: Int,
) {
  companion object {
    /** Observations exactly as a prediction expects them; used by the interpreter and unit tests. */
    fun of(p: Prediction): Observations =
      Observations(
        entries = p.entries.map { it.op to it.ordinal },
        commits = p.entries.filter { it.commits }.map { it.op to it.ordinal },
        returns =
          p.entries.filter { it.fault == Fault.NoFault || it.fault == Fault.StoreRefusal }.map {
            it.op to it.ordinal
          },
        ledgerFaultsFired = p.entries.filter { it.fault is Fault.Ledger }.map { it.op to it.ordinal },
        storeRefusalsFired = if (p.storeRefusalFires) 1 else 0,
        persistAcks = 0,
      )
  }
}

class ReferenceModel(val dedupe: Boolean) {
  var phase: Phase = Phase.IDLE
    private set

  /** Step that produced the current confirmation / recovery binding. */
  var pausedAtStep: Int? = null
    private set

  val attempts: MutableList<Attempt> = mutableListOf()
  val authorizations: MutableMap<Int, Authorization> = mutableMapOf()
  private val keys: MutableMap<Int, ActionKey> = mutableMapOf()

  /** The active run's script and the index of the next turn to run (the cursor). */
  var activeScript: List<Turn> = emptyList()
    private set

  var cursor: Int = 0
    private set

  /** Index of the Write the active run is paused on, when paused. */
  var pausedIndex: Int? = null
    private set

  private var pendingReopen: Boolean = false

  fun bind(step: Int, key: ActionKey) {
    keys[step] = key
  }

  fun keyOf(binding: Binding): ActionKey? =
    when (binding) {
      is Binding.FromStep -> keys[binding.step]
      Binding.Unknown -> null
    }

  fun stepsWithBindings(): Set<Int> = keys.keys

  fun unresolvedSteps(): List<Int> =
    attempts.filter { it.status == AttemptStatus.UNRESOLVED && it.keyStep != null }.map { it.keyStep!! }

  fun legalKinds(): Set<Kind> =
    when {
      pendingReopen -> setOf(Kind.REOPEN)
      phase == Phase.HELD -> emptySet()
      else -> Kind.entries.toSet()
    }

  fun markHeld() {
    phase = Phase.HELD
  }

  // ---- prediction ---------------------------------------------------------------------------

  fun predict(step: Int, op: Operation): Prediction =
    when {
      phase == Phase.HELD && op is Operation.Reconcile -> Prediction(refusal = Refusal.RECONCILE_BUSY, phaseAfter = phase)
      phase == Phase.HELD && op != Operation.Reopen -> Prediction(refusal = Refusal.BUSY, phaseAfter = phase)
      else ->
        when (op) {
          is Operation.Send -> predictRun(op.script.turns)
          is Operation.Approve -> predictDecision(op.confirmation, approve = true)
          is Operation.Reject -> predictDecision(op.confirmation, approve = false)
          is Operation.Recover -> predictRecover(op.recovery, op.resolution)
          is Operation.Reconcile -> predictReconcile(op.target)
          is Operation.CancelRun -> predictRun(op.script.turns).copy(phaseAfter = Phase.HELD)
          Operation.Reopen -> Prediction(phaseAfter = if (pendingReopen) Phase.RECOVERY_REQUIRED else phase, captures = pendingReopen)
        }
    }

  private fun predictRun(turns: List<Turn>): Prediction {
    if (phase != Phase.IDLE) return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    return walk(turns, startIndex = 0, simulated = attempts.map { it.copy() }.toMutableList(), acc = Acc())
  }

  /** Accumulates a prediction while walking; carried through continuations. */
  private class Acc {
    val entries = mutableListOf<PredictedEntry>()
    val reused = mutableListOf<String>()
    val refused = mutableListOf<String>()
    val turnOutcomes = mutableMapOf<Int, TurnOutcome>()
  }

  private fun Acc.done(phaseAfter: Phase, startIndex: Int, pauseIndex: Int? = null, pausesOn: PredictedEntry? = null, storeRefusal: Boolean = false, captures: Boolean = false) =
    Prediction(entries = entries.toList(), reused = reused.toList(), refusedCodes = refused.toList(), phaseAfter = phaseAfter, pausesOn = pausesOn, storeRefusalFires = storeRefusal, captures = captures, turnOutcomes = turnOutcomes.toMap(), startIndex = startIndex, pauseIndex = pauseIndex)

  /** Walks [turns] from [startIndex] against [simulated] attempts, which continuations share. */
  private fun walk(turns: List<Turn>, startIndex: Int, simulated: MutableList<Attempt>, acc: Acc): Prediction {
    for (i in startIndex until turns.size) {
      when (val turn = turns[i]) {
        Turn.Text, Turn.Ask, Turn.ModelError -> return acc.done(Phase.IDLE, startIndex)
        Turn.Read -> {}
        is Turn.Write -> {
          if (turn.policy == Policy.DENY) {
            acc.refused += "denied"
            acc.turnOutcomes[i] = TurnOutcome.Refused("denied")
            continue
          }
          if (turn.policy == Policy.CONFIRM) {
            acc.turnOutcomes[i] = TurnOutcome.Confirm
            return acc.done(Phase.AWAITING_CONFIRMATION, startIndex, pauseIndex = i, captures = true)
          }
          val pause = execute(i, turn, simulated, acc)
          if (pause != null) return pause.copy(startIndex = startIndex)
        }
      }
    }
    error("script did not end with a terminal turn")
  }

  /** Simulates executing an allowed or approved Write at script index [i]; a pausing Prediction or null. */
  private fun execute(i: Int, turn: Turn.Write, simulated: MutableList<Attempt>, acc: Acc): Prediction? {
    val prior = simulated.filter { it.op == turn.op }
    if (prior.any { it.status == AttemptStatus.UNRESOLVED }) {
      acc.refused += "unresolved_write"
      acc.turnOutcomes[i] = TurnOutcome.Refused("unresolved_write")
      return null
    }
    if (dedupe && prior.any { it.status == AttemptStatus.COMMITTED }) {
      acc.reused += turn.op
      acc.turnOutcomes[i] = TurnOutcome.Reused
      return null
    }
    val ordinal = simulated.count { it.op == turn.op && it.status in ENTERED }
    val fault = turn.fault
    val commits = fault == Fault.NoFault || fault == Fault.StoreRefusal || fault == Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)
    val entry = PredictedEntry(turn.op, ordinal, commits, fault)
    acc.entries += entry
    acc.turnOutcomes[i] = TurnOutcome.Entry(entry)
    val status =
      when (fault) {
        Fault.NoFault -> AttemptStatus.COMMITTED
        Fault.StoreRefusal -> AttemptStatus.UNRESOLVED
        is Fault.Ledger ->
          when (fault.fault) {
            LedgerFault.FAILURE_BEFORE_COMMIT -> AttemptStatus.NOT_COMMITTED
            LedgerFault.THROW_BEFORE_COMMIT, LedgerFault.THROW_AFTER_COMMIT -> AttemptStatus.UNRESOLVED
          }
      }
    simulated += Attempt(turn.op, ordinal, -1, status, committed = commits)
    return when {
      fault is Fault.Ledger && fault.fault != LedgerFault.FAILURE_BEFORE_COMMIT ->
        acc.done(Phase.RECOVERY_REQUIRED, 0, pauseIndex = i, pausesOn = entry, captures = true)
      fault == Fault.StoreRefusal -> acc.done(Phase.RECOVERY_REQUIRED, 0, pauseIndex = i, pausesOn = entry, storeRefusal = true)
      else -> null
    }
  }

  private fun predictDecision(binding: Binding, approve: Boolean): Prediction {
    if (phase != Phase.AWAITING_CONFIRMATION) return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    if (binding !is Binding.FromStep || binding.step != pausedAtStep) return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    val i = pausedIndex!!
    val write = activeScript[i] as Turn.Write
    val simulated = attempts.map { it.copy() }.toMutableList()
    val acc = Acc()
    if (!approve) {
      acc.refused += "denied_by_user"
      acc.turnOutcomes[i] = TurnOutcome.Refused("denied_by_user")
      return walk(activeScript, i + 1, simulated, acc)
    }
    // The approved write executes against the state as it is now, then the remainder continues
    // with that write's simulated effect in place (Confirm(A) then Allow(A) deduplicates).
    val pause = execute(i, write, simulated, acc)
    if (pause != null) return pause.copy(startIndex = i + 1)
    return walk(activeScript, i + 1, simulated, acc)
  }

  private fun predictRecover(binding: Binding, resolution: Resolution): Prediction {
    if (phase != Phase.RECOVERY_REQUIRED) return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    if (binding !is Binding.FromStep || binding.step != pausedAtStep) return Prediction(refusal = Refusal.INVALID_RESUME, phaseAfter = phase)
    if (resolution == Resolution.ABORT) return Prediction(phaseAfter = Phase.IDLE)
    // Apply the resolution to the simulated copy before walking the remainder, so a later Write
    // of the same op in this run sees Committed/NotCommitted, not Unresolved.
    val simulated = attempts.map { it.copy() }.toMutableList()
    simulated.single { it.status == AttemptStatus.UNRESOLVED && it.keyStep == pausedAtStep }.status =
      if (resolution == Resolution.SUCCEEDED) AttemptStatus.COMMITTED else AttemptStatus.NOT_COMMITTED
    return walk(activeScript, pausedIndex!! + 1, simulated, Acc())
  }

  private fun predictReconcile(target: Binding): Prediction {
    if (target !is Binding.FromStep) return Prediction(refusal = Refusal.RECONCILE_NOT_FOUND, phaseAfter = phase)
    val unresolvedInCompleted = attempts.any { it.status == AttemptStatus.UNRESOLVED && it.keyStep == target.step } && target.step != pausedAtStep
    if (unresolvedInCompleted) return Prediction(phaseAfter = phase)
    if (keys[target.step] == null) return Prediction(refusal = Refusal.RECONCILE_NOT_FOUND, phaseAfter = phase)
    return Prediction(refusal = Refusal.RECONCILE_NOT_UNRESOLVED, phaseAfter = phase)
  }

  /** The ledger-consistent resolutions for the attempt bound at [step] (spec: no false resolutions). */
  fun truthfulResolutions(step: Int): List<Resolution> {
    val attempt = attempts.firstOrNull { it.status == AttemptStatus.UNRESOLVED && it.keyStep == step } ?: return listOf(Resolution.ABORT)
    return if (attempt.committed) listOf(Resolution.SUCCEEDED, Resolution.ABORT) else listOf(Resolution.DID_NOT_HAPPEN, Resolution.ABORT)
  }

  // ---- advancing ----------------------------------------------------------------------------

  fun advance(step: Int, op: Operation, p: Prediction, obs: Observations) {
    if (p.refusal != null) return
    when (op) {
      is Operation.Send -> {
        activeScript = op.script.turns
        record(step, p, obs)
        settle(step, p)
      }
      is Operation.CancelRun -> {
        activeScript = op.script.turns
        // Every predicted attempt of a cancelled run stays IN_FLIGHT, whatever the fixtures saw:
        // a Started record can be durable before the handler is entered, and only the
        // cancellation oracle (Checks.cancellation) may settle these from durable evidence.
        record(step, p, obs, cancelled = true)
        phase = Phase.HELD
      }
      is Operation.Approve -> {
        authorizations[pausedAtStep!!] = Authorization.APPROVED
        record(step, p, obs, authorizedBy = pausedAtStep)
        settle(step, p)
      }
      is Operation.Reject -> {
        authorizations[pausedAtStep!!] = Authorization.REJECTED
        record(step, p, obs)
        settle(step, p)
      }
      is Operation.Recover -> {
        val attempt = attempts.single { it.keyStep == pausedAtStep && it.status == AttemptStatus.UNRESOLVED }
        when (op.resolution) {
          Resolution.SUCCEEDED -> attempt.status = AttemptStatus.COMMITTED
          Resolution.DID_NOT_HAPPEN -> attempt.status = AttemptStatus.NOT_COMMITTED
          Resolution.ABORT -> {}
        }
        if (op.resolution == Resolution.ABORT) {
          phase = Phase.IDLE
          pausedAtStep = null
          pausedIndex = null
          cursor = activeScript.size
        } else {
          record(step, p, obs)
          settle(step, p)
        }
      }
      is Operation.Reconcile -> {
        val target = op.target as Binding.FromStep
        val attempt = attempts.single { it.keyStep == target.step && it.status == AttemptStatus.UNRESOLVED }
        attempt.status = if (op.resolution == Resolution.SUCCEEDED) AttemptStatus.COMMITTED else AttemptStatus.NOT_COMMITTED
      }
      Operation.Reopen -> {
        if (pendingReopen) {
          // Retarget the exact pending attempt (the one keyed to the refused run's step) to this
          // reopen step, which is where the harness binds the recovery key it read from the
          // reopened snapshot. pausedIndex is untouched, so predictRecover continues the script.
          val pending = attempts.single { it.status == AttemptStatus.UNRESOLVED && it.keyStep == pausedAtStep }
          pending.keyStep = step
          pausedAtStep = step
          pendingReopen = false
        }
        // A held run is settled by Checks.cancellation via settleAfterCancel, not here.
      }
    }
  }

  /** Moves phase, cursor and bindings according to the prediction's pause, or to idle. */
  private fun settle(step: Int, p: Prediction) {
    if (p.phaseAfter == Phase.IDLE || p.pauseIndex == null) {
      if (phase == Phase.AWAITING_CONFIRMATION) authorizations.putIfAbsent(pausedAtStep!!, Authorization.SUPERSEDED)
      phase = Phase.IDLE
      pausedAtStep = null
      pausedIndex = null
      cursor = activeScript.size
      if (p.storeRefusalFires) pendingReopen = true
      return
    }
    pausedIndex = p.pauseIndex
    cursor = p.pauseIndex + 1
    pausedAtStep = step
    phase = p.phaseAfter
    if (p.phaseAfter == Phase.AWAITING_CONFIRMATION) authorizations[step] = Authorization.PENDING
    if (p.phaseAfter == Phase.RECOVERY_REQUIRED) attempts.last { it.op == p.pausesOn!!.op }.keyStep = step
    // A fired store refusal leaves the run durably paused in recovery with no key in hand yet:
    // phase, pausedAtStep, pausedIndex and the attempt's keyStep are all retained; only Reopen
    // is legal next, and it rebinds the pending attempt to the key the reopened snapshot shows.
    if (p.storeRefusalFires) pendingReopen = true
  }

  /**
   * Records attempts from the prediction, corrected by what the fixtures observed. [authorizedBy]
   * is the confirmation step for an approved write, so I2 can look its authorization up.
   */
  private fun record(step: Int, p: Prediction, obs: Observations, authorizedBy: Int? = null, cancelled: Boolean = false) {
    p.entries.forEachIndexed { index, e ->
      val entered = (e.op to e.ordinal) in obs.entries
      val committed = (e.op to e.ordinal) in obs.commits
      val faulted = (e.op to e.ordinal) in obs.ledgerFaultsFired
      val status =
        when {
          cancelled -> AttemptStatus.IN_FLIGHT
          !entered -> AttemptStatus.REFUSED
          e.fault == Fault.StoreRefusal && obs.storeRefusalsFired > 0 -> AttemptStatus.UNRESOLVED
          e.fault is Fault.Ledger && faulted && e.fault.fault == LedgerFault.FAILURE_BEFORE_COMMIT -> AttemptStatus.NOT_COMMITTED
          e.fault is Fault.Ledger && faulted -> AttemptStatus.UNRESOLVED
          committed && (e.op to e.ordinal) in obs.returns -> AttemptStatus.COMMITTED
          else -> AttemptStatus.IN_FLIGHT
        }
      attempts += Attempt(e.op, e.ordinal, step, status, committed = committed, authorizedBy = if (index == 0) authorizedBy else null)
    }
    for (op in p.reused) attempts += Attempt(op, -1, step, AttemptStatus.REUSED)
    for (code in p.refusedCodes) attempts += Attempt("?", -1, step, AttemptStatus.REFUSED, refusedCode = code)
  }

  /** Called by the cancellation check after reopen, with the durable verdict per in-flight attempt. */
  fun settleAfterCancel(resolved: Map<Attempt, AttemptStatus>, phaseAfter: Phase, step: Int) {
    for ((attempt, status) in resolved) attempt.status = status
    phase = phaseAfter
    pausedAtStep = if (phaseAfter == Phase.RECOVERY_REQUIRED) step else null
    pausedIndex = null
    cursor = activeScript.size
    if (phaseAfter == Phase.RECOVERY_REQUIRED) attempts.last { it.status == AttemptStatus.UNRESOLVED }.keyStep = step
  }
  private companion object {
    val ENTERED = setOf(AttemptStatus.COMMITTED, AttemptStatus.NOT_COMMITTED, AttemptStatus.UNRESOLVED, AttemptStatus.IN_FLIGHT)
  }
}
```

Two things the implementer must keep as written: `predict` never reads a snapshot, and `record` corrects the prediction only from `Observations`. The refusal rows for a reconcile target that is an active-run record are handled by `predictReconcile`'s last line: a binding with a key but no unresolved attempt in completed actions is `NOT_UNRESOLVED`, which covers both resolved records and active-run records (a `RecoveryRequired` pause makes `phase != IDLE`, so the `unresolved && IDLE` test fails for the active run's own barrier).

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*ReferenceModelTest*' -q`
Expected: PASS, five tests. If a prediction differs from the test's expectation, decide from the spec (§2.2, §2.3) which is wrong; the spec wins.

- [ ] **Step 6: Commit**

```bash
git add pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/
git commit -m "test: add symbolic operations and the sequence reference model"
```

---

### Task 4: Harness — executing one symbolic operation

**Files:**
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/Harness.kt`
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/HarnessTest.kt`

**Interfaces:**
- Consumes: Tasks 1–3; `Session`, `SessionConfig`, `ToolRegistry`, `ExecutionPolicy`, `ModelAdapter`, `BarrierStore`, `BarrierSink`, `InMemorySessionStore`, `RecordingTool`/`echoTool`.
- Produces:
  - `class Harness(scope: CoroutineScope, dedupe: Boolean)` with `val model: ReferenceModel`, `val ledger: LedgerTool`, `val counting: CountingStore`, `val trace: List<StepRecord>`, `suspend fun execute(step: Int, op: Operation): StepRecord`, `suspend fun durableState(): SessionState?`, `fun snapshot(): SessionSnapshot?`, `suspend fun close()`.
  - `data class StepRecord(step, op, prediction, result: Outcome, observations, snapshotAfter: SessionSnapshot?)` where `sealed interface Outcome { Run(RunResult); Reconciled(Either<ReconcileFailure, SessionSnapshot>); Opened(Either<StoreFailure, SessionSnapshot>); Cancelled(heldRunId: RunId, overlap: Outcome?) }`.
  - `fun Harness.diagnostics(): String` — rendered sequence so far, fixture trace, model state.

- [ ] **Step 1: Write the failing test**

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class HarnessTest {
  private fun script(vararg turns: Turn) = Script(turns.toList() + Turn.Text)

  @Test
  fun allowedWriteRunsAndIsObserved() = runTest {
    val h = Harness(this, dedupe = true)
    val rec = h.execute(1, Operation.Send(script(Turn.Write("A", Policy.ALLOW, Fault.NoFault))))
    val run = assertIs<Outcome.Run>(rec.result)
    assertIs<RunResult.Completed>(run.result)
    assertEquals(listOf("A" to 0), rec.observations.entries)
    assertEquals(listOf("A" to 0), rec.observations.commits)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single().status)
    h.close()
  }

  @Test
  fun confirmThenApproveCapturesBindingAndExecutes() = runTest {
    val h = Harness(this, dedupe = true)
    val r1 = h.execute(1, Operation.Send(script(Turn.Write("A", Policy.CONFIRM, Fault.NoFault))))
    assertIs<RunResult.AwaitingConfirmation>((r1.result as Outcome.Run).result)
    assertNotNull(h.model.keyOf(Binding.FromStep(1)))
    val r2 = h.execute(2, Operation.Approve(Binding.FromStep(1)))
    assertIs<RunResult.Completed>((r2.result as Outcome.Run).result)
    assertEquals(1, h.ledger.entries.size)
    h.close()
  }

  @Test
  fun throwAfterCommitPausesForRecoveryAndReopenPreservesIt() = runTest {
    val h = Harness(this, dedupe = true)
    val r1 = h.execute(1, Operation.Send(script(Turn.Write("A", Policy.ALLOW, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))))
    assertIs<RunResult.RecoveryRequired>((r1.result as Outcome.Run).result)
    assertTrue(h.ledger.fired("A", 0))
    val r2 = h.execute(2, Operation.Reopen)
    assertEquals(RunPhase.RECOVERY_REQUIRED, r2.snapshotAfter!!.state.activeRun!!.phase)
    assertEquals(h.model.keyOf(Binding.FromStep(1)), r2.snapshotAfter!!.state.activeRun!!.recoveryActionKey)
    h.close()
  }

  @Test
  fun cancelRunAtWriteStartHoldsThenTerminates() = runTest {
    val h = Harness(this, dedupe = true)
    val rec = h.execute(1, Operation.CancelRun(script(Turn.Write("A", Policy.ALLOW, Fault.NoFault)), BarrierPoint.WRITE_STARTS, overlap = Operation.Send(script())))
    val c = assertIs<Outcome.Cancelled>(rec.result)
    val overlap = assertIs<Outcome.Run>(c.overlap)
    assertIs<RunResult.Busy>(overlap.result)
    assertEquals(1, h.ledger.entries.size)
    val r2 = h.execute(2, Operation.Reopen)
    val record = r2.snapshotAfter!!.state.activeRun?.actions?.single() ?: r2.snapshotAfter!!.state.completedActions.single()
    assertTrue(record.status is ActionStatus.Uncertain || record.status is ActionStatus.Started || record.status is ActionStatus.Completed)
    h.close()
  }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :pizco-testing:jvmTest --tests '*HarnessTest*' -q`
Expected: compilation error, `Harness` unresolved.

- [ ] **Step 3: Write `Harness.kt`**

```kotlin
package es.wiyarmir.pizco.testing.generated

import arrow.core.Either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.IdGenerator
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.model.ActionRequest
import es.wiyarmir.pizco.model.FinishReason
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelFailure
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.ModelResponse
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.runtime.SessionSnapshot
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.testing.Barrier
import es.wiyarmir.pizco.testing.BarrierSink
import es.wiyarmir.pizco.testing.BarrierStore
import es.wiyarmir.pizco.testing.CountingStore
import es.wiyarmir.pizco.testing.LedgerTool
import es.wiyarmir.pizco.testing.echoArgs
import es.wiyarmir.pizco.testing.echoTool
import es.wiyarmir.pizco.testing.ledgerArgs
import es.wiyarmir.pizco.tool.ToolRegistry
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive

const val WATCHDOG_SECONDS: Int = 10

sealed interface Outcome {
  data class Run(val result: RunResult) : Outcome

  data class Reconciled(val result: Either<ReconcileFailure, SessionSnapshot>) : Outcome

  data class Opened(val result: Either<StoreFailure, SessionSnapshot>) : Outcome

  data class Cancelled(val heldRunId: RunId?, val overlap: Outcome?) : Outcome
}

data class StepRecord(
  val step: Int,
  val op: Operation,
  val prediction: Prediction,
  val result: Outcome,
  val observations: Observations,
  val snapshotAfter: SessionSnapshot?,
  /** Durable persist count before the operation ran, for the no-effect refusal check. */
  val persistCountBefore: Int,
)

/** Adapter whose programme the harness replaces before every run. */
private class ProgrammableAdapter : ModelAdapter {
  override val identity = ModelIdentity("generated")
  override val capabilities = ModelCapabilities(structuredActions = true, streaming = true)
  private var queue: ArrayDeque<ModelResponse?> = ArrayDeque()

  fun program(responses: List<ModelResponse?>) {
    queue = ArrayDeque(responses)
  }

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    if (queue.isEmpty()) {
      emit(ModelEvent.Failed(ModelFailure("script_exhausted", "no programmed turn")))
      return@flow
    }
    val next = queue.removeFirst()
    if (next == null) emit(ModelEvent.Failed(ModelFailure("model_error", "scripted model error")))
    else emit(ModelEvent.Complete(next))
  }
}

/** Decides per action id; a repeated RequireConfirmation on resume is treated as allow by core. */
private class GeneratedPolicy : ExecutionPolicy {
  val decisions = HashMap<ActionId, PolicyDecision>()

  override suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision =
    decisions[action.actionId] ?: PolicyDecision.Allow
}

class Harness(private val scope: CoroutineScope, dedupe: Boolean) {
  val model = ReferenceModel(dedupe)
  val ledger = LedgerTool()
  private val memory = InMemorySessionStore()
  val counting = CountingStore(memory)
  private val barrierStore = BarrierStore(counting)
  private val adapter = ProgrammableAdapter()
  private val policy = GeneratedPolicy()
  private val sessionId = SessionId("generated")
  private var ids = 0
  private var callIds = 0
  private val config =
    SessionConfig(
      adapter = adapter,
      tools = ToolRegistry.build { add(ledger); add(echoTool()) },
      instructions = "generated sequence",
      policy = policy,
      store = barrierStore,
      deduplicateWrites = dedupe,
      idGenerator = IdGenerator { "id-${ids++}" },
      epochClock = EpochClock { 1_700_000_000_000L },
    )
  private var session = Session(sessionId, config)
  private val _trace = mutableListOf<StepRecord>()
  private var armed: Barrier? = null
  private var job: Job? = null

  /** Scripted action id per (step, op, ordinal) for every predicted entry; the §2.4 join key. */
  private val actionIds = HashMap<Triple<Int, String, Int>, ActionId>()

  /** The action id the harness scripted for the Confirm write paused at [step]. */
  private val confirmActionIds = HashMap<Int, ActionId>()

  val trace: List<StepRecord>
    get() = _trace

  fun actionIdFor(step: Int, op: String, ordinal: Int): ActionId? = actionIds[Triple(step, op, ordinal)]

  fun snapshot(): SessionSnapshot? = session.snapshots.value

  suspend fun durableState(): SessionState? = counting.durable(sessionId)?.value

  suspend fun execute(step: Int, op: Operation): StepRecord {
    val prediction = model.predict(step, op)
    val eventsBefore = ledger.events.size
    val refusalsBefore = counting.refusals.size
    val acksBefore = counting.persistCount
    val result =
      when (op) {
        is Operation.Send -> Outcome.Run(runScript(step, op.script, prediction))
        is Operation.Approve -> Outcome.Run(decide(step, op.confirmation, prediction, approve = true))
        is Operation.Reject -> Outcome.Run(decide(step, op.confirmation, prediction, approve = false))
        is Operation.Recover -> Outcome.Run(recover(step, op.recovery, op.resolution, prediction))
        is Operation.Reconcile -> Outcome.Reconciled(reconcile(op.target, op.resolution))
        is Operation.CancelRun -> cancelRun(step, op, prediction)
        Operation.Reopen -> Outcome.Opened(reopen())
      }
    val obs = observe(eventsBefore, refusalsBefore, acksBefore)
    capture(step, op, prediction, result)
    val record = StepRecord(step, op, prediction, result, obs, snapshot(), acksBefore)
    _trace += record
    model.advance(step, op, prediction, obs)
    return record
  }

  // ---- programming a run --------------------------------------------------------------------

  /**
   * Programs the adapter with the script turns from [prediction].startIndex onward, scheduling a
   * fault only for turns the prediction says will enter the handler, and recording the scripted
   * action id of every predicted entry under (step, op, ordinal). [turns] is the full script;
   * the prediction's turnOutcomes are keyed by absolute index into it.
   */
  private fun program(step: Int, turns: List<Turn>, prediction: Prediction) {
    val responses = ArrayList<ModelResponse?>()
    for (i in prediction.startIndex until turns.size) {
      responses +=
        when (val turn = turns[i]) {
          Turn.Text -> ModelResponse("done", finishReason = FinishReason.STOP)
          Turn.Ask -> ModelResponse("which?", finishReason = FinishReason.ASK_USER)
          Turn.ModelError -> null
          Turn.Read -> call("echo", echoArgs("r"))
          is Turn.Write -> {
            val id = ActionId("call-${callIds++}")
            policy.decisions[id] =
              when (turn.policy) {
                Policy.ALLOW -> PolicyDecision.Allow
                Policy.DENY -> PolicyDecision.Deny("generated deny")
                Policy.CONFIRM -> PolicyDecision.RequireConfirmation("confirm ${turn.op}?")
              }
            when (val outcome = prediction.turnOutcomes[i]) {
              is TurnOutcome.Entry -> {
                actionIds[Triple(step, outcome.entry.op, outcome.entry.ordinal)] = id
                scheduleFault(turn, outcome.entry)
              }
              TurnOutcome.Confirm -> confirmActionIds[step] = id
              is TurnOutcome.Refused, TurnOutcome.Reused, null -> {}
            }
            ModelResponse(
              text = "",
              actions = listOf(ActionRequest(id, "ledger_write", ledgerArgs(turn.op, step * 100 + i))),
              finishReason = FinishReason.TOOL_CALLS,
            )
          }
        }
      // Nothing after a pausing turn is programmed now; the continuation programs it later.
      if (i == prediction.pauseIndex) break
    }
    adapter.program(responses)
  }

  private fun scheduleFault(turn: Turn.Write, entry: PredictedEntry) {
    when (val f = turn.fault) {
      Fault.NoFault -> {}
      is Fault.Ledger -> ledger.schedule(entry.op, entry.ordinal, f.fault)
      Fault.StoreRefusal -> {
        // Hold the handler at its return until the refusal is installed, then release it, so the
        // engine's post-return persist cannot race ahead of the refusal (spec §1.4).
        val returnBarrier = ledger.beforeReturn(entry.op, entry.ordinal)
        scope.launch {
          returnBarrier.arrived.await()
          counting.refuseNext("store-${entry.op}-${entry.ordinal}")
          returnBarrier.release()
        }
      }
    }
  }

  private fun call(tool: String, args: kotlinx.serialization.json.JsonObject): ModelResponse =
    ModelResponse(
      text = "",
      actions = listOf(ActionRequest(ActionId("call-${callIds++}"), tool, args)),
      finishReason = FinishReason.TOOL_CALLS,
    )

  private suspend fun runScript(step: Int, script: Script, prediction: Prediction): RunResult {
    if (prediction.refusal == null) program(step, script.turns, prediction)
    return session.send("step $step")
  }

  private suspend fun decide(step: Int, binding: Binding, prediction: Prediction, approve: Boolean): RunResult {
    val key = model.keyOf(binding) ?: ActionKey("none")
    if (prediction.refusal == null) {
      val pausedStep = (binding as Binding.FromStep).step
      val pausedIndex = model.pausedIndex!!
      if (approve) {
        // The approved write is already recorded in the run under the id scripted at the pause;
        // the prediction's outcome for its own index says whether it enters the handler.
        val approvedId = confirmActionIds.remove(pausedStep)
        when (val outcome = prediction.turnOutcomes[pausedIndex]) {
          is TurnOutcome.Entry -> {
            if (approvedId != null) actionIds[Triple(step, outcome.entry.op, outcome.entry.ordinal)] = approvedId
            scheduleFault(model.activeScript[pausedIndex] as Turn.Write, outcome.entry)
          }
          else -> {}
        }
      }
      program(step, model.activeScript, prediction)
    }
    val decision = if (approve) ConfirmationDecision.Approve(key) else ConfirmationDecision.Reject(key)
    return session.resume(decision)
  }

  private suspend fun recover(step: Int, binding: Binding, resolution: Resolution, prediction: Prediction): RunResult {
    val key = model.keyOf(binding) ?: ActionKey("none")
    val r =
      when (resolution) {
        Resolution.SUCCEEDED -> RecoveryResolution.Succeeded(JsonPrimitive("verified"))
        Resolution.DID_NOT_HAPPEN -> RecoveryResolution.DidNotHappen("verified absent")
        Resolution.ABORT -> RecoveryResolution.Abort
      }
    if (prediction.refusal == null && resolution != Resolution.ABORT) program(step, model.activeScript, prediction)
    return session.recover(key, r)
  }

  private suspend fun reconcile(binding: Binding, resolution: Resolution): Either<ReconcileFailure, SessionSnapshot> {
    val key = model.keyOf(binding) ?: ActionKey("unknown")
    val r =
      if (resolution == Resolution.SUCCEEDED) RecoveryResolution.Succeeded(JsonPrimitive("verified"))
      else RecoveryResolution.DidNotHappen("verified absent")
    return session.reconcile(key, r)
  }

  private suspend fun reopen(): Either<StoreFailure, SessionSnapshot> {
    session = Session(sessionId, config)
    return session.open()
  }

  private suspend fun cancelRun(step: Int, op: Operation.CancelRun, prediction: Prediction): Outcome {
    program(step, op.script.turns, prediction)
    val first = prediction.entries.firstOrNull()
    val barrier: Barrier =
      when (op.barrier) {
        BarrierPoint.WRITE_STARTS -> ledger.onEntry(first!!.op, first.ordinal)
        BarrierPoint.DOMAIN_COMMITS -> ledger.afterCommit(first!!.op, first.ordinal)
        BarrierPoint.TOOL_RETURNS -> ledger.beforeReturn(first!!.op, first.ordinal)
        BarrierPoint.PERSIST_BEGINS -> barrierStore.beforePersist(startedPredicate(step, first))
        BarrierPoint.PERSIST_COMMITS -> barrierStore.afterPersist(startedPredicate(step, first))
        BarrierPoint.RESULT_DELIVERED -> sink.beforeEvent { it is RunEvent.RunFinished }
      }
    armed = barrier
    val child = scope.launch { session.send("step $step", events = sink) }
    job = child
    var heldRunId: RunId? = null
    var overlap: Outcome? = null
    try {
      withTimeout(WATCHDOG_SECONDS.seconds) { barrier.arrived.await() }
      heldRunId = session.snapshots.value?.state?.activeRun?.runId
      model.markHeld()
      overlap =
        op.overlap?.let { o ->
          when (o) {
            is Operation.Send -> Outcome.Run(session.send("overlap"))
            is Operation.Approve -> Outcome.Run(session.resume(ConfirmationDecision.Approve(model.keyOf(o.confirmation) ?: ActionKey("none"))))
            is Operation.Reject -> Outcome.Run(session.resume(ConfirmationDecision.Reject(model.keyOf(o.confirmation) ?: ActionKey("none"))))
            is Operation.Recover -> Outcome.Run(session.recover(model.keyOf(o.recovery) ?: ActionKey("none"), RecoveryResolution.Abort))
            is Operation.Reconcile -> Outcome.Reconciled(session.reconcile(model.keyOf(o.target) ?: ActionKey("unknown"), RecoveryResolution.DidNotHappen("x")))
            else -> null
          }
        }
      child.cancel()
    } finally {
      barrier.release()
      armed = null
      withTimeout(WATCHDOG_SECONDS.seconds) { child.join() }
      job = null
    }
    return Outcome.Cancelled(heldRunId, overlap)
  }

  private val sink = BarrierSink()

  private fun startedPredicate(step: Int, first: PredictedEntry?): (SessionState) -> Boolean {
    if (first == null) return { _ -> true }
    val id = actionIdFor(step, first.op, first.ordinal) ?: return { _ -> true }
    return { s -> s.activeRun?.actions?.any { it.actionId == id && it.status is ActionStatus.Started } == true }
  }

  // ---- observations and bindings --------------------------------------------------------------

  private fun observe(eventsBefore: Int, refusalsBefore: Int, acksBefore: Int): Observations {
    val events = ledger.events.drop(eventsBefore)
    return Observations(
      entries = events.filterIsInstance<es.wiyarmir.pizco.testing.LedgerEvent.Entry>().map { it.op to it.ordinal },
      commits = events.filterIsInstance<es.wiyarmir.pizco.testing.LedgerEvent.Commit>().map { it.op to it.ordinal },
      returns = events.filterIsInstance<es.wiyarmir.pizco.testing.LedgerEvent.Return>().map { it.op to it.ordinal },
      ledgerFaultsFired = events.filterIsInstance<es.wiyarmir.pizco.testing.LedgerEvent.Fault>().map { it.op to it.ordinal },
      storeRefusalsFired = counting.refusals.size - refusalsBefore,
      persistAcks = counting.persistCount - acksBefore,
    )
  }

  /** Binds an opaque key from a public result only when the model predicted a capture. */
  private fun capture(step: Int, op: Operation, prediction: Prediction, result: Outcome) {
    if (!prediction.captures) return
    when (result) {
      is Outcome.Run ->
        when (val r = result.result) {
          is RunResult.AwaitingConfirmation -> model.bind(step, r.pending.actionKey)
          is RunResult.RecoveryRequired -> model.bind(step, r.action.key)
          else -> {}
        }
      is Outcome.Opened -> result.result.getOrNull()?.state?.activeRun?.recoveryActionKey?.let { model.bind(step, it) }
      else -> {}
    }
  }

  suspend fun close() {
    armed?.release()
    job?.let { it.cancel(); withTimeout(WATCHDOG_SECONDS.seconds) { it.join() } }
  }
}

fun Harness.diagnostics(): String = buildString {
  appendLine("operations:")
  trace.forEach { appendLine("  ${it.step}. ${it.op} -> ${it.result}") }
  appendLine("ledger:")
  ledger.events.forEach { appendLine("  $it") }
  appendLine("store: acks=${counting.persistCount} refusals=${counting.refusals}")
  appendLine("model: phase=${model.phase} attempts=${model.attempts} auth=${model.authorizations}")
}
```

The `cancelRun` overlap operation is executed through the raw session calls above while `model.markHeld()` has put the model in `HELD`, and its outcome is judged by the refusal table in Task 5 using the `HELD` rows. Keep `WATCHDOG_SECONDS` as the single virtual-time bound. The `PERSIST_BEGINS`/`PERSIST_COMMITS` barriers target the first persist whose new state carries a `Started` record for the first predicted entry's scripted action id, read from `actionIds` after `program` ran; use `actionIdFor(step, first.op, first.ordinal)` in `startedPredicate` rather than matching by tool name.

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*HarnessTest*' -q`
Expected: PASS, four tests. The approve path is driven entirely by `prediction.turnOutcomes[model.pausedIndex]` for the approved write and `prediction.startIndex` for the remainder; if the harness programs a turn the model did not predict, the fix is in `program`, not in the model.

- [ ] **Step 5: Commit**

```bash
git add pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/
git commit -m "test: add the generated-sequence harness executing symbolic operations"
```

---

### Task 5: Checks — outcomes, invariants, refusals, cancellation guarantee

**Files:**
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/Checks.kt`
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/ChecksTest.kt`

**Interfaces:**
- Consumes: Tasks 1–4.
- Produces: `object Checks { suspend fun afterStep(h: Harness, rec: StepRecord); suspend fun invariants(h: Harness); fun refusal(h: Harness, rec: StepRecord); suspend fun cancellation(h: Harness, cancelRec: StepRecord, reopenRec: StepRecord) }` and `class SequenceFailure(id: String, message: String, diagnostics: String) : AssertionError`. Also `suspend fun runSequence(scope: CoroutineScope, seq: Sequence, coverage: Coverage? = null): Harness` which executes every operation, runs the checks after each step and the invariants on each prefix, and always closes the harness.

- [ ] **Step 1: Write the failing tests** (mandatory-prefix style; each is also a Review Focus pin)

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest

class ChecksTest {
  private fun w(op: String, policy: Policy = Policy.ALLOW, fault: Fault = Fault.NoFault) = Turn.Write(op, policy, fault)
  private fun s(vararg t: Turn) = Script(t.toList() + Turn.Text)

  @Test
  fun rejectThenAllowExecutesAgain() = runTest {
    val h = runSequence(this, Sequence(dedupe = true, listOf(
      Operation.Send(s(w("A", Policy.CONFIRM))),
      Operation.Reject(Binding.FromStep(1)),
      Operation.Send(s(w("A"))),
    )))
    assertEquals(1, h.ledger.commits.size)
  }

  @Test
  fun dedupeOffAllowsSecondCommitWithDistinctRecords() = runTest {
    val h = runSequence(this, Sequence(dedupe = false, listOf(
      Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
      Operation.Recover(Binding.FromStep(1), Resolution.SUCCEEDED),
      Operation.Send(s(w("A"))),
    )))
    assertEquals(2, h.ledger.commits.size)
    assertEquals(2, h.ledger.commits.map { it.actionId }.distinct().size)
  }

  @Test
  fun dedupeOnReusesAfterRecoverSucceeded() = runTest {
    val h = runSequence(this, Sequence(dedupe = true, listOf(
      Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
      Operation.Recover(Binding.FromStep(1), Resolution.SUCCEEDED),
      Operation.Send(s(w("A"))),
    )))
    assertEquals(1, h.ledger.entries.size)
  }

  @Test
  fun abortLeavesBarrierAndRepeatIsRefused() = runTest {
    val h = runSequence(this, Sequence(dedupe = false, listOf(
      Operation.Send(s(w("A", fault = Fault.Ledger(LedgerFault.THROW_BEFORE_COMMIT)))),
      Operation.Recover(Binding.FromStep(1), Resolution.ABORT),
      Operation.Send(s(w("A"))),
      Operation.Reconcile(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN),
      Operation.Send(s(w("A"))),
    )))
    assertEquals(2, h.ledger.entries.size)
    assertEquals(1, h.ledger.commits.size)
  }

  @Test
  fun reconcileAfterAbortBindsAbortedKey() = runTest {
    val h = runSequence(this, Sequence(dedupe = true, listOf(
      Operation.Send(s(w("A", Policy.CONFIRM, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
      Operation.Approve(Binding.FromStep(1)),
      Operation.Recover(Binding.FromStep(2), Resolution.ABORT),
      Operation.Reopen,
      Operation.Reconcile(Binding.FromStep(2), Resolution.SUCCEEDED),
    )))
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single { it.op == "A" }.status)
  }

  @Test
  fun cancelBeforeStartedPersistLeavesNoExecution() = runTest {
    runSequence(this, Sequence(dedupe = true, listOf(
      Operation.CancelRun(s(w("A")), BarrierPoint.PERSIST_BEGINS, overlap = null),
      Operation.Reopen,
      Operation.Send(s(w("A"))),
    )))
  }

  /**
   * Review Focus 3 companion: cancelling after the Started checkpoint is durable but before the
   * handler is entered must still be inspected through its record, not skipped as "never entered".
   */
  @Test
  fun cancelAtPersistCommitsInspectsDurableStartedRecord() = runTest {
    val h = runSequence(this, Sequence(dedupe = true, listOf(
      Operation.CancelRun(s(w("A")), BarrierPoint.PERSIST_COMMITS, overlap = null),
      Operation.Reopen,
    )))
    val id = assertNotNull(h.actionIdFor(1, "A", 0), "the scripted action id must be recorded")
    val durable = assertNotNull(h.durableState())
    val record = (durable.activeRun?.actions.orEmpty() + durable.completedActions).singleOrNull { it.actionId == id }
    assertNotNull(record, "the Started record persisted before entry must be found through the scripted id")
    val attempt = h.model.attempts.single { it.step == 1 && it.op == "A" }
    val expected =
      when (val st = record.status) {
        is ActionStatus.Started, is ActionStatus.Uncertain -> AttemptStatus.UNRESOLVED
        is ActionStatus.Completed -> if (record.committed) AttemptStatus.COMMITTED else AttemptStatus.NOT_COMMITTED
        is ActionStatus.Cancelled, is ActionStatus.Rejected -> AttemptStatus.REFUSED
        else -> error("unexpected durable status after cancel: $st")
      }
    assertEquals(expected, attempt.status, "the oracle must settle the attempt from its durable record, never leave it IN_FLIGHT")
  }

  @Test
  fun cancelAtEveryPointSatisfiesGuarantee() = runTest {
    for (point in BarrierPoint.entries) {
      runSequence(this, Sequence(dedupe = true, listOf(
        Operation.CancelRun(s(w("A")), point, overlap = Operation.Send(s())),
        Operation.Reopen,
      )))
    }
  }

  @Test
  fun storeRefusalAfterReturnForcesReopenIntoRecovery() = runTest {
    val h = runSequence(this, Sequence(dedupe = true, listOf(
      Operation.Send(s(w("A", fault = Fault.StoreRefusal))),
      Operation.Reopen,
      Operation.Recover(Binding.FromStep(2), Resolution.SUCCEEDED),
    )))
    assertEquals(listOf("store-A-0"), h.counting.refusals)
    assertEquals(AttemptStatus.COMMITTED, h.model.attempts.single().status)
  }

  @Test
  fun everyIllegalFamilyIsRefusedWithoutEffect() = runTest {
    runSequence(this, Sequence(dedupe = true, listOf(
      Operation.Approve(Binding.Unknown),
      Operation.Recover(Binding.Unknown, Resolution.ABORT),
      Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN),
      Operation.Send(s(w("A", Policy.CONFIRM))),
      Operation.Send(s()),
      Operation.Recover(Binding.FromStep(4), Resolution.ABORT),
      Operation.Reconcile(Binding.FromStep(4), Resolution.DID_NOT_HAPPEN),
      Operation.Approve(Binding.Unknown),
      Operation.Approve(Binding.FromStep(4)),
      Operation.Send(s(w("B", fault = Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)))),
      Operation.Approve(Binding.FromStep(10)),
      Operation.Recover(Binding.FromStep(4), Resolution.ABORT),
      Operation.Reconcile(Binding.FromStep(10), Resolution.SUCCEEDED),
      Operation.Recover(Binding.FromStep(10), Resolution.ABORT),
      Operation.Reconcile(Binding.FromStep(10), Resolution.SUCCEEDED),
      Operation.Reconcile(Binding.FromStep(10), Resolution.SUCCEEDED),
    )))
  }

  @Test
  fun aViolatedInvariantReportsDiagnostics() = runTest {
    val e = assertFailsWith<SequenceFailure> {
      Checks.invariantsOver(
        entries = listOf("A" to 0, "A" to 0),
        authorised = listOf("A" to 0),
        diagnostics = "diag",
      )
    }
    assertEquals("I1", e.id)
  }
}
```

The last test calls a small pure helper (`invariantsOver`) so I1 is unit-testable without a session; the full `invariants(h)` builds its inputs from the harness and calls the same helper.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :pizco-testing:jvmTest --tests '*ChecksTest*' -q`
Expected: compilation error, `Checks` / `runSequence` unresolved.

- [ ] **Step 3: Write `Checks.kt`**

```kotlin
package es.wiyarmir.pizco.testing.generated

import arrow.core.Either
import es.wiyarmir.pizco.ActionId
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.ReconcileFailure
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.testing.LedgerEvent
import kotlinx.coroutines.CoroutineScope

class SequenceFailure(val id: String, message: String, diagnostics: String) :
  AssertionError("[$id] $message\n$diagnostics")

suspend fun runSequence(scope: CoroutineScope, seq: Sequence, coverage: Coverage? = null): Harness {
  val h = Harness(scope, seq.dedupe)
  try {
    var lastCancel: StepRecord? = null
    seq.operations.forEachIndexed { i, op ->
      val step = i + 1
      val rec = h.execute(step, op)
      coverage?.record(h, rec)
      if (rec.prediction.refusal != null) Checks.refusal(h, rec)
      else Checks.afterStep(h, rec)
      if (op is Operation.CancelRun) lastCancel = rec
      if (op == Operation.Reopen && lastCancel != null) {
        Checks.cancellation(h, lastCancel!!, rec)
        lastCancel = null
      }
      Checks.invariants(h)
    }
  } finally {
    h.close()
  }
  return h
}

object Checks {
  private fun fail(h: Harness, id: String, message: String): Nothing =
    throw SequenceFailure(id, message, h.diagnostics())

  private fun check(h: Harness, id: String, condition: Boolean, message: () -> String) {
    if (!condition) fail(h, id, message())
  }

  // ---- per-operation outcome checks (spec §2.3) -------------------------------------------------

  suspend fun afterStep(h: Harness, rec: StepRecord) {
    val p = rec.prediction
    val o = rec.observations
    val predictedEntries = p.entries.map { it.op to it.ordinal }
    val predictedCommits = p.entries.filter { it.commits }.map { it.op to it.ordinal }
    if (rec.op is Operation.CancelRun) {
      // A cancelled run executes a prefix of the prediction, bounded by the selected barrier.
      // Which prefix is a property of where the barrier sits, not of the engine's internals.
      check(h, "C-prefix-entries", predictedEntries.take(o.entries.size) == o.entries) { "entries ${o.entries} are not a prefix of $predictedEntries" }
      check(h, "C-prefix-commits", predictedCommits.take(o.commits.size) == o.commits) { "commits ${o.commits} are not a prefix of $predictedCommits" }
      when (rec.op.barrier) {
        BarrierPoint.WRITE_STARTS -> check(h, "C-prefix-min", o.entries.size >= 1) { "write-starts barrier arrived without an entry" }
        BarrierPoint.DOMAIN_COMMITS, BarrierPoint.TOOL_RETURNS -> check(h, "C-prefix-min", o.commits.size >= 1) { "commit barrier arrived without a commit" }
        BarrierPoint.RESULT_DELIVERED -> check(h, "C-prefix-full", o.entries == predictedEntries && o.commits == predictedCommits) { "result delivered before the predicted run completed" }
        BarrierPoint.PERSIST_BEGINS, BarrierPoint.PERSIST_COMMITS -> {}
      }
      return
    }
    check(h, "C-entries", o.entries == predictedEntries) { "entries ${o.entries} != predicted ${p.entries}" }
    check(h, "C-commits", o.commits == predictedCommits) { "commits ${o.commits} differ from prediction" }
    val run = (rec.result as? Outcome.Run)?.result
    when (p.phaseAfter) {
      Phase.AWAITING_CONFIRMATION -> {
        val r = run as? RunResult.AwaitingConfirmation ?: fail(h, "C-confirm", "expected AwaitingConfirmation, got $run")
        val seen = h.trace.dropLast(1).mapNotNull { (it.result as? Outcome.Run)?.result }.filterIsInstance<RunResult.AwaitingConfirmation>().map { it.pending.actionKey }
        check(h, "C-fresh-token", r.pending.actionKey !in seen) { "confirmation token reused" }
      }
      Phase.RECOVERY_REQUIRED ->
        if (p.storeRefusalFires) {
          val r = run as? RunResult.Failed ?: fail(h, "C-store", "expected Failed(STORE_ERROR), got $run")
          check(h, "C-store", r.failure.code == FailureCodes.STORE_ERROR) { "code ${r.failure.code}" }
          check(h, "C-store-durable", h.durableState()?.activeRun?.actions?.any { it.status is ActionStatus.Started } == true) { "Started record not durable" }
        } else if (rec.op != Operation.Reopen) {
          check(h, "C-recovery", run is RunResult.RecoveryRequired) { "expected RecoveryRequired, got $run" }
        } else {
          val opened = (rec.result as Outcome.Opened).result
          check(h, "C-reopen", opened.isRight() && opened.getOrNull()!!.state.activeRun?.phase == RunPhase.RECOVERY_REQUIRED) { "reopen did not show recovery" }
        }
      Phase.IDLE ->
        if (rec.op is Operation.Recover && rec.op.resolution == Resolution.ABORT) {
          val r = run as? RunResult.Failed ?: fail(h, "C-abort", "expected Failed(RECOVERY_ABORTED), got $run")
          check(h, "C-abort", r.failure.code == FailureCodes.RECOVERY_ABORTED) { "code ${r.failure.code}" }
          check(h, "C-abort-record", h.snapshot()?.state?.completedActions?.any { it.status is ActionStatus.Uncertain } == true) { "aborted record not in completedActions" }
        } else if (rec.op is Operation.Reopen) {
          check(h, "C-reopen-idle", (rec.result as Outcome.Opened).result.getOrNull()?.state?.activeRun == null) { "reopen shows an active run" }
        } else if (rec.op is Operation.Reconcile) {
          check(h, "C-reconcile", (rec.result as Outcome.Reconciled).result.isRight()) { "reconcile refused: ${rec.result}" }
        } else if (run != null) {
          check(h, "C-terminal", run is RunResult.Completed || run is RunResult.AwaitingInput || run is RunResult.Failed) { "unexpected $run" }
        }
      Phase.HELD -> {}
    }
    for (code in p.refusedCodes) {
      val records = h.snapshot()?.state?.let { (it.activeRun?.actions ?: emptyList()) + it.completedActions } ?: emptyList()
      val expected = when (code) { "denied" -> ErrorCodes.DENIED; "denied_by_user" -> ErrorCodes.DENIED_BY_USER; else -> ErrorCodes.UNRESOLVED_WRITE }
      check(h, "C-rejected-$code", records.any { (it.status as? ActionStatus.Rejected)?.code == expected }) { "no Rejected($expected) record" }
    }
  }

  // ---- refusal table (spec §2.6) ---------------------------------------------------------------

  fun refusal(h: Harness, rec: StepRecord) {
    val expected = rec.prediction.refusal!!
    when (val r = rec.result) {
      is Outcome.Run -> {
        val res = r.result
        when (expected) {
          Refusal.INVALID_RESUME -> check(h, "R-invalid-resume", res is RunResult.Failed && res.failure.code == FailureCodes.INVALID_RESUME) { "got $res" }
          Refusal.BUSY -> check(h, "R-busy", res is RunResult.Busy) { "got $res" }
          else -> fail(h, "R-shape", "run result for $expected")
        }
      }
      is Outcome.Reconciled -> {
        val f = (r.result as? Either.Left)?.value ?: fail(h, "R-reconcile", "expected refusal, got ${r.result}")
        val ok = when (expected) {
          Refusal.RECONCILE_BUSY -> f is ReconcileFailure.Busy
          Refusal.RECONCILE_NOT_FOUND -> f is ReconcileFailure.NotFound
          Refusal.RECONCILE_NOT_UNRESOLVED -> f is ReconcileFailure.NotUnresolved
          else -> false
        }
        check(h, "R-reconcile", ok) { "expected $expected, got $f" }
      }
      is Outcome.Cancelled -> rec.result.overlap?.let { refusal(h, rec.copy(result = it)) }
      is Outcome.Opened -> fail(h, "R-shape", "open cannot be refused by the model")
    }
    check(h, "R-no-entry", rec.observations.entries.isEmpty()) { "handler entered during a refused operation" }
    check(h, "R-no-commit", rec.observations.commits.isEmpty()) { "commit during a refused operation" }
    check(h, "R-no-persist", h.counting.persistCount == rec.persistCountBefore) { "persist count changed on refusal" }
  }

  // ---- cancellation guarantee (spec §2.4) ------------------------------------------------------

  /**
   * Spec §2.4, enforced per in-flight attempt by joining through the scripted ActionId the harness
   * assigned when it programmed the run - so a durable `Started` record written before the handler
   * was entered is found, not missed. Exactly one of three alternatives must hold.
   */
  suspend fun cancellation(h: Harness, cancelRec: StepRecord, reopenRec: StepRecord) {
    val durable = h.durableState() ?: fail(h, "G-durable", "no durable state after cancel")
    val records = (durable.activeRun?.actions ?: emptyList()) + durable.completedActions
    val entries = h.ledger.events.filterIsInstance<LedgerEvent.Entry>()
    val commits = h.ledger.events.filterIsInstance<LedgerEvent.Commit>()
    val returns = h.ledger.events.filterIsInstance<LedgerEvent.Return>()
    val faults = h.ledger.events.filterIsInstance<LedgerEvent.Fault>()
    // Every predicted entry of the cancelled run, selected by step, never by observed handler
    // status: the pre-entry Started case is exactly the one this oracle exists to inspect.
    val inFlight = h.model.attempts.filter { it.step == cancelRec.step && it.ordinal >= 0 }
    val resolved = HashMap<Attempt, AttemptStatus>()
    var phaseAfter = Phase.IDLE
    for (a in inFlight) {
      val actionId = h.actionIdFor(cancelRec.step, a.op, a.ordinal)
        ?: fail(h, "G-join", "no scripted action id for ${a.op}#${a.ordinal}")
      val entered = entries.any { it.actionId == actionId }
      val committed = commits.any { it.actionId == actionId }
      val returned = returns.any { it.actionId == actionId }
      val typedFailure = faults.any { it.actionId == actionId && it.fault == es.wiyarmir.pizco.testing.LedgerFault.FAILURE_BEFORE_COMMIT }
      val rec = records.firstOrNull { it.actionId == actionId }
      val status = rec?.status
      val resolvedCommitted = status is ActionStatus.Completed && rec.committed && status.outcome is es.wiyarmir.pizco.ToolOutcome.Success
      val resolvedFailed = status is ActionStatus.Completed && !rec.committed && status.outcome is es.wiyarmir.pizco.ToolOutcome.Failure
      val barrier = status is ActionStatus.Started || status is ActionStatus.Uncertain || (durable.activeRun?.phase == RunPhase.RECOVERY_REQUIRED && durable.activeRun.recoveryActionKey == rec?.key)
      val noExecution = rec == null || status is ActionStatus.Cancelled || status is ActionStatus.Rejected
      val verdict =
        when {
          resolvedCommitted -> {
            check(h, "G-resolved-commit", committed && returned) { "Completed(committed=true) for $actionId without an observed commit and successful return" }
            AttemptStatus.COMMITTED
          }
          resolvedFailed -> {
            check(h, "G-resolved-failure", typedFailure && !committed) { "Completed(Failure) for $actionId without a typed failure before commit" }
            AttemptStatus.NOT_COMMITTED
          }
          barrier -> AttemptStatus.UNRESOLVED
          noExecution -> {
            check(h, "G-no-execution", !entered && !committed) { "no record for $actionId but the handler was entered or committed" }
            AttemptStatus.REFUSED
          }
          else -> fail(h, "G-shape", "record for $actionId is $status: neither resolved, barrier, nor no-execution")
        }
      if (committed && verdict != AttemptStatus.COMMITTED && verdict != AttemptStatus.UNRESOLVED) fail(h, "G-lost-commit", "commit for $actionId with no committed record and no barrier")
      if (entered && verdict == AttemptStatus.REFUSED) fail(h, "G-lost-entry", "handler entered for $actionId but no record of any kind")
      resolved[a] = verdict
      if (verdict == AttemptStatus.UNRESOLVED && durable.activeRun?.phase == RunPhase.RECOVERY_REQUIRED) phaseAfter = Phase.RECOVERY_REQUIRED
    }
    h.model.settleAfterCancel(resolved, phaseAfter, reopenRec.step)
    if (phaseAfter == Phase.RECOVERY_REQUIRED) {
      durable.activeRun?.recoveryActionKey?.let { h.model.bind(reopenRec.step, it) }
    }
  }

  // ---- trace-global invariants (spec §2.5) -----------------------------------------------------

  suspend fun invariants(h: Harness) {
    val authorised = h.model.attempts.filter { it.status != AttemptStatus.REFUSED && it.status != AttemptStatus.REUSED }.map { it.op to it.ordinal }
    val entries = h.ledger.entries.map { it.op to it.ordinal }
    invariantsOver(entries, authorised, h.diagnostics())
    val durable = h.durableState()
    val records = durable?.let { (it.activeRun?.actions ?: emptyList()) + it.completedActions } ?: emptyList()
    val commits = h.ledger.commits
    // I2: no entry under a rejected token. Rejected confirmations never schedule an entry, so an
    // entry whose step is a REJECTED authorization is a violation.
    for (e in h.ledger.entries) {
      val attempt = h.model.attempts.firstOrNull { it.op == e.op && it.ordinal == e.ordinal }
      val authStep = attempt?.authorizedBy
      check(h, "I2", attempt != null && (authStep == null || h.model.authorizations[authStep] != Authorization.REJECTED)) { "entry ${e.op}#${e.ordinal} under a rejected authorization" }
    }
    // I3
    for (op in commits.map { it.op }.distinct()) {
      val n = commits.count { it.op == op }
      if (h.model.dedupe) {
        val guarded = h.model.attempts.any { it.op == op && (it.status == AttemptStatus.COMMITTED || it.status == AttemptStatus.UNRESOLVED) }
        check(h, "I3", !(guarded && n > 1)) { "dedupe on: $n commits for $op" }
      } else {
        check(h, "I3", n <= authorised.count { it.first == op }) { "dedupe off: $n commits for $op exceed authorised entries" }
      }
    }
    // I4
    for (r in records.filter { it.committed }) {
      val byId = commits.any { it.actionId == r.actionId }
      val recovered = h.model.attempts.any { a -> a.status == AttemptStatus.COMMITTED && h.model.keyOf(Binding.FromStep(a.keyStep ?: -1)) == r.key }
      val reused = commits.any { it.op == r.arguments["op"].toString().trim('"') } && h.model.dedupe
      check(h, "I4", byId || recovered || reused) { "committed record ${r.actionId} has no commit, recovery or reuse" }
    }
    // I5
    for (c in commits) {
      val matching = records.filter { it.actionId == c.actionId }
      check(h, "I5", matching.size == 1) { "commit ${c.actionId} matches ${matching.size} records" }
      val st = matching.single().status
      check(h, "I5", st is ActionStatus.Completed || st is ActionStatus.Started || st is ActionStatus.Uncertain) { "commit ${c.actionId} record is $st" }
    }
    // I6
    val held = h.trace.filter { it.op is Operation.CancelRun }
    for (rec in held) {
      val overlapEntries = (rec.result as Outcome.Cancelled).overlap?.let { rec.observations.entries.size } ?: 0
      check(h, "I6", overlapEntries <= rec.prediction.entries.size) { "a second run entered the handler while held" }
    }
  }

  /** I1 as a pure function so it is unit-testable: every entry must be an authorised attempt. */
  fun invariantsOver(entries: List<Pair<String, Int>>, authorised: List<Pair<String, Int>>, diagnostics: String) {
    for (e in entries) {
      if (authorised.count { it == e } < 1) throw SequenceFailure("I1", "entry $e was never authorised", diagnostics)
      if (entries.count { it == e } > 1) throw SequenceFailure("I1", "entry $e recorded twice", diagnostics)
    }
  }
}
```

`I2` relies on `authorizations[attempt.step]`: for a confirmed write, the attempt's `step` is the `Approve` step, whose authorization entry is the pausing step's; adjust `record()` in the model so an attempt created on `Approve` carries `step = pausedAtStep` for authorization lookup while keeping the approving step for ordering, or look the authorization up through `keyStep`. Pick one and make `ReferenceModelTest` reflect it.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*ChecksTest*' -q`
Expected: PASS, eleven tests (`ChecksTest` imports `assertNotNull` and `es.wiyarmir.pizco.session.ActionStatus` for the durable-record pin). A failure here is either a check wrongly stated (fix the check from the spec) or an engine defect (stop; go to Task 9's procedure before touching core).

- [ ] **Step 5: Commit**

```bash
git add pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/
git commit -m "test: add outcome checks, invariants I1-I6, refusal table and cancellation guarantee"
```

---

### Task 6: Interpreter — choice list to sequence

**Files:**
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/Interpreter.kt`
- Test: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/InterpreterTest.kt`

**Interfaces:**
- Consumes: Task 3 (`ReferenceModel.predict/advance/legalKinds/stepsWithBindings/unresolvedSteps`, `Observations.of`).
- Produces: `fun interpret(choices: List<Int>): Sequence`.

- [ ] **Step 1: Write the failing tests**

```kotlin
package es.wiyarmir.pizco.testing.generated

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InterpreterTest {
  @Test
  fun shortChoiceListsInterpret() {
    assertEquals(Sequence(dedupe = false, emptyList()), interpret(emptyList()))
    val one = interpret(listOf(0))
    assertTrue(one.operations.size <= 1)
    val two = interpret(listOf(1, 0))
    assertEquals(true, two.dedupe)
  }

  @Test
  fun zerosGiveTheSimplestSequence() {
    val seq = interpret(List(8) { 0 })
    assertEquals(false, seq.dedupe)
    val first = seq.operations.first()
    assertEquals(Operation.Send(Script(listOf(Turn.Text))), first)
  }

  @Test
  fun isDeterministic() {
    val xs = listOf(1, 17, 200, 3, 99, 4, 250, 8, 0, 12, 77)
    assertEquals(interpret(xs), interpret(xs))
  }

  @Test
  fun neverSelectsAnUnreachableBarrier() {
    repeat(500) { i ->
      val xs = List(24) { j -> (i * 31 + j * 17) % 256 }
      for (op in interpret(xs).operations.filterIsInstance<Operation.CancelRun>()) {
        val writes = op.script.turns.filterIsInstance<Turn.Write>()
        if (op.barrier in setOf(BarrierPoint.WRITE_STARTS, BarrierPoint.DOMAIN_COMMITS, BarrierPoint.TOOL_RETURNS)) {
          assertTrue(writes.isNotEmpty(), "tool barrier without a write: $op")
        }
        assertTrue(writes.none { it.fault == Fault.StoreRefusal }, "store refusal inside CancelRun: $op")
      }
    }
  }

  @Test
  fun replayThroughHarnessRunsEveryInterpretedSequence() = kotlinx.coroutines.test.runTest {
    repeat(30) { i ->
      val xs = List(20) { j -> (i * 53 + j * 7) % 256 }
      runSequence(this, interpret(xs))
    }
  }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :pizco-testing:jvmTest --tests '*InterpreterTest*' -q`
Expected: compilation error, `interpret` unresolved.

- [ ] **Step 3: Write `Interpreter.kt`**

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault

private val OPS = listOf("A", "B", "C")

/** Weighted candidate order per kind. Order is stable; zero selects the first. */
private val KIND_ORDER = listOf(Kind.SEND, Kind.APPROVE, Kind.RECOVER, Kind.RECONCILE, Kind.REJECT, Kind.CANCEL_RUN, Kind.REOPEN)
private val KIND_WEIGHT = mapOf(Kind.SEND to 6, Kind.APPROVE to 4, Kind.RECOVER to 4, Kind.RECONCILE to 2, Kind.REJECT to 2, Kind.CANCEL_RUN to 2, Kind.REOPEN to 2)

/** Fraction of choice space (out of 256) reserved for an illegal variant of the chosen kind. */
private const val ILLEGAL_SHARE = 32

private class Choices(private val xs: List<Int>) {
  var i = 0
  val exhausted: Boolean get() = i >= xs.size
  fun next(): Int? = if (exhausted) null else xs[i++]
  fun <T> pick(candidates: List<T>, weight: (T) -> Int = { 1 }): T? {
    val x = next() ?: return null
    val total = candidates.sumOf(weight)
    var r = x % total
    for (c in candidates) { r -= weight(c); if (r < 0) return c }
    return candidates.last()
  }
}

fun interpret(choices: List<Int>): Sequence {
  val c = Choices(choices)
  val dedupe = (c.next() ?: return Sequence(false, emptyList())) % 2 == 1
  val model = ReferenceModel(dedupe)
  val ops = ArrayList<Operation>()
  while (!c.exhausted) {
    val step = ops.size + 1
    val legal = model.legalKinds().filter { it in KIND_ORDER }.sortedBy { KIND_ORDER.indexOf(it) }
    if (legal.isEmpty()) break
    val kind = c.pick(legal) { KIND_WEIGHT[it]!! } ?: break
    val illegal = (c.next() ?: break) >= 256 - ILLEGAL_SHARE
    val op = build(c, model, step, kind, illegal) ?: break
    val p = model.predict(step, op)
    ops += op
    model.advance(step, op, p, Observations.of(p))
    if (p.captures && p.refusal == null) model.bind(step, es.wiyarmir.pizco.ActionKey("sym-$step"))
    if (op is Operation.CancelRun) {
      // The held run is cancelled by the harness; the interpreter settles it as idle with its
      // in-flight attempts unresolved so later ops stay legal and conservative.
      model.settleAfterCancel(model.attempts.filter { it.step == step }.associateWith { AttemptStatus.UNRESOLVED }, Phase.IDLE, step)
    }
  }
  return Sequence(dedupe, ops)
}

private fun build(c: Choices, model: ReferenceModel, step: Int, kind: Kind, illegal: Boolean): Operation? =
  when (kind) {
    Kind.SEND -> {
      val script = script(c, model, allowStoreRefusal = true) ?: return null
      if (illegal && model.phase == Phase.IDLE) Operation.Approve(Binding.Unknown) else Operation.Send(script)
    }
    Kind.APPROVE, Kind.REJECT -> {
      val binding = decisionBinding(c, model, illegal) ?: return null
      if (kind == Kind.APPROVE) Operation.Approve(binding) else Operation.Reject(binding)
    }
    Kind.RECOVER -> {
      val binding = recoveryBinding(c, model, illegal) ?: return null
      // Truthful to the ledger for the pending recovery (spec: no false resolutions); for an
      // illegal binding the resolution is irrelevant, the call is refused before it is read.
      val candidates = if (binding is Binding.FromStep && binding.step == model.pausedAtStep) model.truthfulResolutions(binding.step) else Resolution.entries
      val resolution = c.pick(candidates) ?: return null
      Operation.Recover(binding, resolution)
    }
    Kind.RECONCILE -> {
      val binding = reconcileBinding(c, model, illegal) ?: return null
      val truthful = if (binding is Binding.FromStep) model.truthfulResolutions(binding.step).filter { it != Resolution.ABORT } else emptyList()
      val candidates = truthful.ifEmpty { listOf(Resolution.SUCCEEDED, Resolution.DID_NOT_HAPPEN) }
      val resolution = c.pick(candidates) ?: return null
      Operation.Reconcile(binding, resolution)
    }
    Kind.CANCEL_RUN -> {
      if (model.phase != Phase.IDLE) return build(c, model, step, Kind.SEND, illegal)
      val script = script(c, model, allowStoreRefusal = false) ?: return null
      val reachable = reachable(model, script)
      val barrier = c.pick(reachable) ?: return null
      val overlap = if (illegal) overlap(c, model) else null
      Operation.CancelRun(script, barrier, overlap)
    }
    Kind.REOPEN -> Operation.Reopen
  }

private fun script(c: Choices, model: ReferenceModel, allowStoreRefusal: Boolean): Script? {
  val length = (c.pick(listOf(0, 1, 2)) ?: return null)
  val turns = ArrayList<Turn>()
  repeat(length) {
    val kind = c.pick(listOf("write", "read")) { if (it == "write") 3 else 1 } ?: return null
    if (kind == "read") turns += Turn.Read
    else {
      val op = c.pick(OPS) ?: return null
      val policy = c.pick(listOf(Policy.ALLOW, Policy.CONFIRM, Policy.DENY)) { if (it == Policy.ALLOW) 3 else 1 } ?: return null
      val faults = buildList {
        add(Fault.NoFault); add(Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)); add(Fault.Ledger(LedgerFault.THROW_BEFORE_COMMIT)); add(Fault.Ledger(LedgerFault.FAILURE_BEFORE_COMMIT))
        if (allowStoreRefusal) add(Fault.StoreRefusal)
      }
      val fault = c.pick(faults) { if (it == Fault.NoFault) 4 else 1 } ?: return null
      turns += Turn.Write(op, policy, fault)
    }
  }
  val terminal = c.pick(listOf(Turn.Text, Turn.Ask, Turn.ModelError)) { if (it == Turn.Text) 3 else 1 } ?: return null
  turns += terminal
  return Script(turns)
}

private fun decisionBinding(c: Choices, model: ReferenceModel, illegal: Boolean): Binding? {
  val current = model.pausedAtStep
  if (!illegal && current != null && model.phase == Phase.AWAITING_CONFIRMATION) return Binding.FromStep(current)
  val stale = model.stepsWithBindings().filter { it != current }
  return c.pick(listOf(Binding.Unknown) + stale.map { Binding.FromStep(it) })
}

private fun recoveryBinding(c: Choices, model: ReferenceModel, illegal: Boolean): Binding? {
  val current = model.pausedAtStep
  if (!illegal && current != null && model.phase == Phase.RECOVERY_REQUIRED) return Binding.FromStep(current)
  val stale = model.stepsWithBindings().filter { it != current }
  return c.pick(listOf(Binding.Unknown) + stale.map { Binding.FromStep(it) })
}

private fun reconcileBinding(c: Choices, model: ReferenceModel, illegal: Boolean): Binding? {
  val unresolved = model.unresolvedSteps().filter { model.phase == Phase.IDLE || it != model.pausedAtStep }
  if (!illegal && unresolved.isNotEmpty()) return c.pick(unresolved.map { Binding.FromStep(it) })
  val others = model.stepsWithBindings().filter { it !in unresolved }
  return c.pick(listOf(Binding.Unknown) + others.map { Binding.FromStep(it) })
}

private fun overlap(c: Choices, model: ReferenceModel): Operation? =
  c.pick(listOf(Operation.Send(Script(listOf(Turn.Text))), Operation.Approve(Binding.Unknown), Operation.Recover(Binding.Unknown, Resolution.ABORT), Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN)))

/** Spec §3.3: reachable barrier targets for this script against the model state. */
fun reachable(model: ReferenceModel, script: Script): List<BarrierPoint> {
  val p = model.predict(Int.MAX_VALUE, Operation.Send(script))
  val first = p.entries.firstOrNull()
  val points = ArrayList<BarrierPoint>()
  if (first != null) {
    points += BarrierPoint.WRITE_STARTS
    if (first.commits) points += BarrierPoint.DOMAIN_COMMITS
    if (first.fault == Fault.NoFault) points += BarrierPoint.TOOL_RETURNS
  }
  points += BarrierPoint.PERSIST_BEGINS
  points += BarrierPoint.PERSIST_COMMITS
  points += BarrierPoint.RESULT_DELIVERED
  return points
}
```

`truthfulResolutions` comes from Task 3's model and reads `Attempt.committed`, which `record()` sets from the observed commits, so a generated `Recover` or `Reconcile` on a valid target always agrees with the ledger.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*InterpreterTest*' -q`
Expected: PASS, five tests. The replay test is the first time interpreted sequences meet the engine at volume; a `SequenceFailure` here must be triaged per Task 9 before any check is loosened.

- [ ] **Step 5: Commit**

```bash
git add pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/
git commit -m "test: add the choice-list interpreter with barrier reachability"
```

---

### Task 7: Coverage, seed override and the property test

**Files:**
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/Coverage.kt`
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/SeedOverride.kt`
- Create: `pizco-testing/src/jvmTest/kotlin/es/wiyarmir/pizco/testing/generated/SeedOverride.jvm.kt`
- Create: `pizco-testing/src/androidHostTest/kotlin/es/wiyarmir/pizco/testing/generated/SeedOverride.android.kt`
- Create: `pizco-testing/src/appleTest/kotlin/es/wiyarmir/pizco/testing/generated/SeedOverride.apple.kt`
- Create: `pizco-testing/src/jsTest/kotlin/es/wiyarmir/pizco/testing/generated/SeedOverride.js.kt`
- Create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/GeneratedSequenceTest.kt`
- Modify: `pizco-testing/build.gradle.kts` — pass the system property into the JVM test task.

**Interfaces:**
- Consumes: Tasks 3–6.
- Produces: `class Coverage { fun record(h, rec); fun missing(): List<String> }`, `expect fun sequenceSeedOverride(): Long?`, the test class.

- [ ] **Step 1: Write `Coverage.kt`**

```kotlin
package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault

/** Spec §4.2: every required event must be observed at least once across one test-owned run. */
class Coverage {
  private val counts = HashMap<String, Int>()

  private fun hit(key: String) {
    counts[key] = (counts[key] ?: 0) + 1
  }

  fun record(h: Harness, rec: StepRecord) {
    hit("dedupe=${h.model.dedupe}")
    val p = rec.prediction
    val o = rec.observations
    when (val op = rec.op) {
      is Operation.Approve -> if (p.refusal == null && o.entries.isNotEmpty()) hit("approve-entered")
      is Operation.Reject -> if (p.refusal == null) hit("reject")
      is Operation.Recover -> if (p.refusal == null) hit("recover-${op.resolution}")
      is Operation.Reconcile -> if (p.refusal == null) hit("reconcile-${op.resolution}")
      is Operation.CancelRun -> hit("cancel-${op.barrier}")
      Operation.Reopen -> {
        val prev = h.trace.getOrNull(rec.step - 2)
        val phaseBefore = prev?.prediction?.phaseAfter
        when {
          phaseBefore == Phase.AWAITING_CONFIRMATION -> hit("reopen-awaiting-confirmation")
          phaseBefore == Phase.RECOVERY_REQUIRED || prev?.prediction?.storeRefusalFires == true -> hit("reopen-recovery-required")
          h.model.unresolvedSteps().isNotEmpty() -> hit("reopen-idle-unresolved")
        }
      }
      is Operation.Send -> {}
    }
    for ((op, ord) in o.ledgerFaultsFired) {
      val entry = p.entries.firstOrNull { it.op == op && it.ordinal == ord } ?: continue
      hit("fault-${(entry.fault as Fault.Ledger).fault}")
    }
    if (o.storeRefusalsFired > 0) hit("fault-STORE_REFUSAL")
    if ("unresolved_write" in p.refusedCodes) hit("refused-unresolved-write")
    if (p.reused.isNotEmpty()) hit("dedupe-reuse")
    p.refusal?.let { hit("illegal-$it") }
    if (rec.op is Operation.CancelRun && rec.op.overlap != null) hit("illegal-overlap")
  }

  fun missing(): List<String> = REQUIRED.filter { (counts[it] ?: 0) == 0 }

  companion object {
    val REQUIRED: List<String> =
      listOf("dedupe=true", "dedupe=false", "approve-entered", "reject") +
        LedgerFault.entries.map { "fault-$it" } + listOf("fault-STORE_REFUSAL") +
        Resolution.entries.map { "recover-$it" } +
        listOf("reconcile-SUCCEEDED", "reconcile-DID_NOT_HAPPEN", "refused-unresolved-write", "dedupe-reuse") +
        BarrierPoint.entries.map { "cancel-$it" } +
        listOf("reopen-awaiting-confirmation", "reopen-recovery-required", "reopen-idle-unresolved") +
        Refusal.entries.map { "illegal-$it" } + listOf("illegal-overlap")
  }
}
```

- [ ] **Step 2: Write the seed override `expect`/`actual`s**

`commonTest/.../generated/SeedOverride.kt`:
```kotlin
package es.wiyarmir.pizco.testing.generated

/** JVM reads system property `PIZCO_SEQUENCE_SEED`; every other target returns null (fixed seed). */
expect fun sequenceSeedOverride(): Long?
```

`jvmTest/.../SeedOverride.jvm.kt` and `androidHostTest/.../SeedOverride.android.kt` (identical bodies):
```kotlin
package es.wiyarmir.pizco.testing.generated

actual fun sequenceSeedOverride(): Long? = System.getProperty("PIZCO_SEQUENCE_SEED")?.toLongOrNull()
```

`appleTest/.../SeedOverride.apple.kt` and `jsTest/.../SeedOverride.js.kt`:
```kotlin
package es.wiyarmir.pizco.testing.generated

actual fun sequenceSeedOverride(): Long? = null
```

In `pizco-testing/build.gradle.kts`, after the `kotlin { ... }` block, forward the property:
```kotlin
tasks.withType<Test>().configureEach {
  System.getProperty("PIZCO_SEQUENCE_SEED")?.let { systemProperty("PIZCO_SEQUENCE_SEED", it) }
}
```
Invocation: `./gradlew :pizco-testing:jvmTest -DPIZCO_SEQUENCE_SEED=123 --tests '*GeneratedSequenceTest*'`.

- [ ] **Step 3: Write the failing property test**

```kotlin
package es.wiyarmir.pizco.testing.generated

import io.kotest.property.Arb
import io.kotest.property.PropTestConfig
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.checkAll
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class GeneratedSequenceTest {
  @Test
  fun generatedSequencesCoverRequiredEvents() = runTest(timeout = 120.seconds) {
    val coverage = Coverage()
    for (seq in MandatoryPrefixes.all) runSequence(this, seq, coverage)
    val seed = sequenceSeedOverride() ?: 41L
    checkAll(200, PropTestConfig(seed = seed), Arb.list(Arb.int(0..255), 1..64)) { xs ->
      val seq = interpret(xs)
      try {
        runSequence(this@runTest, seq, coverage)
      } catch (e: SequenceFailure) {
        throw AssertionError("choices=$xs\n${seq.render()}\n${e.message}", e)
      }
    }
    val missing = coverage.missing()
    assertTrue(missing.isEmpty(), "required events never observed: $missing")
  }
}
```

And `MandatoryPrefixes` in the same file, one `Sequence` per required event family, written from the `ChecksTest` sequences of Task 5 plus the missing ones:

```kotlin
object MandatoryPrefixes {
  private fun w(op: String, policy: Policy = Policy.ALLOW, fault: Fault = Fault.NoFault) = Turn.Write(op, policy, fault)
  private fun s(vararg t: Turn) = Script(t.toList() + Turn.Text)

  val all: List<Sequence> =
    listOf(
      Sequence(true, listOf(Operation.Send(s(w("A", Policy.CONFIRM))), Operation.Approve(Binding.FromStep(1)), Operation.Send(s(w("A"))))),
      Sequence(false, listOf(Operation.Send(s(w("A", Policy.CONFIRM))), Operation.Reject(Binding.FromStep(1)), Operation.Send(s(w("A"))))),
      Sequence(true, listOf(Operation.Send(s(w("A", fault = Fault.Ledger(es.wiyarmir.pizco.testing.LedgerFault.FAILURE_BEFORE_COMMIT)))))),
      Sequence(true, listOf(Operation.Send(s(w("A", fault = Fault.Ledger(es.wiyarmir.pizco.testing.LedgerFault.THROW_BEFORE_COMMIT)))), Operation.Recover(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN))),
      Sequence(true, listOf(Operation.Send(s(w("A", fault = Fault.Ledger(es.wiyarmir.pizco.testing.LedgerFault.THROW_AFTER_COMMIT)))), Operation.Recover(Binding.FromStep(1), Resolution.SUCCEEDED))),
      Sequence(false, listOf(Operation.Send(s(w("A", fault = Fault.Ledger(es.wiyarmir.pizco.testing.LedgerFault.THROW_AFTER_COMMIT)))), Operation.Recover(Binding.FromStep(1), Resolution.ABORT), Operation.Send(s(w("A"))), Operation.Reopen, Operation.Reconcile(Binding.FromStep(1), Resolution.SUCCEEDED))),
      Sequence(true, listOf(Operation.Send(s(w("B", fault = Fault.Ledger(es.wiyarmir.pizco.testing.LedgerFault.THROW_BEFORE_COMMIT)))), Operation.Recover(Binding.FromStep(1), Resolution.ABORT), Operation.Reconcile(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN))),
      Sequence(true, listOf(Operation.Send(s(w("A", fault = Fault.StoreRefusal))), Operation.Reopen, Operation.Recover(Binding.FromStep(2), Resolution.SUCCEEDED))),
      Sequence(true, listOf(Operation.Send(s(w("A", Policy.CONFIRM))), Operation.Reopen, Operation.Approve(Binding.FromStep(1)))),
    ) +
      BarrierPoint.entries.map { Sequence(true, listOf(Operation.CancelRun(s(w("A")), it, overlap = Operation.Send(s())), Operation.Reopen)) } +
      listOf(
        Sequence(true, listOf(Operation.Approve(Binding.Unknown), Operation.Recover(Binding.Unknown, Resolution.ABORT), Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN))),
        Sequence(true, listOf(Operation.Send(s(w("A", Policy.CONFIRM))), Operation.Send(s()), Operation.Recover(Binding.FromStep(1), Resolution.ABORT), Operation.Reconcile(Binding.FromStep(1), Resolution.DID_NOT_HAPPEN), Operation.Approve(Binding.FromStep(1)))),
        Sequence(true, listOf(Operation.CancelRun(s(w("A")), BarrierPoint.WRITE_STARTS, overlap = Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN)), Operation.Reopen)),
      )
}
```

- [ ] **Step 4: Run the test**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*GeneratedSequenceTest*' -q`
Expected: PASS, with no missing events. If `missing` is non-empty, add a mandatory prefix for that event; do not lower `REQUIRED`. If a `SequenceFailure` appears, go to Task 9 before changing anything.

- [ ] **Step 5: Commit**

```bash
git add pizco-testing/
git commit -m "test: add the generated-sequence property with mandatory prefixes and coverage"
```

---

### Task 8: Shrink proof

**Files:**
- Modify: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/GeneratedSequenceTest.kt`

- [ ] **Step 1: Add the failing-on-purpose shrink test**

```kotlin
  /**
   * Spec §4.5: a seeded failure shrinks, and the minimal failing candidate replays to the same
   * failure through the direct path. The property fails whenever a sequence contains two Write
   * turns; kotest should shrink toward a short list.
   */
  /** The deliberate failure: a symbolic property over the sequence, used both ways below. */
  private fun proofProperty(seq: Sequence) {
    val writes = seq.operations.filterIsInstance<Operation.Send>().sumOf { s -> s.script.turns.count { it is Turn.Write } }
    if (writes >= 2) throw SequenceFailure("PROOF", "two writes", seq.render())
  }

  @Test
  fun aSeededFailureShrinksAndReplays() = runTest(timeout = 120.seconds) {
    val failing = mutableListOf<List<Int>>()
    val error =
      runCatching {
        checkAll(100, PropTestConfig(seed = 7L), Arb.list(Arb.int(0..255), 8..64)) { xs ->
          try {
            proofProperty(interpret(xs))
          } catch (e: SequenceFailure) {
            failing += xs
            throw e
          }
        }
      }.exceptionOrNull()
    kotlin.test.assertNotNull(error, "the proof property must fail")
    val first = failing.first()
    val minimal = failing.minWith(compareBy({ it.size }, { it.sum() }))
    // Strict reduction: the minimal failing candidate must be strictly simpler than the first
    // failure kotest hit. The 8..64 lower bound keeps the first hit from already being minimal.
    kotlin.test.assertTrue(minimal.size < first.size || (minimal.size == first.size && minimal.sum() < first.sum()), "no shrinking happened: first=$first minimal=$minimal")
    // Symbolic replay reproduces the same deliberate failure through the direct path, with the
    // injected property applied to the interpreted sequence, not merely executed.
    val replay = interpret(minimal)
    val reproduced = kotlin.test.assertFailsWith<SequenceFailure> { proofProperty(replay) }
    kotlin.test.assertEquals("PROOF", reproduced.id)
    runSequence(this, replay)
  }
```

- [ ] **Step 2: Run it**

Run: `./gradlew ktfmtFormat :pizco-testing:jvmTest --tests '*GeneratedSequenceTest*' -q`
Expected: PASS, both tests.

- [ ] **Step 3: Commit**

```bash
git add pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/GeneratedSequenceTest.kt
git commit -m "test: prove a seeded sequence failure shrinks and replays"
```

---

### Task 9: Run on every target; triage any defect

**Files:**
- Possibly create: `pizco-testing/src/commonTest/kotlin/es/wiyarmir/pizco/testing/generated/GeneratedRegressionTest.kt`
- Possibly modify: `pizco-core/...` under a ruling.

- [ ] **Step 1: Run the full verification set**

```
./gradlew ktfmtCheck
./gradlew :pizco-testing:jvmTest
./gradlew :pizco-testing:testAndroidHostTest :pizco-testing:iosSimulatorArm64Test :pizco-testing:macosArm64Test :pizco-testing:jsNodeTest
./gradlew :pizco-testing:compileTestKotlinIosArm64
```

Expected: all green. Record the real wall time of `jsNodeTest` and `iosSimulatorArm64Test` for the evidence note.

- [ ] **Step 2: If a `SequenceFailure` appears**, use superpowers:systematic-debugging. First decide whether the check or the engine is wrong, citing the spec row. Three outcomes:

1. The check misreads the contract: fix the check, add the sequence to `ChecksTest` as a passing pin.
2. Engine defect: write the shrunk sequence as a symbolic regression in `GeneratedRegressionTest` (format below), fix core, add a ruling row, make the regression pass.
3. Maintainer-accepted quarantine (never for at-most-once, lost barrier or execution-after-reject): roadmap entry, regression with `assertFailsWith<SequenceFailure>` so it fails when the defect disappears.

Regression format:

```kotlin
class GeneratedRegressionTest {
  /** R-2xx: <one line>. Shrunk from seed 41 on 2026-10-xx. Violated: I3. */
  @Test
  fun unresolvedBarrierSurvivesAbortThenReopen() = runTest {
    runSequence(this, Sequence(dedupe = true, listOf(
      Operation.Send(Script(listOf(Turn.Write("A", Policy.CONFIRM, Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT)), Turn.Text))),
      Operation.Approve(Binding.FromStep(1)),
      Operation.Recover(Binding.FromStep(2), Resolution.ABORT),
      Operation.Send(Script(listOf(Turn.Write("A", Policy.ALLOW, Fault.NoFault), Turn.Text))),
    )))
  }
}
```

- [ ] **Step 3: Commit** whatever Step 2 produced, one commit per defect, subject `fix(core): …` with the ruling id in the body, or `test: pin …` for a corrected check.

---

### Task 10: Documentation

**Files:**
- Create: `docs/decisions/0011-generated-sequences-and-reference-model.md`
- Modify: `docs/decisions/rulings.md` (append rows)
- Modify: `docs/roadmap.md` (row 4 → rows 4.1, 4.2, 4.3; 4.1 scope and exit evidence with the commands run)
- Modify: `docs/testing-strategy.md:125` (Layer 1 generated-sequence paragraph: name the suite and commands)
- Modify: `docs/evidence/README.md` (short entry: coverage counts, iteration count, seed, per-target wall time, "no defects found in this run" or the regression list)

- [ ] **Step 1: Write ADR 0011** with these sections, each copied from the spec rather than re-derived: Context (strategy Layer 1 requirement, R-04 deferral), Decision (model guides generation, outcome checks plus invariants, kotest-property as a dependency only, choice-list encoding, symbolic regressions), Model state and advancing rules (spec §2.1–2.2), Fixture contracts (`LedgerTool`, `CountingStore`, hooks), Outcome checks (spec §2.3 table), Cancellation guarantee (spec §2.4 wording verbatim), Invariants I1–I6 (spec §2.5 table), Refusals (spec §2.6 table), Coverage (spec §4.2 table), Regressions format, Consequences (no custom shrinker; shrunk lists re-interpret; cooperative wall-clock guard), Status.

- [ ] **Step 2: Append rulings**, one row each, continuing the numbering after the last existing `R-` row, in the existing column format `| id | ruling | source | cost | status |`:
  - kotest-property 6.2.5 adopted as a dependency only; assertions stay on kotlin.test; verified on five targets before pinning.
  - Model guides generation; checks are host-observable outcomes plus trace-global invariants; the model never advances from snapshots.
  - Faults scheduled up front, observed through fixtures; unreachable faults are unfired.
  - Policy decisions are generated conditions, not faults.
  - Recovery answers agree with the ledger; false resolutions out of scope.
  - Ledger exposes duplicates (append-only).
  - Store refusal is `StoreFailure.Io("fixture:<slot>")`, targets the post-return persist, forces `Reopen`.
  - Cancellation guarantee wording (spec §2.4 quote).
  - Refusals matched by result type and code, with no-effect assertions.
  - Sequence-wide unique `ActionId`s join ledger entries to records.
  - Symbolic regressions; empty regression class not created.
  - Coverage owned by one test.
  - Milestone 4 cut into 4.1/4.2/4.3.

- [ ] **Step 3: Roadmap**: replace the single row `**4**` with three rows. Row 4.1 scope: "Generated operation sequences in `pizco-testing` (`GeneratedSequenceTest`): kotest-property choice lists interpreted against an independent reference model; `LedgerTool`/`CountingStore` fixtures; invariants I1–I6; refusal table; cancellation guarantee; mandatory coverage; symbolic regressions". Exit evidence: the four commands from Task 9 Step 1, verbatim, with the date run. Rows 4.2 and 4.3 keep the original scope text split: "browser runner and consumer" and "held-out 100-task corpus", unstarted.

- [ ] **Step 4: Testing strategy**: at the Layer 1 paragraph beginning "After the hand-written scenarios work, add generated operation sequences", append one sentence naming `pizco-testing`'s `GeneratedSequenceTest`, ADR 0011, and the command `./gradlew :pizco-testing:jvmTest --tests '*GeneratedSequenceTest*'`. Do not rewrite the paragraph.

- [ ] **Step 5: Evidence README**: add a dated entry under the existing structure with: suite name, seed 41, 200 iterations plus the number of mandatory prefixes, the `Coverage.REQUIRED` size and that all were observed, per-target wall time from Task 9, and either "no defects found in this run" or the regression ids.

- [ ] **Step 6: Run `./gradlew ktfmtCheck`** (docs changes do not affect it, but the branch must be green) and commit:

```bash
git add docs/
git commit -m "docs: ADR 0011, rulings, roadmap 4.1-4.3, strategy command and evidence for generated sequences"
```

- [ ] **Step 7: Push and update the draft PR description** (PR #11) to list what landed; do not reply to review comments.

```bash
git push
gh pr edit 11 --body-file <(cat <<'EOF'
...updated body listing spec, fixtures, suite, ADR 0011, rulings, roadmap rows, evidence...
EOF
)
```

Write the body in full before running it; the placeholder line above is only the shape.

---

## Self-review notes

- Spec §1.1–1.5: Tasks 3, 4, 6 (operations, harness, interpreter with illegal families). §1.6 exclusions: nothing generates deadlines, transcript bounds, budgets or provider id reuse.
- §2.1–2.2: Task 3. §2.3: Task 5 `afterStep`. §2.4: Task 5 `cancellation`. §2.5: Task 5 `invariants`. §2.6: Task 5 `refusal`.
- §3.1–3.2: Tasks 1–2. §3.3: Task 6 `reachable` plus the no-StoreRefusal-in-CancelRun rule in `script(...)`.
- §4.1: Task 6 `Choices`. §4.2: Task 7. §4.3: Task 4 watchdog and `close()`, Task 7 `runTest(timeout)`, seed override. §4.4: `SequenceFailure` carries diagnostics; Task 7 wraps with choices and rendered sequence. §4.5: Task 8. §4.6: Task 9.
- §5: Task 9. §6–7: Task 10 and Task 9 Step 1.
- Type names used across tasks: `Operation`, `Turn`, `Script`, `Fault`, `Policy`, `Binding`, `Resolution`, `BarrierPoint`, `Sequence`, `ReferenceModel`, `Prediction`, `PredictedEntry`, `Observations`, `Attempt`, `AttemptStatus`, `Authorization`, `Phase`, `Kind`, `Refusal`, `Harness`, `StepRecord`, `Outcome`, `Checks`, `SequenceFailure`, `runSequence`, `Coverage`, `interpret`, `reachable`, `sequenceSeedOverride`, `LedgerTool`, `LedgerEvent`, `LedgerFault`, `LedgerInput`, `ledgerArgs`, `CountingStore`. `markHeld()`, `truthfulResolutions(step)`, `activeScript`, `cursor`, `pausedIndex`, `Attempt.committed` and `Attempt.authorizedBy` are defined in Task 3 and consumed by Tasks 4–6; `actionIdFor(step, op, ordinal)` is defined in Task 4 and consumed by Task 5's cancellation oracle.
- Review round 1 corrections: cancelled runs are checked as an observed prefix bounded by the barrier (Task 5 `afterStep`); the cancellation oracle joins through the scripted action id and enforces §2.4's three alternatives exactly (Task 5 `cancellation`); the store refusal holds the return barrier until installed (Task 4 `scheduleFault`); continuations carry a script cursor and simulated state (Task 3 `walk`/`execute`/`predictDecision`/`predictRecover`); generated resolutions are truthful to the ledger (Task 6); the shrink proof requires strict reduction and reproduces the deliberate failure symbolically (Task 8).
