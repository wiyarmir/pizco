package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.Pizco as CorePizco
import es.wiyarmir.pizco.RandomIdGenerator
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.policy.AllowAllPolicy
import es.wiyarmir.pizco.runtime.Session as CoreSession
import es.wiyarmir.pizco.runtime.SessionConfig as CoreSessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Why a session could not be created. */
public enum class CreateErrorKind {
  /** The registry declares a name the adapter reserves for itself (spec §2.4, §2.7). */
  RESERVED_TOOL_NAME,
  /** A [SessionConfig] value core would refuse. */
  INVALID_CONFIG,
}

/** [toolName] is set only by [CreateErrorKind.RESERVED_TOOL_NAME] and names the offending tool. */
public class CreateError(
  public val kind: CreateErrorKind,
  public val message: String,
  public val toolName: String?,
)

/** Exactly one of [handle] and [error] is present. */
public class CreateOutcome(public val handle: SessionHandle?, public val error: CreateError?)

/** Entry point of the Apple facade. */
public object Pizco {
  public val version: String = CorePizco.VERSION

  /**
   * Creates a session over the given adapter, tools and - when the host brings its own - policy and
   * store. A null [policy] is allow-all; a null [store] is core's in-memory store, which keeps
   * nothing across a recreation.
   *
   * [id] null generates a random one. Everything core would `require` is validated here first, so
   * no Kotlin exception can cross into Swift: the reserved-name collision and every invalid config
   * value come back as a [CreateError].
   *
   * The returned handle owns its coroutine scope and must be closed with [SessionHandle.close].
   * [adapter], [tools], [policy] and [store] stay the caller's: the session never closes them. A
   * registry or adapter handed to a session reports its late completions on that session's runs
   * (R-86), so pairing one with two live sessions makes the counts follow the later session.
   *
   * [imageSource] is where core reads the bytes of an image part; null fails any image part with
   * `image_unavailable`. It stays the caller's too.
   */
  public fun createSession(
    id: String?,
    config: SessionConfig,
    adapter: ModelAdapterHandle,
    tools: ToolRegistryHandle,
    policy: PolicyHandler?,
    store: SessionStoreHandler?,
    imageSource: ImageSourceHandler? = null,
  ): CreateOutcome =
    createSessionOn(Dispatchers.Default, id, config, adapter, tools, policy, store, imageSource)

  /**
   * [createSession] with the session scope's dispatcher chosen by the caller. Kotlin-only: the
   * tests need a dispatcher they control to observe a handle cancelled before its body ever ran.
   */
  internal fun createSessionOn(
    dispatcher: CoroutineDispatcher,
    id: String?,
    config: SessionConfig,
    adapter: ModelAdapterHandle,
    tools: ToolRegistryHandle,
    policy: PolicyHandler?,
    store: SessionStoreHandler?,
    imageSource: ImageSourceHandler? = null,
  ): CreateOutcome {
    val reserved = adapter.reservedToolNames.firstOrNull { it in tools.names }
    if (reserved != null) {
      return CreateOutcome(
        null,
        CreateError(
          CreateErrorKind.RESERVED_TOOL_NAME,
          "tool \"$reserved\" is reserved by the model adapter ${adapter.identity}",
          reserved,
        ),
      )
    }
    config.invalidReason()?.let {
      return CreateOutcome(null, CreateError(CreateErrorKind.INVALID_CONFIG, it, null))
    }

    // One counter per session, and one per operation under it: every bridge increments through
    // this one, and the session handle points it at the operation that is running (R-86).
    val counters = LateCompletionCounter()
    tools.lateCompletions.bindTo(counters)
    adapter.lateCompletions.bindTo(counters)

    val core =
      CoreSession(
        SessionId(id ?: RandomIdGenerator().next()),
        CoreSessionConfig(
          adapter = adapter.core,
          tools = tools.core,
          instructions = config.instructions,
          policy = policy?.let { HostPolicy(it, tools.core, counters) } ?: AllowAllPolicy,
          store = store?.let { HostStore(it, counters) } ?: InMemorySessionStore(),
          budgets = config.budgets.toCore(),
          deduplicateWrites = config.deduplicateWrites,
          maxTranscriptMessages = config.maxTranscriptMessages,
          imageSource = imageSource?.let { HostImageSource(it, counters) },
        ),
      )
    return CreateOutcome(
      SessionHandle(core, counters, config.budgets.wallDeadlineMillis, dispatcher),
      null,
    )
  }
}

/**
 * The values core would `require` or divide by, checked before core sees them.
 * `maxTranscriptMessages` is core's own bound (`SessionConfig.init`); the budgets are positive
 * because a run that may take no turn, no tool call and no time is not a session a host meant to
 * create.
 */
private fun SessionConfig.invalidReason(): String? =
  when {
    maxTranscriptMessages < 4 ->
      "maxTranscriptMessages must be at least 4, was $maxTranscriptMessages"
    budgets.maxTurns < 1 -> "budgets.maxTurns must be at least 1, was ${budgets.maxTurns}"
    budgets.maxToolCalls < 0 ->
      "budgets.maxToolCalls must not be negative, was ${budgets.maxToolCalls}"
    budgets.maxRepairs < 0 -> "budgets.maxRepairs must not be negative, was ${budgets.maxRepairs}"
    budgets.wallDeadlineMillis < 1 ->
      "budgets.wallDeadlineMillis must be at least 1, was ${budgets.wallDeadlineMillis}"
    budgets.maxArgumentBytes < 1 ->
      "budgets.maxArgumentBytes must be at least 1, was ${budgets.maxArgumentBytes}"
    budgets.maxToolResultBytes < 1 ->
      "budgets.maxToolResultBytes must be at least 1, was ${budgets.maxToolResultBytes}"
    budgets.maxOutputTokens < 0 ->
      "budgets.maxOutputTokens must not be negative, was ${budgets.maxOutputTokens}"
    else -> null
  }
