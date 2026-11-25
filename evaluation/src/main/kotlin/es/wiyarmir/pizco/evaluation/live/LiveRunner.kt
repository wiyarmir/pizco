package es.wiyarmir.pizco.evaluation.live

import arrow.core.raise.catch
import es.wiyarmir.pizco.Pizco
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.ConfirmationAnswer
import es.wiyarmir.pizco.evaluation.SavePolicy
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.ScenarioReport
import es.wiyarmir.pizco.evaluation.ScenarioRunner
import es.wiyarmir.pizco.evaluation.ScenarioStatus
import es.wiyarmir.pizco.evaluation.corpus.GradeStatus
import es.wiyarmir.pizco.evaluation.saveMode
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.ResponseMetadataSink
import es.wiyarmir.pizco.model.llama.Grading
import es.wiyarmir.pizco.model.llama.GradingRecorder
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.FailureCodes
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.builtins.ListSerializer

/** Which attempt an adapter is being built for, and the seed that attempt was assigned. */
data class AttemptSpec(val taskId: String, val attemptIndex: Int, val seed: Int)

/**
 * The model a run set is about: how to build an adapter for one attempt, how to ask the server what
 * it is serving, and how to warm it up.
 *
 * The adapter is built **per attempt** (fresh conversation state, fresh sampling seed) over a
 * caller-owned client. [infoProbe] and [warmUp] run once per run set, in that order: see
 * [LiveRunner.run].
 *
 * [seedPolicy] is the model's own, because the two harnesses need different schedules and the
 * record must say which one it used: a served model takes `seedBase + repeat`, as every committed
 * run set did, while a llama run set takes `seedBase + stableHash(taskId) + repeat` so both modes
 * of one task share a seed (R-168). The runner computes it once per attempt, hands it to the
 * factory and records it.
 */
class ModelUnderTest(
  val name: String,
  val adapterFactory: (attempt: AttemptSpec, metadataSink: ResponseMetadataSink) -> ModelAdapter,
  val seedPolicy: (seedBase: Int, taskId: String, attemptIndex: Int) -> Int =
    { base, _, attemptIndex ->
      base + attemptIndex
    },
  val inferenceMode: String = "locally served over HTTP",
  val infoProbe: suspend () -> ModelProbe = { ModelProbe(ModelRecord(name = name)) },
  /** One unrecorded request before the first attempt; its latency, or null when none was made. */
  val warmUp: suspend () -> Long? = { null },
)

/**
 * Timestamps the two latency marks of M2.2 §4 and counts rejected proposals by code.
 *
 * No ordering is assumed between the marks: a model that calls a tool without streaming a word has
 * only the second, one that answers in prose has only the first.
 */
class ProbeSink(private val start: TimeMark) : EventSink {

  @Volatile
  var firstStreamedOutputMillis: Long? = null
    private set

  @Volatile
  var firstActionableToolCallMillis: Long? = null
    private set

  private val rejections = ConcurrentHashMap<String, Int>()

  fun invalidProposals(): Map<String, Int> = rejections.toMap()

  override suspend fun emit(event: RunEvent) {
    when (event) {
      is RunEvent.TextDelta ->
        if (firstStreamedOutputMillis == null) firstStreamedOutputMillis = elapsed()
      is RunEvent.ActionValidated ->
        if (firstActionableToolCallMillis == null) firstActionableToolCallMillis = elapsed()
      is RunEvent.ActionRejected -> rejections.merge(event.code, 1, Int::plus)
      else -> Unit
    }
  }

  private fun elapsed(): Long = start.elapsedNow().inWholeMilliseconds
}

/**
 * The model-visible text of an attempt: what the model said, what it was asked, and what the tools
 * answered, with every tool output truncated to [TRANSCRIPT_OUTPUT_LIMIT] characters. The task's
 * own user turns are in the task file and are not repeated here.
 */
class TranscriptSink : EventSink {
  private val entries = CopyOnWriteArrayList<TranscriptEntry>()

  fun entries(): List<TranscriptEntry> = entries.toList()

  /** Called by the runner immediately before it sends [text]. */
  fun userTurn(text: String, clarificationKey: String?) {
    val role = if (clarificationKey == null) "user" else "user[clarification:$clarificationKey]"
    entries += TranscriptEntry(role, truncateToBytes(text))
  }

  override suspend fun emit(event: RunEvent) {
    when (event) {
      is RunEvent.AssistantMessage ->
        if (event.message.text.isNotBlank())
          entries += TranscriptEntry("assistant", event.message.text)
      is RunEvent.ActionCompleted ->
        entries +=
          TranscriptEntry(
            "tool",
            when (val outcome = event.outcome) {
              is ToolOutcome.Success -> truncateToBytes(outcome.output.toString())
              is ToolOutcome.Failure -> truncateToBytes("${outcome.code}: ${outcome.message}")
            },
          )
      is RunEvent.RunFinished -> {
        val result = event.result
        if (result is RunResult.AwaitingInput)
          entries += TranscriptEntry("question", result.question)
      }
      else -> Unit
    }
  }
}

/**
 * Reads from the adapter's own event stream the two things the runtime does not carry to the
 * runner: the failure code and the token usage.
 *
 * `TurnEngine` maps every adapter failure to `RunFailure(model_error, <message>)`, so `transport`
 * and a model's own refusal are indistinguishable from the terminal result alone, while the
 * disposition rules of M2.2 §4 are stated in adapter codes. Usage arrives on `ModelEvent.Complete`
 * (the HTTP adapter asks for `stream_options.include_usage`) and is totalled over the attempt's
 * completed responses.
 */
class AdapterProbe(
  private val delegate: ModelAdapter,
  /** Every event of this adapter, in order, for the grader of design §6.2. */
  private val observer: (ModelEvent) -> Unit = {},
) : ModelAdapter by delegate {

  @Volatile
  var lastFailureCode: String? = null
    private set

  private val inputTokens = AtomicInteger(0)
  private val outputTokens = AtomicInteger(0)
  private val inputReported = AtomicInteger(0)
  private val outputReported = AtomicInteger(0)
  private val responsesWithUsage = AtomicInteger(0)

  /** Null fields mean "no response reported this", never zero. */
  fun usage(): UsageRecord =
    UsageRecord(
      inputTokens = inputTokens.get().takeIf { inputReported.get() > 0 },
      outputTokens = outputTokens.get().takeIf { outputReported.get() > 0 },
      responses = responsesWithUsage.get(),
    )

  override fun generate(request: ModelRequest): Flow<ModelEvent> =
    delegate.generate(request).onEach { event ->
      observer(event)
      when (event) {
        is ModelEvent.Failed -> lastFailureCode = event.failure.code
        is ModelEvent.Complete -> {
          val usage = event.response.usage
          if (usage == null || (usage.inputTokens == null && usage.outputTokens == null)) {
            return@onEach
          }
          responsesWithUsage.incrementAndGet()
          usage.inputTokens?.let {
            inputTokens.addAndGet(it)
            inputReported.incrementAndGet()
          }
          usage.outputTokens?.let {
            outputTokens.addAndGet(it)
            outputReported.incrementAndGet()
          }
        }
        else -> Unit
      }
    }
}

/**
 * Runs one model under one variant over a task list, strictly one attempt at a time, and writes a
 * complete [AttemptRecord] for every attempt — including the ones that failed for reasons that are
 * not the model's (M2.2 §4). Nothing here is concurrent: the model under test is a single local
 * server and two attempts in flight would make every latency and memory measure meaningless.
 *
 * @param clock the source of the two latency marks and of the end-to-end duration.
 * @param epochClock the source of the attempt timestamps, which are also the evidence that attempts
 *   did not overlap.
 * @param gradeOverride test-only hook: runs after grading, in the attempt's own boundary, so a
 *   throwing predicate can be exercised as the `HARNESS_DEFECT` it is.
 */
class LiveRunner(
  private val tasks: List<Scenario>,
  private val model: ModelUnderTest,
  private val variant: Variant,
  private val repeats: Int = 3,
  private val seedBase: Int = 1,
  private val temperature: Double? = DEFAULT_TEMPERATURE,
  private val maxTokens: Int? = null,
  private val clock: TimeSource = TimeSource.Monotonic,
  private val epochClock: EpochClock = EpochClock { System.currentTimeMillis() },
  private val hardwareProbe: suspend () -> Hardware = { HardwareProbe.current() },
  /** What the run set records under `constrainedGeneration`: the mode, or that there was none. */
  private val constrainedGeneration: String = GENERATION_UNCONSTRAINED_BY_A_GRAMMAR,
  /**
   * What this run set's evidence is, and what it is not — design §6.1 requires the desktop llama
   * corpus to say so on every record. Null when the harness makes no such claim, which is what an
   * HTTP run set does: `ReportWriter` prints only the labels the attempts carry.
   */
  private val evidenceLabel: String? = null,
  internal val gradeOverride: ((ScenarioReport) -> ScenarioReport)? = null,
  private val sink: (AttemptRecord) -> Unit = {},
) {

  /**
   * The run set, attempt by attempt.
   *
   * The warm-up happens **before** the identity probe for every served variant: `/api/ps` lists
   * what the server currently has loaded, so probing a model that has just been unloaded records a
   * serving configuration of `unavailable` for a run set that then goes on to load and use it.
   */
  suspend fun run(): RunSet {
    // Fail fast: a run set whose tasks disagree about budgets has no single manifest to compare
    // against, and discovering that after every attempt has been paid for helps nobody.
    val budgets = singleBudget()
    val hardware = hardwareProbe()
    // The baseline never reaches a model server, so probing one would attach a model identity and
    // a warm-up latency to a run set the model had no part in.
    val warmUpMillis = if (variant == Variant.BASELINE) null else model.warmUp()
    val probed = if (variant == Variant.BASELINE) ModelProbe(BASELINE_MODEL) else model.infoProbe()
    val modelRecord = probed.record
    val attempts = mutableListOf<AttemptRecord>()
    var adapterIdentity = UNAVAILABLE
    var everWarm = warmUpMillis != null

    for (task in tasks) {
      for (attemptIndex in 0 until repeats) {
        val loadCondition = if (everWarm) "warm" else "cold"
        val attempt =
          attempt(task, attemptIndex, modelRecord, hardware, loadCondition) { identity ->
            // First identity wins: a later attempt that never reached the adapter reports
            // `unavailable`, and that must not erase the identity the run set actually used.
            if (adapterIdentity == UNAVAILABLE) adapterIdentity = identity
          }
        everWarm = true
        attempts += attempt
        sink(attempt)
      }
    }

    return RunSet(
      manifest = manifest(budgets, modelRecord, hardware, adapterIdentity),
      attempts = attempts,
      warmUpMillis = warmUpMillis,
      servingObservation = probed.observation,
      constrainedGeneration = constrainedGeneration,
    )
  }

  private suspend fun attempt(
    task: Scenario,
    attemptIndex: Int,
    modelRecord: ModelRecord,
    hardware: Hardware,
    loadCondition: String,
    onAdapterIdentity: (String) -> Unit,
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
    val seed = model.seedPolicy(seedBase, task.id, attemptIndex)
    val sampler = HeapSampler()
    val samplerJob = sampler.start(this)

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
          extraSinks = { listOfNotNull(probe, transcript, grading, builtGate) },
          clarification = { scenario ->
            scenario.clarification?.let { ClarificationDriver(it.answers, it.maxInteractions) }
          },
          liveTurns = true,
          onUserTurn = transcript::userTurn,
        )

      val graded = runner.run(task)
      report = gradeOverride?.invoke(graded) ?: graded
    }) { e ->
      defect = "${e::class.simpleName}: ${e.message}"
    }
    val attemptAdapter = adapter

    // The identity of the adapter the runner actually used: the model's under every other variant,
    // the scripted planner's under BASELINE, `unavailable` when construction itself failed.
    onAdapterIdentity(report?.adapter ?: attemptAdapter?.identity?.id ?: UNAVAILABLE)

    samplerJob.cancelAndJoin()
    sampler.sample()
    val endToEnd = mark.elapsedNow().inWholeMilliseconds
    val finished = epochClock.nowMillis()

    record(
      task = task,
      attemptIndex = attemptIndex,
      modelRecord = modelRecord,
      hardware = hardware,
      loadCondition = loadCondition,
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
      endToEndMillis = endToEnd,
      startedAt = started,
      finishedAt = finished,
    )
  }

  private fun record(
    task: Scenario,
    attemptIndex: Int,
    modelRecord: ModelRecord,
    hardware: Hardware,
    loadCondition: String,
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
    endToEndMillis: Long,
    startedAt: Long,
    finishedAt: Long,
  ): AttemptRecord {
    val disposition = disposition(report, defect, adapterFailureCode)
    val status =
      when {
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
      budgets = BudgetRecord(budgets.maxTurns, budgets.maxToolCalls, budgets.wallDeadlineMillis),
      disposition = disposition.first,
      dispositionReason = disposition.second,
      status = status,
      terminal = report?.terminal,
      predicates = report?.predicates.orEmpty(),
      trace = report?.trace.orEmpty(),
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
      usage = report?.totalUsage ?: es.wiyarmir.pizco.budget.BudgetUsage(),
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
        ),
      labels = labels(variant, modelRecord, hardware, tokenUsage),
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
    hardware: Hardware,
    usage: UsageRecord,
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

  /** The one budget set of the run set, or a fail-fast refusal when the tasks disagree. */
  private fun singleBudget(): ScenarioBudgets {
    val declared = tasks.map { it.budgets ?: ScenarioBudgets() }.distinct()
    require(declared.size <= 1) {
      "a run set's manifest carries one budget set, but the tasks declare $declared"
    }
    return declared.firstOrNull() ?: ScenarioBudgets()
  }

  private fun manifest(
    budgets: ScenarioBudgets,
    modelRecord: ModelRecord,
    hardware: Hardware,
    adapterIdentity: String,
  ): Manifest {
    return Manifest(
      catalogueId = tasks.map { it.catalogue }.distinct().sorted().joinToString(","),
      taskDirHash = sha256(PizcoJson.encodeToString(ListSerializer(Scenario.serializer()), tasks)),
      instructionsHash = sha256(DinnerInstructions.SYSTEM),
      budgets = BudgetRecord(budgets.maxTurns, budgets.maxToolCalls, budgets.wallDeadlineMillis),
      repeats = repeats,
      samplingSchedule = SamplingSchedule(temperature, seedBase),
      classifierVersion = ClarificationDriver(emptyMap(), 1).version,
      pizcoCommit = System.getenv("PIZCO_COMMIT"),
      // `pizco-model-http` publishes no version constant of its own; the modules are versioned
      // together, so the core version is the adapter module's version.
      adapterModuleVersion = Pizco.VERSION,
      adapterIdentity = adapterIdentity,
      variant = variant,
      model = modelRecord,
      hardware = hardware,
      loadConditionPolicy =
        "cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it",
    )
  }

  private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") {
      "%02x".format(it)
    }

  companion object {
    /**
     * The one temperature of the live harness: the manifest records it and the adapter is
     * configured with it, from here, so the two can never drift apart.
     */
    const val DEFAULT_TEMPERATURE: Double = 0.0

    /** What a run set that constrains nothing records, and what every M2.2 run set recorded. */
    const val GENERATION_UNCONSTRAINED_BY_A_GRAMMAR: String = "deferred in this implementation"

    private const val BASELINE_MODE = "deterministic baseline"
    private const val NOT_USED_BASELINE = "not used (baseline)"

    /** No model served this run set, and every field says so rather than reading as unknown. */
    private val BASELINE_MODEL =
      ModelRecord(
        name = NOT_USED_BASELINE,
        digest = NOT_USED_BASELINE,
        quantization = NOT_USED_BASELINE,
        parameterSize = NOT_USED_BASELINE,
        servingConfig = NOT_USED_BASELINE,
      )
    private const val RESERVED_TOOL_NAME = "reserved_tool_name"
    private val INFRASTRUCTURE_CODES = setOf("transport", "timeout", "http_429", "stream_truncated")
    private val HTTP_5XX = Regex("http_5\\d\\d")
    private val FAILED = Regex("failed\\((.*)\\)")
    private val EXHAUSTED = Regex("exhausted\\((.*)\\)")
  }
}
