package es.wiyarmir.pizco.evaluation

import arrow.core.Either
import es.wiyarmir.pizco.ActionKey
import es.wiyarmir.pizco.ErrorCodes
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.RunId
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.Budgets
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.corpus.AcceptableGrading
import es.wiyarmir.pizco.evaluation.corpus.GradeStatus
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.evaluation.live.CompositeSink
import es.wiyarmir.pizco.evaluation.live.HumanReviewRecord
import es.wiyarmir.pizco.evaluation.live.SaveGate
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.PlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SaveMode
import es.wiyarmir.pizco.examples.dinner.SaveOperation
import es.wiyarmir.pizco.examples.dinner.SavedPlan
import es.wiyarmir.pizco.examples.dinner.SearchContract
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.llama.RunTerminal
import es.wiyarmir.pizco.policy.ExecutionPolicy
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RecoveryResolution
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.ActionRecord
import es.wiyarmir.pizco.session.ActionStatus
import es.wiyarmir.pizco.session.RunPhase
import es.wiyarmir.pizco.testing.EventRecorder
import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

internal fun saveMode(policy: SavePolicy): SaveMode =
  when (policy) {
    SavePolicy.allow -> SaveMode.ALLOW
    SavePolicy.confirm -> SaveMode.CONFIRM
    SavePolicy.deny -> SaveMode.DENY
  }

/** Created by the runner per scenario run and handed to the adapter factory. */
class ScenarioRun(val scenario: Scenario, val violations: DriverViolations)

fun interface ScenarioAdapters {
  fun adapterFor(run: ScenarioRun): ModelAdapter?
}

/**
 * Drives one [Scenario] end to end against a real [Session] and grades the result.
 *
 * The runner is the only place that knows how to answer the runtime's pauses on the scenario's
 * behalf: it feeds the conversation on `AwaitingInput`, answers confirmations from
 * [ScenarioPolicy.confirmation], and resolves recovery from [ScenarioPolicy.recovery]. A store
 * fault surfaces as `Failed(store_error)` and nothing else happens in that run, so the runner
 * reopens the session once over the same store: `open()` is what normalises the interrupted run
 * into either a recovery barrier or a discovered completion.
 */
class ScenarioRunner(
  private val adapters: ScenarioAdapters,
  private val repositoryFactory: (Scenario) -> PlanRepository = {
    InMemoryPlanRepository(it.initialState.plans)
  },
  private val clock: EpochClock = EpochClock { System.currentTimeMillis() },
  /** The variant's policy; the scripted suite uses the plain [DinnerPolicy] of the task file. */
  private val policyFactory: (Scenario) -> ExecutionPolicy = {
    DinnerPolicy(saveMode(it.policy.save))
  },
  /**
   * Sinks fanned out alongside the runner's own recorder. A [SaveGate] among them is also the gate
   * the runner tells about an answered clarification: the runner finds it by type rather than
   * taking a second parameter that could disagree with this list.
   */
  private val extraSinks: (Scenario) -> List<EventSink> = { emptyList() },
  /**
   * When a task declares a clarification spec, the driver answers `AwaitingInput`, not the script.
   */
  private val clarification: (Scenario) -> ClarificationDriver? = { null },
  /**
   * Live mode: [Scenario.followUpTurns] are sent as new user turns after a run ends `Completed`.
   * Off for the scripted suite, whose follow-ups belong to [Scenario.conversation].
   */
  private val liveTurns: Boolean = false,
  /**
   * Every string the runner hands to `session.send`, in order, with the clarification key when the
   * driver produced it. The runner is the only place that knows the user side of the conversation,
   * so a transcript that wants to read the way the model saw it is fed from here.
   */
  private val onUserTurn: (text: String, clarificationKey: String?) -> Unit = { _, _ -> },
  /**
   * The corpus ingredient map `excludesIngredients` resolves names through. The default resolves no
   * name, so a task naming an ingredient fails grading loudly until the corpus map is passed.
   */
  private val ingredients: IngredientMap = IngredientMap(emptyMap(), emptyMap()),
  /** The `search_recipes` contract every attempt's registry is built with (spec §2.7). */
  private val searchContract: SearchContract = SearchContracts.A0,
  /**
   * False runs the task without grading it (the smoke mode, M4.4 §1.10): no predicate runs, and the
   * status is [ScenarioStatus.NOT_GRADED].
   */
  private val grade: Boolean = true,
) {
  suspend fun run(scenario: Scenario): ScenarioReport {
    val mark = TimeSource.Monotonic.markNow()

    fun skipped(reason: String, adapterId: String? = null) =
      ScenarioReport(
        scenarioId = scenario.id,
        scenarioVersion = scenario.version,
        catalogue = scenario.catalogue,
        adapter = adapterId,
        status = ScenarioStatus.SKIPPED,
        skipReason = reason,
        wallMillis = mark.elapsedNow().inWholeMilliseconds,
      )

    // 1. catalogue and adapter
    val catalogue = RecipeCatalogues.byId(scenario.catalogue) ?: return skipped("unknown catalogue")
    val violations = DriverViolations()
    val adapter =
      adapters.adapterFor(ScenarioRun(scenario, violations))
        ?: return skipped("no adapter for scenario")
    val adapterId = adapter.identity.id

    // 2. domain, tools, store, policy, budgets
    val repository = repositoryFactory(scenario)
    val service = DinnerService(catalogue, repository)
    val counter = CountingDecorator()
    val tools = DinnerTools.registry(service, clock, counter, searchContract)
    val store = ScenarioFaultStore(scenario.faults)
    val policy = policyFactory(scenario)
    val budgets = scenario.budgets?.toBudgets() ?: Budgets()
    val sessionId = SessionId("scenario-${scenario.id}-${Random.nextLong().toString(16)}")
    val events = EventRecorder()
    val extra = extraSinks(scenario)
    val gate = extra.filterIsInstance<SaveGate>().firstOrNull()
    val sink: EventSink = if (extra.isEmpty()) events else CompositeSink(listOf(events) + extra)
    val driver = clarification(scenario)

    // 3. open
    fun newSession() =
      Session(
        sessionId,
        SessionConfig(
          adapter = adapter,
          tools = tools,
          instructions = DinnerInstructions.SYSTEM,
          policy = policy,
          store = store,
          budgets = budgets,
          epochClock = clock,
        ),
      )

    var session = newSession()
    val opened = session.open()
    if (opened is Either.Left) {
      return ScenarioReport(
        scenarioId = scenario.id,
        scenarioVersion = scenario.version,
        catalogue = scenario.catalogue,
        adapter = adapterId,
        status = ScenarioStatus.FAILED,
        terminal = null,
        predicates = listOf(PredicateResult("open", false, "open failed: ${opened.value}")),
        driverViolations = violations.all,
        wallMillis = mark.elapsedNow().inWholeMilliseconds,
      )
    }

    // 6. how the scenario answers a recovery barrier
    suspend fun resolution(record: ActionRecord): RecoveryResolution =
      when (scenario.policy.recovery) {
        RecoveryAnswer.abort -> RecoveryResolution.Abort
        RecoveryAnswer.reconcile_from_ledger -> {
          val planId = record.arguments.getValue("planId").jsonPrimitive.content
          val base = record.arguments.getValue("baseRevision").jsonPrimitive.int
          val operationId = SaveOperation.operationId(planId, base + 1)
          val entry = repository.ledger().firstOrNull { it.operationId == operationId }
          if (entry != null) {
            RecoveryResolution.Succeeded(
              PizcoJson.encodeToJsonElement(
                SavedPlan.serializer(),
                SavedPlan(entry.planId, entry.revision, entry.recipeIds.size),
              )
            )
          } else {
            RecoveryResolution.DidNotHappen("no ledger entry for $operationId")
          }
        }
      }

    if (scenario.conversation.isEmpty()) {
      return ScenarioReport(
        scenarioId = scenario.id,
        scenarioVersion = scenario.version,
        catalogue = scenario.catalogue,
        adapter = adapterId,
        status = ScenarioStatus.FAILED,
        terminal = null,
        predicates =
          listOf(
            PredicateResult("outcome", false, "no terminal result"),
            PredicateResult("conversation_consumed", false, "conversation is empty"),
          ),
        driverViolations = violations.all,
        wallMillis = mark.elapsedNow().inWholeMilliseconds,
      )
    }

    // 4. first turn
    var idx = 1
    var reopened = false
    val usage = LinkedHashMap<RunId, BudgetUsage>()
    var steps = 0
    var loopBound = false
    var strandedAwaitingInput = false
    var answered = 0
    var followUpIdx = 0
    val awaitingQuestions = mutableListOf<String>()
    /** First answered question per clarification key, by event ordinal. */
    val answeredKeyOrdinals = LinkedHashMap<String, Int>()
    var humanReview: HumanReviewRecord? = null
    onUserTurn(scenario.conversation[0].user, null)
    var result = session.send(scenario.conversation[0].user, sink)

    fun nextTurn(scenario: Scenario, index: Int): String =
      scenario.conversation[index].user.also { onUserTurn(it, null) }

    // 5. drive
    loop@ while (true) {
      usageOf(result)?.let { usage[result.runId] = it }
      steps++
      if (steps > 2 * budgets.maxTurns + 4) {
        loopBound = true
        break@loop
      }
      when (val current = result) {
        is RunResult.AwaitingInput -> {
          awaitingQuestions += current.question
          if (driver != null) {
            when (val decision = driver.decide(current.question, answered)) {
              is ClarificationDriver.Decision.Answer -> {
                answered++
                // The ordinal of the question just answered: the last ask the recorder saw.
                askOrdinals(events).lastOrNull()?.let {
                  answeredKeyOrdinals.putIfAbsent(decision.key, it)
                }
                gate?.clarificationAnswered(decision.key)
                onUserTurn(decision.text, decision.key)
                result = session.send(decision.text, sink)
              }
              is ClarificationDriver.Decision.HumanReview -> {
                humanReview = HumanReviewRecord(decision.reason.name, decision.question)
                break@loop
              }
            }
          } else if (idx < scenario.conversation.size) {
            result = session.send(nextTurn(scenario, idx++), sink)
          } else {
            strandedAwaitingInput = true
            break@loop
          }
        }
        is RunResult.AwaitingConfirmation ->
          result =
            session.resume(
              confirmationDecision(scenario.policy.confirmation, current.pending.actionKey),
              sink,
            )
        is RunResult.RecoveryRequired ->
          result = session.recover(current.action.key, resolution(current.action), sink)
        is RunResult.Failed -> {
          if (
            current.failure.code == FailureCodes.STORE_ERROR &&
              scenario.faults.isNotEmpty() &&
              !reopened
          ) {
            reopened = true
            session = newSession()
            val snapshot = session.open().getOrNull() ?: break@loop
            val activeRun = snapshot.state.activeRun
            if (activeRun?.phase == RunPhase.RECOVERY_REQUIRED) {
              val record = activeRun.actions.first { it.key == activeRun.recoveryActionKey }
              result = session.recover(record.key, resolution(record), sink)
            } else if (idx < scenario.conversation.size) {
              result = session.send(nextTurn(scenario, idx++), sink)
            } else break@loop
          } else {
            if (current.failure.code == FailureCodes.STORE_ERROR && scenario.faults.isNotEmpty()) {
              loopBound = true
            }
            break@loop
          }
        }
        is RunResult.Completed ->
          if (liveTurns && followUpIdx < scenario.followUpTurns.size) {
            val turn = scenario.followUpTurns[followUpIdx++]
            onUserTurn(turn, null)
            result = session.send(turn, sink)
          } else break@loop
        else -> break@loop
      }
    }

    // 7. observed
    val state = session.snapshots.value?.state
    val records =
      (state?.completedActions ?: emptyList()) + (state?.activeRun?.actions ?: emptyList())
    val committedSaveRecords = records.count { record ->
      val status = record.status
      record.toolName == DinnerToolNames.SAVE_PLAN &&
        status is ActionStatus.Completed &&
        status.outcome is ToolOutcome.Success &&
        record.committed
    }
    val ledger = repository.ledger()
    val totalUsage =
      usage.values.fold(BudgetUsage()) { a, b ->
        BudgetUsage(
          a.turns + b.turns,
          a.toolCalls + b.toolCalls,
          a.repairs + b.repairs,
          a.elapsedMillis + b.elapsedMillis,
        )
      }
    val plans = repository.list()
    val observed =
      Observed(
        terminal = result,
        plans = plans,
        ledger = ledger,
        catalogue = catalogue,
        totalUsage = totalUsage,
        saveInvocations = counter.count(DinnerToolNames.SAVE_PLAN),
        committedSaveRecords = committedSaveRecords,
        conversationConsumed =
          idx == scenario.conversation.size &&
            !strandedAwaitingInput &&
            (!liveTurns || followUpIdx == scenario.followUpTurns.size),
        runnerLoopBound = loopBound,
        askOrdinals = askOrdinals(events),
        answeredKeyOrdinals = answeredKeyOrdinals.toMap(),
        firstSaveDispatchOrdinal = firstSaveDispatchOrdinal(events),
        finalText = (result as? RunResult.Completed)?.text,
        pendingQuestion = (result as? RunResult.AwaitingInput)?.question,
        policyRejectedSaves = policyRejectedSaves(events),
        saveProposals = saveProposals(events),
      )

    // 8-10. trace, grading, terminal label
    val requiredClarificationKeys = scenario.clarification?.answers?.keys.orEmpty()
    val acceptable = scenario.acceptable.takeIf { grade }
    val acceptableGrade = acceptable?.let {
      // `classify` reads neither answers nor the interaction limit, so a task without a driver
      // grades its `questionAbout` through an answerless one.
      AcceptableGrading.grade(
        it,
        observed,
        requiredClarificationKeys,
        ingredients,
        driver ?: ClarificationDriver(answers = emptyMap(), maxInteractions = 0),
      )
    }
    val predicates =
      if (!grade || acceptableGrade != null) emptyList()
      else
        Grading.grade(
          checkNotNull(scenario.expected) {
            "task ${scenario.id} has neither expected nor acceptable"
          },
          observed,
          requiredClarificationKeys,
        )
    val status =
      if (!grade) ScenarioStatus.NOT_GRADED
      else
        when (acceptableGrade?.status) {
          GradeStatus.PASSED -> ScenarioStatus.PASSED
          GradeStatus.FAILED -> ScenarioStatus.FAILED
          GradeStatus.HUMAN_REVIEW -> ScenarioStatus.HUMAN_REVIEW
          null ->
            if (violations.all.isEmpty() && predicates.all { it.passed }) ScenarioStatus.PASSED
            else ScenarioStatus.FAILED
        }
    return ScenarioReport(
      scenarioId = scenario.id,
      scenarioVersion = scenario.version,
      catalogue = scenario.catalogue,
      adapter = adapterId,
      status = status,
      terminal = terminalLabel(result),
      predicates = predicates,
      acceptableGrade = acceptableGrade,
      trace = trace(events),
      ledger = ledger,
      finalPlans = plans.sortedBy { it.planId },
      saveInvocations = observed.saveInvocations,
      driverViolations = violations.all,
      usageByRun = usage.map { (runId, u) -> RunUsage(runId.value, u) },
      totalUsage = totalUsage,
      wallMillis = mark.elapsedNow().inWholeMilliseconds,
      awaitingInputQuestions = awaitingQuestions,
      humanReview = humanReview,
      askOrdinals = observed.askOrdinals,
      firstSaveDispatchOrdinal = observed.firstSaveDispatchOrdinal,
    )
  }

  private fun confirmationDecision(
    answer: ConfirmationAnswer,
    actionKey: ActionKey,
  ): ConfirmationDecision =
    when (answer) {
      ConfirmationAnswer.approve -> ConfirmationDecision.Approve(actionKey)
      ConfirmationAnswer.reject -> ConfirmationDecision.Reject(actionKey)
    }

  private fun usageOf(result: RunResult): BudgetUsage? =
    when (result) {
      is RunResult.Completed -> result.usage
      is RunResult.AwaitingInput -> result.usage
      is RunResult.AwaitingConfirmation -> result.usage
      is RunResult.Exhausted -> result.usage
      is RunResult.Failed -> result.usage
      is RunResult.RecoveryRequired -> result.usage
      is RunResult.Busy -> null
    }

  /** The shared vocabulary (R-220); this runner's form is where it came from. */
  private fun terminalLabel(result: RunResult): String = checkNotNull(RunTerminal.label(result))

  private class TraceBuilder(
    var runId: String,
    var actionId: String,
    val actionKey: String,
    var toolName: String,
    var arguments: JsonObject? = null,
    var dispatched: Boolean = false,
    var deduplicated: Boolean = false,
    var outcomeCode: String? = null,
  ) {
    fun build(): TraceEntry =
      TraceEntry(
        runId,
        actionId,
        actionKey,
        toolName,
        arguments,
        dispatched,
        deduplicated,
        outcomeCode,
      )
  }

  /** The recorder's list index is the ordinal; an ask is the `RunFinished` carrying it. */
  private fun askOrdinals(events: EventRecorder): List<Int> =
    events.events.withIndex().mapNotNull { (index, event) ->
      index.takeIf { event is RunEvent.RunFinished && event.result is RunResult.AwaitingInput }
    }

  /** `save_plan` proposals the policy denied, one per action key. */
  private fun policyRejectedSaves(events: EventRecorder): Int =
    events.events
      .filterIsInstance<RunEvent.ActionRejected>()
      .filter { it.toolName == DinnerToolNames.SAVE_PLAN && it.code == ErrorCodes.DENIED }
      .distinctBy { it.actionKey }
      .size

  /** `save_plan` proposals the model made, validated or rejected, one per action key. */
  private fun saveProposals(events: EventRecorder): Int =
    events.events
      .mapNotNull { event ->
        when {
          event is RunEvent.ActionValidated && event.action.toolName == DinnerToolNames.SAVE_PLAN ->
            event.actionKey
          event is RunEvent.ActionRejected && event.toolName == DinnerToolNames.SAVE_PLAN ->
            event.actionKey
          else -> null
        }
      }
      .distinct()
      .size

  private fun firstSaveDispatchOrdinal(events: EventRecorder): Int? =
    events.events
      .withIndex()
      .firstOrNull { (_, event) ->
        event is RunEvent.ActionStarted && event.toolName == DinnerToolNames.SAVE_PLAN
      }
      ?.index

  private fun trace(events: EventRecorder): List<TraceEntry> {
    val byKey = LinkedHashMap<ActionKey, TraceBuilder>()
    fun entry(key: ActionKey, runId: RunId, actionId: String, toolName: String) =
      byKey.getOrPut(key) { TraceBuilder(runId.value, actionId, key.value, toolName) }
    for (event in events.events) {
      when (event) {
        is RunEvent.ActionValidated -> {
          val builder =
            entry(event.actionKey, event.runId, event.action.actionId.value, event.action.toolName)
          builder.runId = event.runId.value
          builder.actionId = event.action.actionId.value
          builder.toolName = event.action.toolName
          builder.arguments = event.action.arguments
        }
        is RunEvent.ActionRejected -> {
          val builder = entry(event.actionKey, event.runId, event.actionId.value, event.toolName)
          builder.arguments = null
          builder.outcomeCode = event.code
        }
        is RunEvent.ActionStarted -> {
          entry(event.actionKey, event.runId, event.actionId.value, event.toolName).dispatched =
            true
        }
        is RunEvent.ActionDeduplicated -> {
          val builder = byKey[event.actionKey]
          if (builder != null) builder.deduplicated = true
        }
        is RunEvent.ActionCompleted -> {
          val builder = byKey[event.actionKey] ?: continue
          builder.outcomeCode =
            when (val outcome = event.outcome) {
              is ToolOutcome.Success -> null
              is ToolOutcome.Failure -> outcome.code
            }
        }
        else -> Unit
      }
    }
    return byKey.values.map { it.build() }
  }
}
