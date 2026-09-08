package es.wiyarmir.pizco

import kotlin.jvm.JvmInline
import kotlin.random.Random
import kotlinx.serialization.Serializable

@Serializable @JvmInline public value class SessionId(public val value: String)

@Serializable @JvmInline public value class RunId(public val value: String)

@Serializable @JvmInline public value class ActionId(public val value: String)

/**
 * Runtime-owned durable identity for an [es.wiyarmir.pizco.session.ActionRecord], distinct from the
 * model-provided [ActionId]: generated once (`config.idGenerator.next()`) when the record is first
 * built and never changes, so it scopes approvals, recovery resolutions and reconciliation
 * unambiguously even across runs and provider id reuse (R-42).
 */
@Serializable @JvmInline public value class ActionKey(public val value: String)

public fun interface IdGenerator {
  public fun next(): String
}

/** Generates 32 lowercase hex characters (128 random bits) per id. */
public class RandomIdGenerator(private val random: Random = Random.Default) : IdGenerator {
  override fun next(): String = buildString { repeat(32) { append(HEX[random.nextInt(16)]) } }

  private companion object {
    const val HEX = "0123456789abcdef"
  }
}
