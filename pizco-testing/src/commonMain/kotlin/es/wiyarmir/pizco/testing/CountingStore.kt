package es.wiyarmir.pizco.testing

import arrow.core.getOrElse
import arrow.core.raise.Raise
import arrow.core.raise.either
import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.session.SessionState
import es.wiyarmir.pizco.session.SessionStore
import es.wiyarmir.pizco.session.StoreFailure
import es.wiyarmir.pizco.session.Versioned

/**
 * Counts loads, attempted and acknowledged persists, refuses the next persist on demand with a
 * recognisable `StoreFailure.Io("fixture:<slot>")`, and exposes the delegate's durable state
 * directly so a test can tell what was written from what the engine was told. Composable under
 * [BarrierStore]. Assumes the single-threaded `runTest` dispatcher.
 */
public class CountingStore(private val delegate: SessionStore) : SessionStore {
  private var pendingRefusal: String? = null
  private val _refusals = mutableListOf<String>()

  /** Calls to [load]; [durable] is not counted. */
  public var loadCount: Int = 0
    private set

  /** Calls to [compareAndSet], whether refused, failed or acknowledged. */
  public var casCalls: Int = 0
    private set

  public var persistCount: Int = 0
    private set

  public var lastAcknowledgedRevision: Long? = null
    private set

  public val refusals: List<String>
    get() = _refusals

  public fun refuseNext(slotId: String) {
    pendingRefusal = slotId
  }

  /**
   * The delegate's current durable state, bypassing the refusal, the counts, and any barrier
   * wrapped above this store. Null only when the delegate holds nothing; a genuine load failure
   * throws rather than reading as absent.
   */
  public suspend fun durable(id: SessionId): Versioned<SessionState>? = either {
    delegate.load(id)
  }
    .getOrElse { error("durable read failed: $it") }

  context(_: Raise<StoreFailure>)
  override suspend fun load(id: SessionId): Versioned<SessionState>? {
    loadCount += 1
    return delegate.load(id)
  }

  context(raise: Raise<StoreFailure>)
  override suspend fun compareAndSet(
    id: SessionId,
    expectedRevision: Long?,
    state: SessionState,
  ): Long {
    casCalls += 1
    pendingRefusal?.let { slot ->
      pendingRefusal = null
      _refusals += slot
      raise.raise(StoreFailure.Io("fixture:$slot"))
    }
    val result = delegate.compareAndSet(id, expectedRevision, state)
    persistCount += 1
    lastAcknowledgedRevision = result
    return result
  }
}
