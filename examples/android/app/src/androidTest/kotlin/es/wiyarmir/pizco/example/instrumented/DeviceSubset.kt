package es.wiyarmir.pizco.example.instrumented

import android.content.Context
import android.os.Build
import android.os.PowerManager
import es.wiyarmir.pizco.example.config.AdapterConfig
import es.wiyarmir.pizco.example.config.AdapterFactory
import es.wiyarmir.pizco.example.device.AttemptMode
import es.wiyarmir.pizco.example.device.AttemptOutcome
import es.wiyarmir.pizco.example.device.BuildConfiguration
import es.wiyarmir.pizco.example.device.CancellationContract
import es.wiyarmir.pizco.example.device.CancellationGate
import es.wiyarmir.pizco.example.device.CancellationTrigger
import es.wiyarmir.pizco.example.device.CloseCycle
import es.wiyarmir.pizco.example.device.ConfirmationAnswer
import es.wiyarmir.pizco.example.device.DeviceAttempt
import es.wiyarmir.pizco.example.device.DeviceIdentity
import es.wiyarmir.pizco.example.device.DeviceRunBudgets
import es.wiyarmir.pizco.example.device.DeviceScenario
import es.wiyarmir.pizco.example.device.ExpectedOutcome
import es.wiyarmir.pizco.example.device.JsonSchemaCheck
import es.wiyarmir.pizco.example.device.Measure
import es.wiyarmir.pizco.example.device.PredicateVerdict
import es.wiyarmir.pizco.example.device.StorePredicates
import es.wiyarmir.pizco.example.domain.Item
import es.wiyarmir.pizco.example.session.OperationStart
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.ModelCapabilities
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelIdentity
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.llama.GradeEvent
import es.wiyarmir.pizco.model.llama.Grading
import es.wiyarmir.pizco.model.llama.GradingRecorder
import es.wiyarmir.pizco.model.llama.LlamaDiagnostics
import es.wiyarmir.pizco.model.llama.RunTerminal
import es.wiyarmir.pizco.runtime.ConfirmationDecision
import es.wiyarmir.pizco.runtime.RunEvent
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.session.PendingConfirmation
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/**
 * The device subset's attempt machinery (design §6.3), apart from the engine it runs over.
 *
 * `EmbeddedLiveTest` binds it to a real `LlamaEngine` on a phone; `DeviceSubsetDiagnosticTest`
 * binds it to the app's scripted adapter on the managed emulator, so the honesty of the records
 * this produces — every attempt written, a model-quality miss graded and reported rather than
 * thrown — is itself under test on every build (R-204).
 *
 * ## What fails what
 *
 * A **harness** failure is the suite's own: a refused admission, an engine failure, a run that
 * never finished, a record that violates the schema, a cancellation contract that did not hold.
 * Those fail the suite. A **model-quality** miss — an expected outcome the model did not reach, a
 * store predicate it did not satisfy — is recorded as [AttemptOutcome.FAILED] with the predicate
 * named and reported in the summary, and never fails the suite: an unstated 100% model-quality
 * threshold is not what this evidence is for.
 */
internal class DeviceSubset(
  private val context: Context,
  private val attemptsDir: File,
  private val schema: JsonObject,
  private val binding: EngineBinding,
  private val scenarios: List<DeviceScenario>,
  private val modes: List<AttemptMode>,
  private val repeats: Int = REPEATS,
) {

  /**
   * What one attempt's adapter chain offers beyond the `ModelAdapter` contract: the engine's own
   * per-generation facts (R-174), which the contract carries nothing about.
   */
  internal interface EngineBinding {
    val backend: String

    /** The app's own `AdapterConfig` for this mode; the owner builds the adapter from it. */
    fun configFor(mode: AttemptMode): AdapterConfig

    /** Builds one attempt's adapter. */
    fun factory(mode: AttemptMode): AdapterFactory

    /**
     * The decoder's own rejection reasons for this attempt, oldest first, or empty where the
     * binding decodes nothing. Grading joins them by order onto the responses core repaired away
     * for a decode-level reason (R-207).
     */
    fun decodeReasons(): List<String> = emptyList()

    /** Starts whatever this binding samples over the attempt. */
    fun startAttempt(scope: CoroutineScope)

    /** This generation's figures, frozen now — before any further generation replaces them. */
    fun snapshot(): GenerationSnapshot

    /**
     * Awaits the [ordinal]-th generation's **first sampled native token**, which is design §6.3's
     * declared cancellation trigger. False when it never arrived within [timeoutMillis].
     */
    suspend fun awaitFirstToken(ordinal: Int, timeoutMillis: Long): Boolean

    /**
     * Whether the engine recorded the generation it just ran as having stopped **cancelled**, or
     * null when it recorded no generation at all.
     */
    fun lastGenerationCancelled(): Boolean?

    /**
     * How many generations this attempt's engine has run so far, or a negative number where the
     * binding runs no engine and therefore counts nothing. The cancellation contract's reusability
     * element compares it across the probe: a count that rose, over a generation that decoded
     * tokens, is the engine answering again — which is what the contract asks, and is independent
     * of what the model said and of the budget the run was under (R-216, R-225).
     */
    fun generationCount(): Int = -1

    /**
     * What the engine recorded for the generation it ran last: why it stopped and how much it
     * decoded. Null where the binding recorded no generation at all.
     *
     * This is what the reusability element is graded on. The engine's `cancelled` flag is not: core
     * enforces the wall deadline by cancelling the collector, which raises the shim's cancel flag,
     * so *every* budget exhaustion left the last generation looking cancelled and four healthy
     * probes of the Pixel run3 were recorded as a broken engine (R-225).
     */
    fun lastGenerationSummary(): ProbeGeneration? = null

    /** Runs after the owner was cleared: waits for the engine to be released, stops samplers. */
    suspend fun finishAttempt(): List<String>

    fun measures(generation: GenerationSnapshot, freshProcess: Boolean): List<Measure>

    /** Design §6.4's three load-close cycles, or null where this binding loads nothing. */
    suspend fun loadCloseCycles(): List<CloseCycle>?
  }

  /**
   * The engine's own account of one generation, in the two terms the reusability element needs: why
   * the loop left, and how much it decoded (R-225).
   */
  internal data class ProbeGeneration(val stop: String, val tokens: Int)

  /**
   * What one generation did, frozen at the moment it ended: the two timings the app can see, and
   * the engine's own statistics for the terms it cannot (R-174).
   */
  internal data class GenerationSnapshot(
    val firstVisibleOutputMillis: Double? = null,
    val endToEndMillis: Double? = null,
    val stats: LlamaDiagnostics.GenerationStats? = null,
  )

  /** What the whole matrix produced. [harnessFailures] is what may fail the suite, and only it. */
  internal data class Report(
    val records: List<DeviceAttempt>,
    val harnessFailures: List<String>,
  ) {
    val counts: Map<AttemptOutcome, Int>
      get() =
        AttemptOutcome.entries.associateWith { outcome -> records.count { it.outcome == outcome } }

    /** One line, always printed, whatever the verdict. */
    fun summary(attemptsDir: File): String =
      "embedded subset: ${records.size} records under $attemptsDir; " +
        AttemptOutcome.entries.joinToString(", ") { "${it.name.lowercase()} ${counts[it] ?: 0}" } +
        "; harness failures ${harnessFailures.size}"
  }

  /**
   * Runs the whole matrix. Never throws for a model-quality miss, and writes every attempt's record
   * before it grades anything.
   */
  suspend fun run(): Report {
    val records = mutableListOf<DeviceAttempt>()
    val harnessFailures = mutableListOf<String>()
    val warmedUp = mutableSetOf<AttemptMode>()
    var attempts = 0
    for (repeat in 1..repeats) {
      // Alternating mode order per repeat (design §6.1, §6.3): the order is part of the design, so
      // it is derived from the repeat index rather than left to the list's declaration order.
      val order = if (repeat % 2 == 1) modes else modes.reversed()
      for (mode in order) {
        val warmUp = warmedUp.add(mode)
        for (scenario in scenarios) {
          // Only the very first attempt of the whole run loads the model into a process that had
          // not loaded it; warmUp stays what design §6.4 defines it as, the first attempt of its
          // mode, which is a different fact and is reported separately.
          val record = runAttempt(scenario, mode, repeat, warmUp, freshProcess = attempts++ == 0)
          records += record
          // The record is on disk before anything is graded against it: a run that fell over after
          // this point still leaves behind what it had actually observed (R-204).
          harnessFailures += write(record)
          harnessFailures += record.harnessFailures.map { "${label(record)}: $it" }
        }
      }
    }
    harnessFailures += CancellationGate.failures(records, modes)
    return Report(records, harnessFailures)
  }

  private fun label(record: DeviceAttempt): String =
    "${record.scenario}/${record.mode.wireName}/${record.repeat}"

  // The gate itself is `CancellationGate` (R-205), a pure function over the records this suite
  // has already written: it is unit-tested over synthetic record matrices in the app's JVM suite,
  // where no phone, model or emulator is involved.

  // -- One attempt -------------------------------------------------------------------------------

  private suspend fun runAttempt(
    scenario: DeviceScenario,
    mode: AttemptMode,
    repeat: Int,
    warmUp: Boolean,
    freshProcess: Boolean,
  ): DeviceAttempt {
    val namespace =
      File(context.cacheDir, "embedded/${scenario.id}-${mode.wireName}-$repeat").apply {
        deleteRecursively()
        mkdirs()
      }
    val failures = Failures()
    val recorder = GradingRecorder()

    return coroutineScopeOf { scope ->
      binding.startAttempt(scope)
      val owner =
        SessionOwner(
          SessionOwner.Deps(
            storeDir = namespace,
            adapterConfig = binding.configFor(mode),
            adapterFactory = binding.factory(mode),
            sessionId = "device-${scenario.id}",
            // The device's own deadline, not core's hosted-model default (R-214).
            budgets = DeviceRunBudgets.budgets(),
            // Response boundaries come from core's own event order (R-207), and core calls a sink
            // inline on the run's coroutine, so this recorder sees every event of the run in the
            // order core produced it. Reading the owner's bounded event snapshot afterwards could
            // not: it drops events once the window is full.
            extraSink = recorder,
          )
        )
      try {
        val cancellation =
          if (scenario.cancellation != null) runCancellation(owner, scenario, failures, recorder)
          else null
        if (scenario.cancellation == null) runPrompt(owner, scenario, failures)
        // The cancellation path snapshots its own generation *before* the reusability probe, which
        // is a second generation over the same adapter and would otherwise overwrite every timing
        // and every graded response on the record. The probe's own figures are deliberately not
        // recorded: what it proves is the boolean in the cancellation contract, not a latency.
        val generation = cancellation?.snapshot ?: binding.snapshot()
        val events = cancellation?.events ?: recorder.events()
        val decodeReasons = cancellation?.decodeReasons ?: binding.decodeReasons()

        val predicates = gradeStore(owner, scenario.store, failures)
        // The one terminal vocabulary every harness writes (R-220): the desktop evaluation
        // runner's lower-case label, with the budget limit or failure code in parentheses. The
        // Kotlin class's simple name was this platform's own spelling of the same fact, and it
        // dropped both details.
        val terminal =
          RunTerminal.label(
            owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()?.result
          )
        val thermal = thermalState()
        owner.onCleared()
        failures.harness += binding.finishAttempt()
        // The outcome is decided only once **every** failure is known, the late ones included: a
        // record that read `passed` beside a non-empty `harnessFailures` would contradict itself.
        val outcome =
          when {
            cancellation != null && cancellation.inconclusive -> AttemptOutcome.INCONCLUSIVE
            failures.all().isNotEmpty() -> AttemptOutcome.FAILED
            scenario.expectedOutcome == ExpectedOutcome.CANCELLED -> AttemptOutcome.CANCELLED
            else -> AttemptOutcome.PASSED
          }
        // Ruling B's three load-close cycles, measured once per suite run. Cycle 1 is *this*
        // attempt's own load and close, so the first attempt stays a genuine fresh-process load;
        // two further cycles follow it here.
        val cycles = if (freshProcess) binding.loadCloseCycles() else null

        DeviceAttempt(
          format = DeviceAttempt.FORMAT,
          scenario = scenario.id,
          mode = mode,
          repeat = repeat,
          warmUp = warmUp,
          outcome = outcome,
          grades =
            Grading.grade(
              events = events,
              predicateNames = predicates.map { it.name },
              failedPredicates = predicates.filterNot { it.passed }.map { it.name },
              // The casing the desktop evaluation runner writes, so the two record kinds can be
              // compared field for field (R-207).
              status = outcome.name,
              terminal = terminal,
              decodeReasons = decodeReasons,
            ),
          predicates = predicates,
          cancellation = cancellation?.contract,
          device =
            DeviceIdentity(
              model = Build.MODEL,
              os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
              backend = binding.backend,
              build = BUILD_CONFIGURATION,
            ),
          thermalState = thermal,
          loadCloseCycles = cycles,
          measures = binding.measures(generation, freshProcess),
          failures = failures.all(),
          harnessFailures = failures.harness.toList(),
        )
      } finally {
        namespace.deleteRecursively()
      }
    }
  }

  /** Sends the prompt, answers any confirmation the scenario declares, and grades the outcome. */
  private suspend fun runPrompt(
    owner: SessionOwner,
    scenario: DeviceScenario,
    failures: Failures,
  ) {
    val start = owner.send(scenario.prompt)
    if (start != OperationStart.Started) {
      failures.harness += "the owner refused the send: $start"
      return
    }
    if (awaitIdle(owner) == null) {
      failures.harness += "the run did not finish within ${ATTEMPT_MILLIS}ms"
    }

    // Core's own terminal result, never the owner's UI state (R-215). `SessionOwner.state` is a
    // `combine(...).stateIn(viewModelScope)`, recomputed by a coroutine on the main dispatcher: a
    // harness thread that has just joined the run's job reads a value that main has not recomputed
    // yet, so a confirmation core really did request reads as `Phase.Running` and the attempt
    // records "the policy asked for none" beside a terminal that says `AwaitingConfirmation`. The
    // events the collector holds are emitted inline on the run's own coroutine and are already
    // there when the join returns.
    val pending = pendingConfirmation(owner)
    when (scenario.confirmation) {
      null ->
        if (pending != null) {
          failures.quality += "the policy asked for a confirmation this scenario does not declare"
          owner.resume(ConfirmationDecision.Reject(pending.actionKey, "not part of this scenario"))
          awaitIdle(owner)
        }
      ConfirmationAnswer.APPROVE,
      ConfirmationAnswer.REJECT -> {
        if (pending == null) {
          failures.quality += "the scenario expects a confirmation and the policy asked for none"
        } else {
          val decision =
            if (scenario.confirmation == ConfirmationAnswer.APPROVE)
              ConfirmationDecision.Approve(pending.actionKey)
            else ConfirmationDecision.Reject(pending.actionKey, "denied by the device subset")
          if (owner.resume(decision) != OperationStart.Started) {
            failures.harness += "the owner refused the confirmation answer"
          } else if (awaitIdle(owner) == null) {
            failures.harness += "the resumed run did not finish within ${ATTEMPT_MILLIS}ms"
          }
        }
      }
    }

    val finished = owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()
    val actual = finished?.result
    val matches =
      when (scenario.expectedOutcome) {
        ExpectedOutcome.COMPLETED -> actual is RunResult.Completed
        ExpectedOutcome.AWAITING_INPUT -> actual is RunResult.AwaitingInput
        ExpectedOutcome.CANCELLED -> false
      }
    // The expected outcome is what the *model* was asked to reach: missing it is a model-quality
    // miss, recorded and reported, never a reason to stop the run (R-204).
    if (!matches) failures.quality += "expected ${scenario.expectedOutcome}, the run ended $actual"
  }

  /**
   * The cancellation contract of design §6.3, graded element by element rather than as an outcome:
   * generation started at a **native** token, cancellation was requested, the native loop exited
   * within the scenario's bound and recorded itself cancelled, nothing arrived after the exit, and
   * the engine is still usable.
   *
   * The trigger the scenario declares is `after_first_native_token`, and that is what is waited
   * for: the decode loop's own announcement of its first sampled token (R-205). A `TextDelta` is
   * not it — a `call` or an `ask_user` envelope never produces one, so waiting for visible text
   * would cancel nothing, or nothing during decoding.
   *
   * The loop's exit is observable precisely because `LlamaAdapter` awaits it under `NonCancellable`
   * before its flow completes: when the owner's operation slot empties, the native context is free.
   */
  private suspend fun runCancellation(
    owner: SessionOwner,
    scenario: DeviceScenario,
    failures: Failures,
    recorder: GradingRecorder,
  ): CancellationOutcome {
    val trigger = checkNotNull(scenario.cancellation)
    if (trigger.trigger != CancellationTrigger.AFTER_FIRST_NATIVE_TOKEN) {
      failures.harness += "unknown cancellation trigger ${trigger.trigger}"
    }
    if (owner.send(scenario.prompt) != OperationStart.Started) {
      failures.harness += "the owner refused the send"
    }

    val started = binding.awaitFirstToken(ordinal = 1, timeoutMillis = ATTEMPT_MILLIS)
    if (!started) {
      // Either the generation finished before a token could be observed, or nothing ever arrived.
      awaitIdle(owner)
      val finished = owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()
      val stats = binding.snapshot().stats
      val completed = finished != null && stats != null && stats.cancelled == false
      if (!completed) {
        // No native token, and no generation that finished on its own either: the harness, the
        // engine or the model failed, and that is never `inconclusive` (R-205).
        failures.harness +=
          "no first native token within ${ATTEMPT_MILLIS}ms and the engine recorded no " +
            "completed generation (run ended ${finished?.result}, stats $stats)"
      }
      return CancellationOutcome(
        contract =
          CancellationContract(
            started = false,
            requested = false,
            nativeExitedWithinBound = false,
            boundMillis = trigger.boundMillis,
            latencyMillis = null,
            noEventsAfterExit = false,
            engineReusable = false,
            // No probe ran: this attempt never reached one.
            probeStop = null,
            probeTokens = null,
          ),
        snapshot = binding.snapshot(),
        events = recorder.events(),
        decodeReasons = binding.decodeReasons(),
        // Only this is evidence neither way: the generation ran to its own end before the cancel.
        inconclusive = completed,
      )
    }

    val before = owner.recentEvents().size
    val requestedAt = System.nanoTime()
    owner.cancel()
    val exited = awaitIdle(owner) != null
    val latency = (System.nanoTime() - requestedAt) / 1_000_000
    val cancelledNatively = binding.lastGenerationCancelled()
    val withinBound = exited && latency <= trigger.boundMillis && cancelledNatively == true
    if (!exited) failures.harness += "the native loop did not exit within ${ATTEMPT_MILLIS}ms"
    else if (latency > trigger.boundMillis) {
      failures.harness += "cancellation took ${latency}ms, past ${trigger.boundMillis}ms"
    }
    if (cancelledNatively != true) {
      failures.harness +=
        "the engine recorded the generation's native stop reason as " +
          "${if (cancelledNatively == null) "no generation at all" else "not cancelled"}"
    }

    delay(SETTLE_MILLIS)
    val quiet = owner.recentEvents().size == before && owner.list.ledger.isEmpty()
    if (!quiet) failures.harness += "an event or effect arrived after the native loop exited"

    // Everything the record says about *this* generation is taken here, before the probe below
    // runs a second one over the same adapter and overwrites its marks and its graded responses.
    val frozen = binding.snapshot()
    val events = recorder.events()
    val decodeReasons = binding.decodeReasons()

    // Reusable: the **engine** answers a following generation. What that asks of the engine is that
    // it admits a second generation over the same native context and decodes it; what the *model*
    // then says, and whether the agentic run around it reaches `Completed` inside its budget, is
    // model quality and belongs to R-204, not to this contract. The first device run graded this
    // by requiring `RunResult.Completed` and so recorded `engineReusable: false` for all six
    // attempts of a run whose probes had in fact decoded and were cut off by the run's own wall
    // deadline (R-216): a budget and a model were being read as a broken engine. R-216 kept one
    // budget-contaminated term — the engine's `cancelled` flag, which core's own wall-deadline
    // timeout raises through the adapter's cancel path — and run3 failed on exactly it in four of
    // six attempts. The element is now graded on the probe's **own generation**: it exists, and it
    // decoded (R-225).
    val generationsBefore = binding.generationCount()
    val probeStart = owner.send(PROBE_PROMPT)
    val probeIdle = probeStart == OperationStart.Started && awaitIdle(owner) != null
    val probeResult =
      owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()?.result
    val generationsAfter = binding.generationCount()
    val probe = binding.lastGenerationSummary()
    // A binding that runs no engine at all says so with a negative count; for it the probe's own
    // run reaching a terminal is everything there is to observe.
    val decoded =
      if (generationsBefore < 0) probeResult != null
      else generationsAfter > generationsBefore && (probe?.tokens ?: 0) > 0
    // `RunResult.Failed` is the one terminal the model cannot cause: a failed engine, host or
    // store. An engine that failed the probe is not a reusable engine, whatever it counted.
    val reusable = probeIdle && decoded && probeResult !is RunResult.Failed
    if (!reusable) {
      failures.harness +=
        "the engine did not answer a following generation: the probe " +
          when {
            probeStart != OperationStart.Started -> "was refused by the owner ($probeStart)"
            !probeIdle -> "did not finish within ${ATTEMPT_MILLIS}ms"
            generationsAfter <= generationsBefore ->
              "ran no generation on the engine at all (count stayed $generationsBefore) and the " +
                "run ended $probeResult"
            probeResult is RunResult.Failed -> "failed the run: $probeResult"
            else ->
              "ran a generation that decoded nothing (stopped ${probe?.stop}); the run ended " +
                "$probeResult"
          }
    }

    return CancellationOutcome(
      snapshot = frozen,
      events = events,
      decodeReasons = decodeReasons,
      contract =
        CancellationContract(
          started = true,
          requested = true,
          nativeExitedWithinBound = withinBound,
          boundMillis = trigger.boundMillis,
          latencyMillis = latency,
          noEventsAfterExit = quiet,
          engineReusable = reusable,
          // The probe's own two figures, and only these: a probe that ran to the run's wall
          // deadline is a harness bound, and the record has to be able to say so (R-225). The
          // comment above still holds for its latencies, which describe no contract element.
          probeStop = probe?.stop,
          probeTokens = probe?.tokens,
        ),
      inconclusive = false,
    )
  }

  // -- Grading -----------------------------------------------------------------------------------

  /**
   * The store predicates, as verdicts. A failed one is a **model-quality** miss: it is named in the
   * record, counted in the summary, and never a reason for the suite to fail (R-204).
   */
  private fun gradeStore(
    owner: SessionOwner,
    predicates: StorePredicates,
    failures: Failures,
  ): List<PredicateVerdict> = buildList {
    val items: List<Item> = owner.list.items.value
    predicates.itemsPresent.forEach { expected ->
      val held = items.any {
        it.name.equals(expected.name, true) && it.quantity == expected.quantity
      }
      val name = "present ${expected.quantity} × ${expected.name}"
      add(PredicateVerdict(name, held, "the repository holds ${items.size} item(s)"))
      if (!held) {
        failures.quality +=
          "$name: the repository does not hold ${expected.quantity} × ${expected.name}"
      }
    }
    predicates.itemsAbsent.forEach { absent ->
      val held = items.any { it.name.contains(absent, ignoreCase = true) }
      val name = "absent $absent"
      add(PredicateVerdict(name, !held, "the repository holds ${items.size} item(s)"))
      if (held)
        failures.quality += "$name: the repository holds $absent, which this scenario forbids"
    }
    val ledger = owner.list.ledger.size
    add(
      PredicateVerdict(
        "ledgerLength",
        ledger == predicates.ledgerLength,
        "$ledger, expected ${predicates.ledgerLength}",
      )
    )
    if (ledger != predicates.ledgerLength) {
      failures.quality +=
        "ledgerLength: the ledger holds $ledger entries, expected ${predicates.ledgerLength}"
    }
  }

  /**
   * `PowerManager.getCurrentThermalStatus()` where the platform exposes it (API 29+). A throttled
   * device's latencies are not the device's latencies, so §6.4 asks every record to state it.
   */
  private fun thermalState(): String? = runCatching {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@runCatching null
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    when (power.currentThermalStatus) {
      PowerManager.THERMAL_STATUS_NONE -> "none"
      PowerManager.THERMAL_STATUS_LIGHT -> "light"
      PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
      PowerManager.THERMAL_STATUS_SEVERE -> "severe"
      PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
      PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
      PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
      else -> "unknown"
    }
  }
    .getOrNull()

  // -- Records -----------------------------------------------------------------------------------

  /**
   * Writes the record, then validates it. It is written **first**, always: a record that violates
   * the schema is a harness failure and is also the only evidence of what the attempt did, so
   * throwing it away would hide exactly the run that needs reading (R-204).
   */
  private fun write(record: DeviceAttempt): List<String> {
    val text = DeviceAttempt.JSON.encodeToString(DeviceAttempt.serializer(), record)
    File(attemptsDir, "${record.scenario}-${record.mode.wireName}-${record.repeat}.json")
      .writeText(text)
    val violations = JsonSchemaCheck.violations(DeviceAttempt.JSON.parseToJsonElement(text), schema)
    return if (violations.isEmpty()) emptyList()
    else listOf("${label(record)}: the record violates device-attempt.schema.json: $violations")
  }

  private suspend fun awaitIdle(owner: SessionOwner): Unit? =
    withTimeoutOrNull(ATTEMPT_MILLIS) { owner.awaitIdle() }

  /**
   * The confirmation core is paused at, read from core's own terminal result (R-215).
   *
   * [SessionOwner.state] is derived through `stateIn(viewModelScope)` and is recomputed on the main
   * dispatcher, so it lags a run this harness has already joined; the `RunFinished` event the
   * collector holds was emitted inline on the run's coroutine and cannot.
   */
  private fun pendingConfirmation(owner: SessionOwner): PendingConfirmation? =
    (owner.recentEvents().filterIsInstance<RunEvent.RunFinished>().lastOrNull()?.result
        as? RunResult.AwaitingConfirmation)
      ?.pending

  private suspend fun <T> coroutineScopeOf(body: suspend (CoroutineScope) -> T): T =
    coroutineScope {
      body(this)
    }

  /** An attempt's two kinds of failure, kept apart from the moment they are observed. */
  private class Failures {
    val harness = mutableListOf<String>()
    val quality = mutableListOf<String>()

    fun all(): List<String> = harness + quality
  }

  internal data class CancellationOutcome(
    val contract: CancellationContract,
    /** This generation's figures, taken before the reusability probe replaced them. */
    val snapshot: GenerationSnapshot,
    /** The graded events of this generation, taken before the probe appended its own. */
    val events: List<GradeEvent>,
    /** The decoder's rejections for this generation, taken at the same moment as [events]. */
    val decodeReasons: List<String>,
    val inconclusive: Boolean,
  )

  internal companion object {
    const val REPEATS = 3

    /**
     * A device generation is slow; every wait here is bounded by this rather than by the subset's.
     *
     * It is derived from the run's own wall deadline and must stay longer than it: a harness that
     * gives up first reports "the run did not finish" for a run core is still legitimately running,
     * and turns a recorded `Exhausted` outcome into a harness failure. Before R-214 this was 180 s
     * against a 60 s deadline — the two disagreed in the other direction, and no wait here ever
     * bounded anything.
     */
    val ATTEMPT_MILLIS: Long = DeviceRunBudgets.ATTEMPT_BOUND.inWholeMilliseconds

    const val POLL_MILLIS: Long = 25

    /** How long "nothing arrived after the exit" is observed for. */
    const val SETTLE_MILLIS: Long = 250

    const val CLOSE_CYCLES = 3

    /** The reusability probe's prompt: the shortest thing that still needs a whole generation. */
    const val PROBE_PROMPT = "Say ok."

    val BUILD_CONFIGURATION: BuildConfiguration =
      if (es.wiyarmir.pizco.example.BuildConfig.DEBUG) BuildConfiguration.DEBUG
      else BuildConfiguration.RELEASE
  }
}

/**
 * Times what the app can actually see of a generation, from inside the adapter chain: when
 * `generate` was called, when its first `TextDelta` reached the host and when it terminated.
 */
internal class MeasuringAdapter(private val delegate: ModelAdapter) : ModelAdapter {
  override val identity: ModelIdentity = delegate.identity
  override val capabilities: ModelCapabilities = delegate.capabilities

  private val start = AtomicLong(0)
  val firstDelta = AtomicLong(0)
  val terminal = AtomicLong(0)

  fun millis(mark: AtomicLong): Double? {
    val from = start.get()
    val to = mark.get()
    return if (from == 0L || to == 0L) null else (to - from) / 1_000_000.0
  }

  override fun generate(request: ModelRequest): Flow<ModelEvent> = flow {
    start.set(System.nanoTime())
    firstDelta.set(0)
    terminal.set(0)
    delegate.generate(request).collect { event ->
      val now = System.nanoTime()
      when (event) {
        is ModelEvent.TextDelta -> firstDelta.compareAndSet(0, now)
        is ModelEvent.Complete,
        is ModelEvent.Failed -> terminal.set(now)
      }
      emit(event)
    }
  }
}
