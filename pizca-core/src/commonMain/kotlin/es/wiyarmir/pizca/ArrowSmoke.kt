package es.wiyarmir.pizca

import arrow.core.raise.Raise
import arrow.core.raise.context.ensure

internal object ArrowSmoke {
    context(_: Raise<String>)
    fun positive(n: Int): Int {
        ensure(n > 0) { "not positive: $n" }
        return n
    }
}
