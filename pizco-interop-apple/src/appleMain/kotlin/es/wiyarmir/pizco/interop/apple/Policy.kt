package es.wiyarmir.pizco.interop.apple

import es.wiyarmir.pizco.policy.ExecutionPolicy as CoreExecutionPolicy
import es.wiyarmir.pizco.policy.PolicyContext as CorePolicyContext
import es.wiyarmir.pizco.policy.PolicyDecision as CorePolicyDecision
import es.wiyarmir.pizco.policy.ValidatedAction as CoreValidatedAction
import es.wiyarmir.pizco.tool.ToolKind as CoreToolKind
import es.wiyarmir.pizco.tool.ToolRegistry as CoreToolRegistry
import es.wiyarmir.pizco.tool.canonicalString
import kotlin.time.Duration.Companion.milliseconds

/**
 * The action a [PolicyHandler] is asked about (spec §2.6).
 *
 * [argumentsJson] is the canonical (key-sorted, whitespace-free) rendering of the arguments core
 * already validated against the tool's schema. [kind] and [operationKey] come from the registry,
 * not from core's `ValidatedAction`, which carries neither.
 */
public class ActionToDecide(
  public val toolName: String,
  public val toolVersion: Int,
  public val kind: ToolKind,
  public val argumentsJson: String,
  public val operationKey: String?,
)

/** The shape of a decision, for hosts that model it before reporting it. */
public enum class PolicyOutcomeKind {
  ALLOW,
  DENY,
  REQUIRE_CONFIRMATION,
}

/**
 * How a host finishes one [PolicyHandler.startDecide]. Exactly one method decides the call; every
 * later invocation is counted as a late completion and otherwise ignored.
 *
 * [requireConfirmation]'s `ttlMillis` is how long the prompt stays answerable; `null` is no expiry.
 * [cancelled] means the host abandoned the decision: the run sees a genuine cancellation.
 */
public interface DecisionCompletion {
  public fun allow()

  public fun deny(reason: String)

  public fun requireConfirmation(prompt: String, ttlMillis: Long?)

  public fun cancelled()
}

/**
 * An execution policy authored in Swift (spec §2.6).
 *
 * [allowedTools] is synchronous — it is a filter over names the host already knows — while
 * [startDecide] is start / completion / cancel token, because a decision may need a human.
 */
public interface PolicyHandler {
  /**
   * Called at the start of every turn with the registry's names. The result is intersected with
   * [registered]: a name the host returns that is not registered is dropped, so a policy can only
   * ever narrow what the model is offered.
   */
  public fun allowedTools(
    sessionId: String,
    runId: String,
    turn: Int,
    registered: List<String>,
  ): List<String>

  /** Called immediately before execution and again when a confirmation is resumed. */
  public fun startDecide(
    action: ActionToDecide,
    sessionId: String,
    runId: String,
    turn: Int,
    completion: DecisionCompletion,
  ): HostCancelToken?
}

/** What a [DecisionCompletion] decided, before it becomes a core [CorePolicyDecision]. */
private sealed interface HostDecision {
  data object Allow : HostDecision

  class Deny(val reason: String) : HostDecision

  class RequireConfirmation(val prompt: String, val ttlMillis: Long?) : HostDecision
}

/**
 * The core [CoreExecutionPolicy] a Swift [PolicyHandler] is seen as.
 *
 * [registry] must be the same instance the session is configured with (`SessionConfig.tools`):
 * every lookup here is by the name core resolved against that registry.
 *
 * [registry] is consulted for the two facts core's `ValidatedAction` does not carry: the tool's
 * [ToolKind] and its `operationKey` for this already-decoded input. A tool absent from the registry
 * cannot happen — core resolves the tool before it validates or decides — but if it ever did, the
 * action is described as [ToolKind.READ] with a null key, the least-privileged reading, rather than
 * failing the run inside the policy bridge.
 */
internal class HostPolicy(
  private val handler: PolicyHandler,
  private val registry: CoreToolRegistry,
  private val lateCompletions: LateCompletionCounter,
) : CoreExecutionPolicy {

  override suspend fun allowedTools(
    context: CorePolicyContext,
    registered: Set<String>,
  ): Set<String> =
    handler
      .allowedTools(
        context.sessionId.value,
        context.runId.value,
        context.turn,
        registered.toList(),
      )
      .toSet()
      .intersect(registered)

  override suspend fun decide(
    action: CoreValidatedAction,
    context: CorePolicyContext,
  ): CorePolicyDecision {
    val registered = registry[action.toolName]
    val toDecide =
      ActionToDecide(
        toolName = action.toolName,
        toolVersion = action.toolVersion,
        kind = registered?.kind?.toFacade() ?: ToolKind.READ,
        argumentsJson = action.arguments.canonicalString(),
        operationKey = registered?.operationKey(action.input),
      )
    val decision =
      hostCall<HostDecision>(lateCompletions) { resume ->
        handler.startDecide(
          toDecide,
          context.sessionId.value,
          context.runId.value,
          context.turn,
          HostDecisionCompletion(resume),
        )
      }
    return when (decision) {
      HostDecision.Allow -> CorePolicyDecision.Allow
      is HostDecision.Deny -> CorePolicyDecision.Deny(decision.reason)
      is HostDecision.RequireConfirmation ->
        CorePolicyDecision.RequireConfirmation(
          decision.prompt,
          decision.ttlMillis?.milliseconds,
        )
    }
  }
}

private class HostDecisionCompletion(private val resume: (HostResult<HostDecision>) -> Unit) :
  DecisionCompletion {
  override fun allow() {
    resume(HostResult.Value(HostDecision.Allow))
  }

  override fun deny(reason: String) {
    resume(HostResult.Value(HostDecision.Deny(reason)))
  }

  override fun requireConfirmation(prompt: String, ttlMillis: Long?) {
    resume(HostResult.Value(HostDecision.RequireConfirmation(prompt, ttlMillis)))
  }

  override fun cancelled() {
    resume(HostResult.Cancelled)
  }
}

private fun CoreToolKind.toFacade(): ToolKind =
  when (this) {
    CoreToolKind.READ -> ToolKind.READ
    CoreToolKind.WRITE -> ToolKind.WRITE
  }
