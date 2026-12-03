package es.wiyarmir.pizco.example.jvm

import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.replay.FixtureReplayEngine
import es.wiyarmir.pizco.runtime.RunResult
import io.ktor.client.HttpClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class DinnerReplayTest {

  @Test
  fun savesOnePlanFromTheCommittedFixture(): Unit = runBlocking {
    val fixture = DinnerDemo.loadFixture()
    val engine = FixtureReplayEngine(fixture)
    val repository = InMemoryPlanRepository()
    val counting = CountingDecorator()

    val result =
      HttpClient(engine).use { client ->
        DinnerDemo.session(
            OpenAiChatAdapter(client, DinnerDemo.config),
            DinnerService(RecipeCatalogues.V1, repository),
            counting,
          )
          .send(DinnerDemo.USER_MESSAGE)
      }

    assertIs<RunResult.Completed>(result)
    assertTrue(engine.violations.isEmpty(), engine.violations.joinToString("\n"))
    assertEquals(fixture.interactions.size, engine.consumed)
    assertEquals(1, repository.ledger().size)
    assertEquals(1, counting.counts[DinnerToolNames.SAVE_PLAN])
  }
}
