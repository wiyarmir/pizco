package es.wiyarmir.pizco.evaluation.live

import arrow.core.raise.catch
import es.wiyarmir.pizco.Message
import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.ScenarioFiles
import es.wiyarmir.pizco.evaluation.USAGE
import es.wiyarmir.pizco.model.GenerationLimits
import es.wiyarmir.pizco.model.ModelEvent
import es.wiyarmir.pizco.model.ModelRequest
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.TimeSource
import kotlinx.coroutines.runBlocking

/** The base URL, model and optional credential a non-baseline run set talks to. */
internal data class LiveEndpoint(val baseUrl: String, val model: String, val apiKey: String?) {
  /**
   * The credential goes to the adapter's `Authorization` header and nowhere else: a data class
   * whose generated `toString` prints it would leak it into the first log line or crash message
   * that ever mentions an endpoint.
   */
  override fun toString(): String =
    "LiveEndpoint(baseUrl=$baseUrl, model=$model, " +
      "apiKey=${if (apiKey == null) "null" else "<redacted>"})"
}

internal data class LiveArgs(
  val tasks: Path,
  val model: String?,
  val variant: Variant,
  val out: Path,
  val repeats: Int = 3,
  val seedBase: Int = 1,
  val adapter: LiveAdapter = LiveAdapter.HTTP,
  /** The generation mode; only `--adapter llama` has one. */
  val mode: LlamaMode? = null,
  val partition: TaskPartition = TaskPartition.ALL,
  val only: Set<String> = emptySet(),
)

internal data class CompareArgs(
  val dimension: CompareDimension,
  val sets: List<Path>,
  val out: Path,
  val allowIncompatible: Boolean = false,
)

internal sealed interface LiveParseResult {
  data class Parsed(val args: LiveArgs) : LiveParseResult

  data class Invalid(val message: String) : LiveParseResult
}

internal sealed interface CompareParseResult {
  data class Parsed(val args: CompareArgs) : CompareParseResult

  data class Invalid(val message: String) : CompareParseResult
}

/** The endpoint a `live` run needs, or the usage error to print instead. */
internal sealed interface EndpointResult {
  /** A null [endpoint] is the baseline: it reads no environment and opens no client. */
  data class Resolved(val endpoint: LiveEndpoint?) : EndpointResult

  data class Invalid(val message: String) : EndpointResult
}

/** [argv] is everything after the `live` subcommand. */
internal fun parseLiveArgs(argv: List<String>): LiveParseResult {
  var tasks: String? = null
  var model: String? = null
  var variant: Variant? = null
  var out: String? = null
  var repeats = 3
  var seedBase = 1
  var adapter = LiveAdapter.HTTP
  var mode: LlamaMode? = null
  var partition = TaskPartition.ALL
  val only = LinkedHashSet<String>()
  var i = 0
  while (i < argv.size) {
    val flag = argv[i]
    val value = argv.getOrNull(i + 1)
    when (flag) {
      "--adapter" -> {
        adapter =
          when (value) {
            "http" -> LiveAdapter.HTTP
            "llama" -> LiveAdapter.LLAMA
            null -> return LiveParseResult.Invalid("--adapter needs http or llama")
            else ->
              return LiveParseResult.Invalid("unknown adapter '$value': expected http or llama")
          }
      }
      "--mode" -> {
        mode =
          when (value) {
            "constrained" -> LlamaMode.CONSTRAINED
            "unconstrained" -> LlamaMode.UNCONSTRAINED
            null -> return LiveParseResult.Invalid("--mode needs constrained or unconstrained")
            else ->
              return LiveParseResult.Invalid(
                "unknown mode '$value': expected constrained or unconstrained"
              )
          }
      }
      "--partition" -> {
        partition =
          when (value) {
            "all" -> TaskPartition.ALL
            "development" -> TaskPartition.DEVELOPMENT
            "held-out" -> TaskPartition.HELD_OUT
            null -> return LiveParseResult.Invalid("--partition needs all, development or held-out")
            else ->
              return LiveParseResult.Invalid(
                "unknown partition '$value': expected all, development or held-out"
              )
          }
      }
      "--only" -> {
        if (value == null) return LiveParseResult.Invalid("--only needs a task id")
        only.add(value)
      }
      "--tasks" -> {
        if (value == null) return LiveParseResult.Invalid("--tasks needs a directory")
        tasks = value
      }
      "--model" -> {
        if (value == null) return LiveParseResult.Invalid("--model needs a model name")
        model = value
      }
      "--variant" -> {
        variant =
          when (value) {
            "all" -> Variant.ALL_TOOLS
            "state-dependent" -> Variant.STATE_DEPENDENT_TOOLS
            "baseline" -> Variant.BASELINE
            null ->
              return LiveParseResult.Invalid("--variant needs all, state-dependent or baseline")
            else ->
              return LiveParseResult.Invalid(
                "unknown variant '$value': expected all, state-dependent or baseline"
              )
          }
      }
      "--out" -> {
        if (value == null) return LiveParseResult.Invalid("--out needs a directory")
        out = value
      }
      "--repeats" -> {
        val parsed = value?.toIntOrNull()
        if (parsed == null || parsed < 1) {
          return LiveParseResult.Invalid("--repeats needs a positive whole number")
        }
        repeats = parsed
      }
      "--seed-base" -> {
        val parsed = value?.toIntOrNull()
        if (parsed == null) return LiveParseResult.Invalid("--seed-base needs a whole number")
        seedBase = parsed
      }
      else -> return LiveParseResult.Invalid("unknown argument '$flag'")
    }
    i += 2
  }
  if (tasks == null) return LiveParseResult.Invalid("live needs --tasks")
  if (out == null) return LiveParseResult.Invalid("live needs --out")
  if (variant == null) return LiveParseResult.Invalid("live needs --variant")
  // The baseline never reaches a model server, so a name for one would be a name for nothing.
  if (variant != Variant.BASELINE && model == null) {
    return LiveParseResult.Invalid("live needs --model unless --variant is baseline")
  }
  // The generation mode is a property of the embedded engine, not of a served endpoint: an HTTP
  // run set that recorded one would be claiming something about a server it cannot see.
  if (mode != null && adapter != LiveAdapter.LLAMA) {
    return LiveParseResult.Invalid("--mode applies to --adapter llama and to nothing else")
  }
  if (adapter == LiveAdapter.LLAMA) {
    if (variant == Variant.BASELINE) {
      return LiveParseResult.Invalid("--variant baseline runs no model, so it has no llama adapter")
    }
    if (model == null) {
      return LiveParseResult.Invalid("--adapter llama needs --model <path to a .gguf file>")
    }
    if (mode == null) {
      return LiveParseResult.Invalid("--adapter llama needs --mode constrained or unconstrained")
    }
  }
  return LiveParseResult.Parsed(
    LiveArgs(
      tasks = Paths.get(tasks),
      model = if (variant == Variant.BASELINE) null else model,
      variant = variant,
      out = Paths.get(out),
      repeats = repeats,
      seedBase = seedBase,
      adapter = adapter,
      mode = mode,
      partition = partition,
      only = only,
    )
  )
}

/** [argv] is everything after the `compare` subcommand. */
internal fun parseCompareArgs(argv: List<String>): CompareParseResult {
  var dimension: CompareDimension? = null
  val sets = mutableListOf<String>()
  var out: String? = null
  var allowIncompatible = false
  var i = 0
  while (i < argv.size) {
    val flag = argv[i]
    val value = argv.getOrNull(i + 1)
    when (flag) {
      "--dimension" -> {
        dimension =
          when (value) {
            "model" -> CompareDimension.model
            "variant" -> CompareDimension.variant
            "mode" -> CompareDimension.mode
            null -> return CompareParseResult.Invalid("--dimension needs model, variant or mode")
            else ->
              return CompareParseResult.Invalid(
                "unknown dimension '$value': expected model, variant or mode"
              )
          }
        i += 2
      }
      "--sets" -> {
        // Variadic: every following argument up to the next flag is a run set directory.
        var j = i + 1
        while (j < argv.size && !argv[j].startsWith("--")) {
          sets.add(argv[j])
          j++
        }
        if (j == i + 1) return CompareParseResult.Invalid("--sets needs run set directories")
        i = j
      }
      "--out" -> {
        if (value == null) return CompareParseResult.Invalid("--out needs a file path")
        out = value
        i += 2
      }
      "--allow-incompatible" -> {
        allowIncompatible = true
        i += 1
      }
      else -> return CompareParseResult.Invalid("unknown argument '$flag'")
    }
  }
  if (dimension == null) return CompareParseResult.Invalid("compare needs --dimension")
  if (out == null) return CompareParseResult.Invalid("compare needs --out")
  if (sets.size < 2) {
    return CompareParseResult.Invalid("compare needs at least two --sets directories")
  }
  return CompareParseResult.Parsed(
    CompareArgs(dimension, sets.map(Paths::get), Paths.get(out), allowIncompatible)
  )
}

/**
 * Resolves the endpoint from [env] — taken as a parameter rather than read from the process, so
 * every configuration error is testable without an environment.
 *
 * The API key is only ever read here to be handed to the adapter, which places it in a header; it
 * is never printed, recorded or compared.
 */
internal fun resolveEndpoint(args: LiveArgs, env: Map<String, String>): EndpointResult {
  if (args.variant == Variant.BASELINE || args.adapter == LiveAdapter.LLAMA) {
    return EndpointResult.Resolved(null)
  }
  val baseUrl = env["PIZCO_HTTP_BASE_URL"]?.takeIf { it.isNotBlank() }
  val envModel = env["PIZCO_HTTP_MODEL"]?.takeIf { it.isNotBlank() }
  if (baseUrl == null || envModel == null) {
    return EndpointResult.Invalid(
      "live needs PIZCO_HTTP_BASE_URL and PIZCO_HTTP_MODEL " +
        "(PIZCO_HTTP_API_KEY is optional; --variant baseline needs neither)"
    )
  }
  if (envModel != args.model) {
    return EndpointResult.Invalid(
      "PIZCO_HTTP_MODEL is '$envModel' but --model is '${args.model}': " +
        "the run set must name the model it actually talked to"
    )
  }
  return EndpointResult.Resolved(
    LiveEndpoint(baseUrl, envModel, env["PIZCO_HTTP_API_KEY"]?.takeIf { it.isNotBlank() })
  )
}

/**
 * `live`: runs one variant of one model over the task corpus and writes the report set.
 *
 * Returns the process exit code: 0 when the run set was written, 2 for every usage and
 * configuration error. Attempts that failed are part of the report, not of the exit code — that is
 * the whole point of the disposition column.
 */
internal fun runLive(argv: List<String>, env: Map<String, String>): Int {
  val args =
    when (val parsed = parseLiveArgs(argv)) {
      is LiveParseResult.Invalid -> return usage(parsed.message)
      is LiveParseResult.Parsed -> parsed.args
    }

  if (!Files.isDirectory(args.tasks)) return usage("not a directory: ${args.tasks}")
  val loaded =
    catch({ ScenarioFiles.loadAll(args.tasks) }) { e ->
      return usage("cannot read tasks in ${args.tasks}: ${e.message}")
    }
  if (loaded.isEmpty()) return usage("no tasks in ${args.tasks}")
  val partitioned =
    when (args.partition) {
      TaskPartition.ALL -> loaded
      TaskPartition.DEVELOPMENT -> loaded.filterNot { it.heldOut }
      TaskPartition.HELD_OUT -> loaded.filter { it.heldOut }
    }
  val tasks = if (args.only.isEmpty()) partitioned else partitioned.filter { it.id in args.only }
  val unknown = args.only - tasks.map { it.id }.toSet()
  if (unknown.isNotEmpty()) return usage("no such task: ${unknown.joinToString(", ")}")
  if (tasks.isEmpty()) return usage("no tasks in ${args.tasks} under --partition ${args.partition}")

  // Loaded before anything else the run set owns: a missing or unreadable model file is a usage
  // error, and discovering it after the corpus has been read costs nothing.
  val llama =
    if (args.adapter != LiveAdapter.LLAMA) null
    else {
      val modelPath = Paths.get(args.model!!)
      if (!Files.isRegularFile(modelPath)) return usage("not a model file: $modelPath")
      catch({ runBlocking { LlamaLive.open(modelPath, args.mode!!, args.seedBase) } }) { e ->
        return fail("model not loaded: ${message(e)}")
      }
    }

  val endpoint =
    when (val resolved = resolveEndpoint(args, env)) {
      is EndpointResult.Invalid -> return usage(resolved.message)
      is EndpointResult.Resolved -> resolved.endpoint
    }

  // One client for the whole run set; the per-attempt adapters are built over it.
  val served = endpoint?.let {
    val client = HttpClient(CIO)
    client to modelUnderTest(it, client, args)
  }
  val model = llama?.modelUnderTest(Paths.get(args.model!!)) ?: served?.second ?: baselineModel()

  // The exit contract is total. A corpus the runner refuses (tasks that disagree about budgets), a
  // report set the writer refuses (two task ids that sanitise to one file name) and a failed write
  // are data errors, not crashes: one line on stderr and exit 2, never a stack trace and never the
  // exit 1 that belongs to a refused comparison. Arrow's `catch` keeps cancellation propagating.
  return catch({
    val runSet =
      try {
        runBlocking {
          LiveRunner(
              tasks = tasks,
              model = model,
              variant = args.variant,
              repeats = args.repeats,
              seedBase = args.seedBase,
              temperature =
                if (llama == null) LiveRunner.DEFAULT_TEMPERATURE else LlamaLive.temperature(),
              constrainedGeneration =
                llama?.mode?.label ?: LiveRunner.GENERATION_UNCONSTRAINED_BY_A_GRAMMAR,
              evidenceLabel = llama?.let { DESKTOP_LLAMA_LABEL },
              sink = ::printAttempt,
            )
            .run()
        }
      } finally {
        served?.first?.close()
        llama?.let { runBlocking { it.close() } }
      }

    ReportWriter.writeRunSet(args.out, runSet)
    val counts = ReportWriter.counts(runSet.attempts)
    println(
      "${counts.attempts} attempts, ${counts.modelOutcome} model outcome: " +
        "${counts.passed} passed, ${counts.failed} failed, ${counts.humanReview} human review; " +
        "${counts.infrastructureFailures} infrastructure failure(s), " +
        "${counts.harnessDefects} harness defect(s), " +
        "${counts.unsupported} unsupported"
    )
    println("report: ${args.out}")
    0
  }) { e ->
    fail("run set not written: ${message(e)}")
  }
}

/**
 * `compare`: 0 when the run sets were comparable, 1 when they were not (the document is still
 * written when `--allow-incompatible` produced one), 2 for usage errors.
 */
internal fun runCompare(argv: List<String>): Int {
  val args =
    when (val parsed = parseCompareArgs(argv)) {
      is CompareParseResult.Invalid -> return usage(parsed.message)
      is CompareParseResult.Parsed -> parsed.args
    }

  val sets = mutableListOf<RunSet>()
  for (dir in args.sets) {
    val file = dir.resolve("runset.json")
    val set =
      catch({ ReportJson.decodeFromString(RunSet.serializer(), file.readText()) }) { e ->
        return usage("cannot read run set $file: ${e.message}")
      }
    sets.add(set)
  }

  return when (val result = ReportWriter.compare(sets, args.dimension, args.allowIncompatible)) {
    is CompareResult.Ok -> write(args.out, ReportWriter.compareMarkdown(result)) ?: 0
    is CompareResult.Incompatible -> {
      System.err.println("run sets differ outside --dimension ${args.dimension}:")
      for (field in result.differingFields) System.err.println("- $field")
      val markdown = result.markdown
      if (markdown == null) {
        // A refused comparison leaves no document behind that could read like a result.
        System.err.println(ReportWriter.compareMarkdown(result))
        1
      } else {
        write(args.out, markdown) ?: 1
      }
    }
  }
}

/** The model under test for every non-baseline variant: one adapter per attempt over [client]. */
private fun modelUnderTest(
  endpoint: LiveEndpoint,
  client: HttpClient,
  args: LiveArgs,
): ModelUnderTest =
  ModelUnderTest(
    name = endpoint.model,
    adapterFactory = { attempt, metadataSink ->
      OpenAiChatAdapter(client, config(endpoint, seed = attempt.seed), metadataSink = metadataSink)
    },
    infoProbe = { OllamaInfoProbe(endpoint.baseUrl, client).probe(endpoint.model) },
    warmUp = { warmUp(endpoint, client) },
  )

/**
 * The baseline never reaches a model server: [LiveRunner] builds no adapter under
 * `Variant.BASELINE`, and a factory that throws says so rather than opening a connection nobody
 * asked for.
 */
private fun baselineModel(): ModelUnderTest =
  ModelUnderTest(
    name = DeterministicPlanner.BASELINE_IDENTITY,
    adapterFactory = { _, _ -> error("the baseline variant builds no model adapter") },
    inferenceMode = "deterministic baseline",
  )

private fun config(endpoint: LiveEndpoint, seed: Int?): OpenAiChatConfig =
  OpenAiChatConfig(
    baseUrl = endpoint.baseUrl,
    model = endpoint.model,
    apiKey = endpoint.apiKey,
    temperature = LiveRunner.DEFAULT_TEMPERATURE,
    seed = seed,
  )

/**
 * One unrecorded, unseeded, minimal turn so the first recorded attempt is not the one that paid to
 * load the weights. Its latency is reported; a warm-up that fails is not an attempt failure, so it
 * costs one line on stderr and nothing else.
 */
private suspend fun warmUp(endpoint: LiveEndpoint, client: HttpClient): Long? {
  val adapter = OpenAiChatAdapter(client, config(endpoint, seed = null))
  val mark = TimeSource.Monotonic.markNow()
  val failure =
    catch({
      var failed: String? = null
      adapter
        .generate(
          ModelRequest(
            instructions = "Reply with one word.",
            messages = listOf(Message.User("ready?")),
            tools = emptyList(),
            limits = GenerationLimits(maxOutputTokens = 16),
          )
        )
        .collect { event -> if (event is ModelEvent.Failed) failed = event.failure.code }
      failed
    }) { e ->
      "${e::class.simpleName}: ${e.message}"
    }
  if (failure != null) {
    System.err.println("warm-up request failed ($failure); continuing without a warm-up latency")
    return null
  }
  return mark.elapsedNow().inWholeMilliseconds
}

/** One line per attempt, as attempts complete: the report is written only at the end. */
private fun printAttempt(attempt: AttemptRecord) {
  println(
    "%-36s  %d  %-22s  %s"
      .format(attempt.taskId, attempt.attemptIndex, attempt.disposition, attempt.status ?: "-")
  )
}

/** Null when the document was written; the exit code to return when it could not be. */
private fun write(out: Path, markdown: String): Int? =
  catch({
    out.parent?.let(Files::createDirectories)
    out.writeText(markdown)
    println("comparison: $out")
    null
  }) { e ->
    fail("comparison not written to $out: ${message(e)}")
  }

private fun message(e: Throwable): String = e.message ?: e::class.simpleName ?: "unknown failure"

/** A data error: one clean line, no usage banner, and the exit code reserved for "not run". */
private fun fail(message: String): Int {
  System.err.println(message)
  return 2
}

private fun usage(message: String): Int {
  System.err.println("$message\n$USAGE")
  return 2
}
