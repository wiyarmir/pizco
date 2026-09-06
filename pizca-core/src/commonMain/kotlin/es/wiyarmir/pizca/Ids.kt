package es.wiyarmir.pizca

import kotlin.jvm.JvmInline
import kotlin.random.Random
import kotlinx.serialization.Serializable

@Serializable
@JvmInline
public value class SessionId(public val value: String)

@Serializable
@JvmInline
public value class RunId(public val value: String)

@Serializable
@JvmInline
public value class ActionId(public val value: String)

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
