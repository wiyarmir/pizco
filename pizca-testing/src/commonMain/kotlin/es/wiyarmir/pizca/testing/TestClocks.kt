package es.wiyarmir.pizca.testing

import es.wiyarmir.pizca.budget.EpochClock
import kotlin.time.Duration

public class FakeEpochClock(public var nowMillis: Long = 1_000_000L) : EpochClock {
    override fun nowMillis(): Long = nowMillis

    public fun advance(d: Duration) {
        nowMillis += d.inWholeMilliseconds
    }
}
