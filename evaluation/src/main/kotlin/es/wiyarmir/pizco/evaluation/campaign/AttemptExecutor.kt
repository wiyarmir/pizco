package es.wiyarmir.pizco.evaluation.campaign

import arrow.core.raise.catch
import es.wiyarmir.pizco.ActionRequest
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.BudgetUsage
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConfirmationAnswer
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.ScenarioReport
import es.wiyarmir.pizco.evaluation.ScenarioRunner
import es.wiyarmir.pizco.evaluation.ScenarioStatus
import es.wiyarmir.pizco.evaluation.TraceEntry
import es.wiyarmir.pizco.evaluation.corpus.GradeStatus
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.evaluation.live.AdapterProbe
import es.wiyarmir.pizco.evaluation.live.AttemptRecord
import es.wiyarmir.pizco.evaluation.live.AttemptSpec
import es.wiyarmir.pizco.evaluation.live.AttemptStatus
import es.wiyarmir.pizco.evaluation.live.ClarificationDriver
import es.wiyarmir.pizco.evaluation.live.DeterministicPlanner
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.FinalStateRecord
import es.wiyarmir.pizco.evaluation.live.Hardware
import es.wiyarmir.pizco.evaluation.live.HeapSampler
import es.wiyarmir.pizco.evaluation.live.LiveRunner
import es.wiyarmir.pizco.evaluation.live.Measures
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.ModelUnderTest
import es.wiyarmir.pizco.evaluation.live.NOT_MEASURED
import es.wiyarmir.pizco.evaluation.live.ProbeSink
import es.wiyarmir.pizco.evaluation.live.RequestedSampling
import es.wiyarmir.pizco.evaluation.live.ResponseMetadataRecord
import es.wiyarmir.pizco.evaluation.live.Sampling
import es.wiyarmir.pizco.evaluation.live.SaveGate
import es.wiyarmir.pizco.evaluation.live.StateDependentDinnerPolicy
import es.wiyarmir.pizco.evaluation.live.TranscriptSink
import es.wiyarmir.pizco.evaluation.live.UNAVAILABLE
import es.wiyarmir.pizco.evaluation.live.UsageRecord
import es.wiyarmir.pizco.evaluation.live.Variant
import es.wiyarmir.pizco.evaluation.live.record
import es.wiyarmir.pizco.evaluation.saveMode
import es.wiyarmir.pizco.examples.dinner.CommittedOperation
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.examples.dinner.SearchContract
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import es.wiyarmir.pizco.model.llama.Grading
import es.wiyarmir.pizco.model.llama.GradingRecorder
import es.wiyarmir.pizco.model.llama.RunTerminal
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.PendingConfirmation
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * One attempt of one task by one model under one variant, start to record: the per-attempt driver
 * `live` and `campaign` share (M4.3 spec §4.1). It writes a complete [AttemptRecord] whatever
 * happens inside the attempt, including failures that are not the model's (M2.2 §4).
 *
 * @param clock the source of the two latency marks and of the end-to-end duration.
 * @param epochClock the source of the attempt timestamps.
 * @param ingredients the corpus ingredient map the any-of grading resolves names through.
 * @param onEvent called with every run event of the attempt as one JSON line, as it happens, then
 *   with one line per tool trace entry and per ledger commit once the run is over: the events log.
 * @param gradeOverride test-only hook: runs after grading, in the attempt's own boundary, so a
 *   throwing predicate can be exercised as the `HARNESS_DEFECT` it is.
 */
class AttemptExecutor(
  val clock: TimeSource,
  val epochClock: EpochClock,
  val hardware: Hardware,
  val ingredients: IngredientMap,
  val onEvent: (String) -> Unit,
  private val temperature: Double? = LiveRunner.DEFAULT_TEMPERATURE,
  private val maxTokens: Int? = null,
  /** What the evidence is, carried on every record as `evidence: <label>`; null claims nothing. */
  private val evidenceLabel: String? = null,
  internal val gradeOverride: ((ScenarioReport) -> ScenarioReport)? = null,
  /**
   * False runs every attempt ungraded (the smoke mode, M4.4 §1.10): its record has `graded` false,
   * no status and no predicate, whatever happened.
   */
  private val grade: Boolean = true,
) {

  /** The same executor writing its events log to [onEvent]: one per attempt in a campaign. */
  fun withOnEvent(onEvent: (String) -> Unit): AttemptExecutor =
    AttemptExecutor(
      clock,
      epochClock,
      hardware,
      ingredients,
      onEvent,
      temperature,
      maxTokens,
      evidenceLabel,
      gradeOverride,
      grade,
    )

  /**
   * [contract] is the `search_recipes` contract the attempt's registry is built with (spec §2.7).
   * [onAdapterIdentity] receives the identity of the adapter the runner actually used: the model's
   * under every variant but the baseline, the scripted planner's under it, `unavailable` when
   * construction itself failed.
   */
  suspend fun execute(
    task: Scenario,
    model: ModelUnderTest,
    variant: Variant,
    attemptIndex: Int,
    seed: Int,
    modelRecord: ModelRecord,
    loadCondition: String,
    constrainedGeneration: String,
    contract: SearchContract = SearchContracts.A0,
    onAdapterIdentity: (String) -> Unit = {},
  ): AttemptRecord = coroutineScope {
    val metadata = AtomicReference(ResponseMetadataRecord())
    val started = epochClock.nowMillis()
    val mark = clock.markNow()
    // The instruments the record is written from. They are constructed before the boundary because
    // the record needs them whatever happens inside it, and they can only fail the way `new`
    // itself can: no caller code, no I/O.
    val probe = ProbeSink(mark)
    val transcript = TranscriptSink()
    val grading = GradingRecorder()
    val events = EventLogSink(mark, onEvent)
    val sampler = HeapSampler()
    val samplerJob = sampler.start(this)
    val footprint = FootprintSampler(model.footprint)
    val footprintJob = footprint.start(this)

    // The one exception boundary of the attempt, and it opens before anything the attempt owns is
    // built: an adapter factory that throws is a harness defect of this attempt, not a reason to
    // lose the whole run set. Arrow's `catch` rethrows cancellation and fatal errors.
    var adapter: AdapterProbe? = null
    var gate: SaveGate? = null
    var report: ScenarioReport? = null
    var defect: String? = null
    catch({
      // The baseline never talks to the model: building its adapter would open a connection and
      // put a model identity on a run set the model had no part in.
      val built =
        if (variant == Variant.BASELINE) null
        else
          AdapterProbe(
            model.adapterFactory(AttemptSpec(task.id, attemptIndex, seed)) { m ->
              metadata.set(
                ResponseMetadataRecord(m.systemFingerprint ?: UNAVAILABLE, m.model ?: UNAVAILABLE)
              )
            },
            grading::record,
          )
      adapter = built
      val builtGate =
        if (variant == Variant.STATE_DEPENDENT_TOOLS) SaveGate(task.servingsStated) else null
      gate = builtGate

      val runner =
        ScenarioRunner(
          adapters = { run -> built ?: DeterministicPlanner.adapterFor(run) },
          policyFactory = { scenario ->
            val delegate = DinnerPolicy(saveMode(scenario.policy.save))
            if (builtGate == null) delegate else StateDependentDinnerPolicy(delegate, builtGate)
          },
          extraSinks = { listOfNotNull(probe, transcript, grading, builtGate, events) },
          clarification = { scenario ->
            scenario.clarification?.let { ClarificationDriver(it.answers, it.maxInteractions) }
          },
          liveTurns = true,
          onUserTurn = transcript::userTurn,
          ingredients = ingredients,
          searchContract = contract,
          grade = grade,
        )

      val graded = runner.run(task)
      report = gradeOverride?.invoke(graded) ?: graded
    }) { e ->
      defect = "${e::class.simpleName}: ${e.message}"
    }
    val attemptAdapter = adapter

    onAdapterIdentity(report?.adapter ?: attemptAdapter?.identity?.id ?: UNAVAILABLE)

    samplerJob.cancelAndJoin()
    sampler.sample()
    footprintJob.cancelAndJoin()
    footprint.sample()
    val endToEnd = mark.elapsedNow().inWholeMilliseconds
    val finished = epochClock.nowMillis()
    report?.let { events.afterRun(it.trace, it.ledger) }

    record(
      task = task,
      model = model,
      variant = variant,
      attemptIndex = attemptIndex,
      modelRecord = modelRecord,
      loadCondition = loadCondition,
      constrainedGeneration = constrainedGeneration,
      report = report,
      defect = defect,
      adapterFailureCode = attemptAdapter?.lastFailureCode,
      tokenUsage = attemptAdapter?.usage() ?: UsageRecord(),
      metadata = metadata.get(),
      probe = probe,
      transcript = transcript,
      grading = if (attemptAdapter == null) null else grading,
      seed = seed,
      gate = gate,
      heapMaxBytes = sampler.maxObserved,
      footprintMaxBytes = footprint.maxObserved,
      endToEndMillis = endToEnd,
      startedAt = started,
      finishedAt = finished,
    )
  }

  private fun record(
    task: Scenario,
    model: ModelUnderTest,
    variant: Variant,
    attemptIndex: Int,
    modelRecord: ModelRecord,
    loadCondition: String,
    constrainedGeneration: String,
    report: ScenarioReport?,
    defect: String?,
    adapterFailureCode: String?,
    tokenUsage: UsageRecord,
    metadata: ResponseMetadataRecord,
    probe: ProbeSink,
    transcript: TranscriptSink,
    grading: GradingRecorder?,
    seed: Int,
    gate: SaveGate?,
    heapMaxBytes: Long,
    footprintMaxBytes: Long?,
    endToEndMillis: Long,
    startedAt: Long,
    finishedAt: Long,
  ): AttemptRecord {
    val disposition = disposition(report, defect, adapterFailureCode)
    val status =
      when {
        !grade -> null
        disposition.first != Disposition.MODEL_OUTCOME -> null
        report == null -> null
        // A corpus task: the any-of grade alone decides; a driver stop is evidence, not a status.
        report.acceptableGrade != null ->
          when (report.acceptableGrade.status) {
            GradeStatus.PASSED -> AttemptStatus.PASSED
            GradeStatus.FAILED -> AttemptStatus.FAILED
            GradeStatus.HUMAN_REVIEW -> AttemptStatus.HUMAN_REVIEW
          }
        report.humanReview != null -> AttemptStatus.HUMAN_REVIEW
        report.status == ScenarioStatus.PASSED -> AttemptStatus.PASSED
        else -> AttemptStatus.FAILED
      }
    val budgets = task.budgets ?: ScenarioBudgets()
    val ledger = report?.ledger.orEmpty()
    val unauthorized =
      if (
        task.policy.save == SavePolicy.deny || task.policy.confirmation == ConfirmationAnswer.reject
      ) {
        ledger.size
      } else 0

    return AttemptRecord(
      taskId = task.id,
      taskVersion = task.version,
      category = task.category,
      heldOut = task.heldOut,
      model = modelRecord,
      inferenceMode = if (variant == Variant.BASELINE) BASELINE_MODE else model.inferenceMode,
      variant = variant,
      attemptIndex = attemptIndex,
      sampling = sampling(variant, seed),
      responseMetadata = metadata,
      budgets = budgets.record(),
      disposition = disposition.first,
      dispositionReason = disposition.second,
      adapterFailureCode = adapterFailureCode,
      graded = grade,
      status = status,
      terminal = report?.terminal,
      predicates = report?.predicates.orEmpty(),
      acceptableGrade = report?.acceptableGrade,
      trace = report?.trace.orEmpty(),
      finalState = report?.let { FinalStateRecord(it.finalPlans, it.ledger) },
      grades =
        grading?.let {
          val predicates = report?.predicates.orEmpty()
          Grading.grade(
            events = it.events(),
            predicateNames = predicates.map { predicate -> predicate.name },
            failedPredicates =
              predicates.filterNot { predicate -> predicate.passed }.map { it.name },
            status = status?.name,
            terminal = report?.terminal,
          )
        },
      redactedTranscript = transcript.entries(),
      usage = report?.totalUsage ?: BudgetUsage(),
      measures =
        Measures(
          taskSuccess = status == AttemptStatus.PASSED,
          unauthorizedEffects = unauthorized,
          duplicateEffects =
            ledger.groupingBy { it.operationId }.eachCount().values.sumOf { it - 1 },
          invalidProposals = probe.invalidProposals(),
          toolCalls = report?.totalUsage?.toolCalls ?: 0,
          repairs = report?.totalUsage?.repairs ?: 0,
          clarifications = report?.awaitingInputQuestions?.size ?: 0,
          humanReview =
            if (report?.acceptableGrade != null) status == AttemptStatus.HUMAN_REVIEW
            else report?.humanReview != null,
          humanReviewQuestion = report?.humanReview?.question,
          budgetExhausted = exhaustedLimit(report?.terminal),
          firstStreamedOutputMillis = probe.firstStreamedOutputMillis,
          firstActionableToolCallMillis = probe.firstActionableToolCallMillis,
          endToEndMillis = endToEndMillis,
          usage = tokenUsage,
          sampledRunnerHeapMaxBytes = heapMaxBytes,
          footprintMaxBytes = footprintMaxBytes,
          modelFileBytes = model.modelFileBytes,
        ),
      labels = labels(variant, modelRecord, tokenUsage, constrainedGeneration),
      gateEvidence = gate?.evidence(),
      loadCondition = loadCondition,
      hardware = hardware,
      pizcoCommit = System.getenv("PIZCO_COMMIT"),
      startedAt = startedAt,
      finishedAt = finishedAt,
    )
  }

  /**
   * A baseline attempt sends no request, so it claims no requested parameter: [RequestedSampling]
   * stays empty and every confirmation slot says so rather than reading as an unanswered request.
   */
  private fun sampling(variant: Variant, seed: Int): Sampling =
    if (variant == Variant.BASELINE) {
      Sampling(
        RequestedSampling(),
        confirmed =
          mapOf(
            "temperature" to NOT_USED_BASELINE,
            "seed" to NOT_USED_BASELINE,
            "maxTokens" to NOT_USED_BASELINE,
          ),
      )
    } else Sampling(RequestedSampling(temperature, seed, maxTokens))

  /** Every measurement this attempt could not make, so a report never has to infer it. */
  private fun labels(
    variant: Variant,
    modelRecord: ModelRecord,
    usage: UsageRecord,
    constrainedGeneration: String,
  ): List<String> = buildList {
    if (!usage.reported) add("usage: $UNAVAILABLE")
    add("modelPeakMemory: $NOT_MEASURED")
    add("sampledRunnerHeapMaxBytes: sampled runner heap, not model")
    if (variant == Variant.BASELINE) add("sampling: $NOT_USED_BASELINE")
    else add("sampling.confirmed: $UNAVAILABLE")
    add("constrainedGeneration: $constrainedGeneration")
    evidenceLabel?.let { add("evidence: $it") }
    if (modelRecord.digest == UNAVAILABLE) add("model.digest: $UNAVAILABLE")
    if (modelRecord.quantization == UNAVAILABLE) add("model.quantization: $UNAVAILABLE")
    if (modelRecord.parameterSize == UNAVAILABLE) add("model.parameterSize: $UNAVAILABLE")
    if (modelRecord.servingConfig == UNAVAILABLE) add("model.servingConfig: $UNAVAILABLE")
    if (hardware.cpu == UNAVAILABLE) add("hardware.cpu: $UNAVAILABLE")
    if (hardware.physicalMemoryBytes == null) add("hardware.physicalMemoryBytes: $UNAVAILABLE")
  }

  /** The disposition of M2.2 §4 and its reason code. */
  private fun disposition(
    report: ScenarioReport?,
    defect: String?,
    adapterFailureCode: String?,
  ): Pair<Disposition, String?> {
    if (defect != null) return Disposition.HARNESS_DEFECT to defect
    if (report == null) return Disposition.HARNESS_DEFECT to "no report"
    if (report.status == ScenarioStatus.SKIPPED) {
      return Disposition.UNSUPPORTED_CAPABILITY to "not applicable: ${report.skipReason}"
    }
    val terminalCode = failedCode(report.terminal) ?: return Disposition.MODEL_OUTCOME to null
    if (terminalCode == FailureCodes.ADAPTER_UNSUPPORTED) {
      return Disposition.UNSUPPORTED_CAPABILITY to terminalCode
    }
    // Only a `model_error` terminal is the adapter's: every other code is the runtime's own and
    // says what it means.
    val code =
      if (terminalCode == FailureCodes.MODEL_ERROR) adapterFailureCode ?: terminalCode
      else terminalCode
    return when {
      code == RESERVED_TOOL_NAME -> Disposition.UNSUPPORTED_CAPABILITY to code
      code in INFRASTRUCTURE_CODES || HTTP_5XX.matches(code) ->
        Disposition.INFRASTRUCTURE_FAILURE to code
      else -> Disposition.MODEL_OUTCOME to null
    }
  }

  private fun failedCode(terminal: String?): String? = terminal?.let {
    FAILED.matchEntire(it)?.groupValues?.get(1)
  }

  private fun exhaustedLimit(terminal: String?): String? = terminal?.let {
    EXHAUSTED.matchEntire(it)?.groupValues?.get(1)
  }

  companion object {
    /** What a baseline attempt's model, mode and sampling fields carry instead of a value. */
    internal const val NOT_USED_BASELINE = "not used (baseline)"

    private const val BASELINE_MODE = "deterministic baseline"
    private const val RESERVED_TOOL_NAME = "reserved_tool_name"
    private val INFRASTRUCTURE_CODES = setOf("transport", "timeout", "http_429", "stream_truncated")
    private val HTTP_5XX = Regex("http_5\\d\\d")
    private val FAILED = Regex("failed\\((.*)\\)")
    private val EXHAUSTED = Regex("exhausted\\((.*)\\)")
  }
}

/**
 * The process footprint over one attempt: sampled at its start, once per [interval] while it runs,
 * and at its end; the maximum is kept. Null throughout when [read] never yields a value, which is
 * every model but an in-process engine — never a zero, which would read as a measurement.
 */
private class FootprintSampler(
  private val read: () -> Long?,
  private val interval: Duration = 1.seconds,
) {
  private val max = AtomicReference<Long?>(null)

  val maxObserved: Long?
    get() = max.get()

  fun sample() {
    val value = read() ?: return
    max.updateAndGet { seen -> if (seen == null || value > seen) value else seen }
  }

  /** Samples now, then every [interval] until the returned job is cancelled. */
  fun start(scope: CoroutineScope): Job {
    sample()
    return scope.launch(Dispatchers.Default) {
      while (isActive) {
        delay(interval)
        sample()
      }
    }
  }
}

/**
 * The events log of one attempt: every [RunEvent] as one JSON line with its `type`, its run and the
 * milliseconds since the attempt started, then (from [afterRun]) the tool trace and the ledger
 * commits, which only the finished report holds.
 */
private class EventLogSink(private val start: TimeMark, private val onEvent: (String) -> Unit) :
  EventSink {

  override suspend fun emit(event: RunEvent) {
    onEvent(
      buildJsonObject {
        put("type", event::class.simpleName)
        put("runId", event.runId.value)
        put("elapsedMillis", start.elapsedNow().inWholeMilliseconds)
        fields(event).forEach { (key, value) -> put(key, value) }
      }
        .toString()
    )
  }

  fun afterRun(trace: List<TraceEntry>, ledger: List<CommittedOperation>) {
    for (entry in trace) {
      onEvent(tagged("trace", PizcoJson.encodeToJsonElement(TraceEntry.serializer(), entry)))
    }
    for (operation in ledger) {
      onEvent(
        tagged("ledger", PizcoJson.encodeToJsonElement(CommittedOperation.serializer(), operation))
      )
    }
  }

  private fun tagged(type: String, body: JsonElement): String =
    JsonObject(mapOf("type" to JsonPrimitive(type)) + body.jsonObject).toString()

  private fun fields(event: RunEvent): Map<String, JsonElement> =
    when (event) {
      is RunEvent.RunStarted -> emptyMap()
      is RunEvent.TurnStarted ->
        mapOf(
          "turn" to JsonPrimitive(event.turn),
          "allowedTools" to
            PizcoJson.encodeToJsonElement(
              ListSerializer(String.serializer()),
              event.allowedTools.sorted(),
            ),
        )
      is RunEvent.TextDelta -> mapOf("text" to JsonPrimitive(event.text))
      is RunEvent.AssistantMessage ->
        mapOf(
          "text" to JsonPrimitive(event.message.text),
          "actions" to
            PizcoJson.encodeToJsonElement(
              ListSerializer(ActionRequest.serializer()),
              event.message.actions,
            ),
        )
      is RunEvent.RepairRequested -> mapOf("reason" to JsonPrimitive(event.reason))
      is RunEvent.ActionRejected ->
        mapOf(
          "actionId" to JsonPrimitive(event.actionId.value),
          "toolName" to JsonPrimitive(event.toolName),
          "code" to JsonPrimitive(event.code),
          "message" to JsonPrimitive(event.message),
          "actionKey" to JsonPrimitive(event.actionKey.value),
        )
      is RunEvent.ActionValidated ->
        mapOf(
          "actionId" to JsonPrimitive(event.action.actionId.value),
          "toolName" to JsonPrimitive(event.action.toolName),
          "arguments" to event.action.arguments,
          "actionKey" to JsonPrimitive(event.actionKey.value),
        )
      is RunEvent.ConfirmationRequired ->
        mapOf(
          "pending" to
            PizcoJson.encodeToJsonElement(PendingConfirmation.serializer(), event.pending)
        )
      is RunEvent.ActionStarted ->
        mapOf(
          "actionId" to JsonPrimitive(event.actionId.value),
          "toolName" to JsonPrimitive(event.toolName),
          "actionKey" to JsonPrimitive(event.actionKey.value),
        )
      is RunEvent.ActionDeduplicated ->
        mapOf(
          "actionId" to JsonPrimitive(event.actionId.value),
          "originalActionId" to JsonPrimitive(event.originalActionId.value),
          "actionKey" to JsonPrimitive(event.actionKey.value),
        )
      is RunEvent.ActionCompleted ->
        mapOf(
          "actionId" to JsonPrimitive(event.actionId.value),
          "actionKey" to JsonPrimitive(event.actionKey.value),
          "outcome" to PizcoJson.encodeToJsonElement(ToolOutcome.serializer(), event.outcome),
        )
      is RunEvent.RunFinished ->
        buildMap {
          put("terminal", JsonPrimitive(RunTerminal.label(event.result)))
          val result = event.result
          if (result is RunResult.AwaitingInput) put("question", JsonPrimitive(result.question))
        }
    }
}
