package es.wiyarmir.pizca

import arrow.core.Either
import arrow.core.left
import arrow.core.raise.context.either
import arrow.core.right
import kotlin.test.Test
import kotlin.test.assertEquals

class ArrowSmokeTest {
    @Test
    fun raisesOnNonPositive() {
        val result: Either<String, Int> = either { ArrowSmoke.positive(-1) }
        assertEquals("not positive: -1".left(), result)
    }

    @Test
    fun returnsValueWhenPositive() {
        val result: Either<String, Int> = either { ArrowSmoke.positive(2) }
        assertEquals(2.right(), result)
    }
}
