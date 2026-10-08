package es.wiyarmir.pizco.examples.dinner

import kotlin.test.Test
import kotlinx.coroutines.test.runTest

class InMemoryPlanRepositoryReplayTest {
  @Test
  fun sameKeyIdenticalOpReplays() = runTest {
    PlanRepositoryReplayContract.sameKeyIdenticalOpReplays(InMemoryPlanRepository())
  }

  @Test
  fun sameKeyDifferentOpIsRejected() = runTest {
    PlanRepositoryReplayContract.sameKeyDifferentOpIsRejected(InMemoryPlanRepository())
  }

  @Test
  fun nullKeyNeverReplays() = runTest {
    PlanRepositoryReplayContract.nullKeyNeverReplays(InMemoryPlanRepository())
  }

  @Test
  fun concurrentSameKeyCommitsWriteOnce() = runTest {
    PlanRepositoryReplayContract.concurrentSameKeyCommitsWriteOnce(InMemoryPlanRepository())
  }

  @Test
  fun keyReplayWinsOverStaleRevision() = runTest {
    PlanRepositoryReplayContract.keyReplayWinsOverStaleRevision(InMemoryPlanRepository())
  }
}
