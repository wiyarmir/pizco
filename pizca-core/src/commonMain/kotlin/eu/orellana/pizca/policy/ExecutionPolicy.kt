package eu.orellana.pizca.policy

import eu.orellana.pizca.ActionId
import eu.orellana.pizca.RunId
import eu.orellana.pizca.SessionId
import kotlin.time.Duration
import kotlinx.serialization.json.JsonObject

public data class PolicyContext(val sessionId: SessionId, val runId: RunId, val turn: Int)

public data class ValidatedAction(
    val actionId: ActionId,
    val toolName: String,
    val toolVersion: Int,
    val arguments: JsonObject,
    val input: Any?,
)

public sealed interface PolicyDecision {
    public data object Allow : PolicyDecision

    public data class Deny(val reason: String) : PolicyDecision

    public data class RequireConfirmation(val prompt: String, val ttl: Duration? = null) : PolicyDecision
}

public interface ExecutionPolicy {
    /** Called at the start of every turn. Result is intersected with the registry. */
    public suspend fun allowedTools(context: PolicyContext, registered: Set<String>): Set<String> = registered

    /** Called immediately before execution and again on confirmation resume. */
    public suspend fun decide(action: ValidatedAction, context: PolicyContext): PolicyDecision = PolicyDecision.Allow
}

public object AllowAllPolicy : ExecutionPolicy
