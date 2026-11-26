package es.wiyarmir.pizco.evaluation.live

import es.wiyarmir.pizco.Pizco
import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.ToolOutcome
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.evaluation.Scenario
import es.wiyarmir.pizco.evaluation.ScenarioBudgets
import es.wiyarmir.pizco.evaluation.ScenarioReport
import es.wiyarmir.pizco.evaluation.campaign.AttemptExecutor
import es.wiyarmir.pizco.evaluation.corpus.IngredientMap
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.ResponseMetadataSink
import es.wiyarmir.pizco.runtime.EventSink
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.TimeMark
import kotlin.time.TimeSource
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
  /**
   * The process's physical footprint in bytes, sampled once per second during an attempt; null when
   * this model has no way to read it. Only an in-process engine does.
   */
  val footprint: () -> Long? = { null },
  /** The size of the weights file, when the model is one. */
  val modelFileBytes: Long? = null,
  /**
   * The exact prompt the model is sent for a request in the given grammar mode (true: constrained),
   * through its own template; null when this model cannot render one. Only an in-process engine
   * can.
   */
  val promptRenderer: ((ModelRequest, Boolean) -> String)? = null,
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
    // `live` passes no ingredient map; corpus tasks run through `campaign`, which loads one.
    val executor =
      AttemptExecutor(
        clock = clock,
        epochClock = epochClock,
        hardware = hardware,
        ingredients = IngredientMap(emptyMap(), emptyMap()),
        onEvent = {},
        temperature = temperature,
        maxTokens = maxTokens,
        evidenceLabel = evidenceLabel,
        gradeOverride = gradeOverride,
      )

    for (task in tasks) {
      for (attemptIndex in 0 until repeats) {
        val loadCondition = if (everWarm) "warm" else "cold"
        val attempt =
          executor.execute(
            task = task,
            model = model,
            variant = variant,
            attemptIndex = attemptIndex,
            seed = model.seedPolicy(seedBase, task.id, attemptIndex),
            modelRecord = modelRecord,
            loadCondition = loadCondition,
            constrainedGeneration = constrainedGeneration,
          ) { identity ->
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
      budgets = budgets.record(),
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

    private const val NOT_USED_BASELINE = AttemptExecutor.NOT_USED_BASELINE

    /** No model served this run set, and every field says so rather than reading as unknown. */
    private val BASELINE_MODEL =
      ModelRecord(
        name = NOT_USED_BASELINE,
        digest = NOT_USED_BASELINE,
        quantization = NOT_USED_BASELINE,
        parameterSize = NOT_USED_BASELINE,
        servingConfig = NOT_USED_BASELINE,
      )
  }
}
