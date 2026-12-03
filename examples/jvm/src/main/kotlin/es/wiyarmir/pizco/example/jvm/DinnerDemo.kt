package es.wiyarmir.pizco.example.jvm

import es.wiyarmir.pizco.SessionId
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerPolicy
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SaveMode
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.model.ModelAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatAdapter
import es.wiyarmir.pizco.model.http.OpenAiChatConfig
import es.wiyarmir.pizco.model.http.replay.Fixture
import es.wiyarmir.pizco.model.http.replay.FixtureJson
import es.wiyarmir.pizco.model.http.replay.FixtureReplayEngine
import es.wiyarmir.pizco.runtime.RunResult
import es.wiyarmir.pizco.runtime.Session
import es.wiyarmir.pizco.runtime.SessionConfig
import es.wiyarmir.pizco.session.InMemorySessionStore
import es.wiyarmir.pizco.tool.Tool
import io.ktor.client.HttpClient
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

/** The dinner session every mode of this example builds: scripted, recorded and replayed. */
object DinnerDemo {
  const val USER_MESSAGE: String =
    "Plan two quick vegetarian dinners for two and save them as plan-1."
  const val FIXTURE_NAME: String = "dinner-save-plan"
  const val FIXTURE_RESOURCE: String = "fixtures/$FIXTURE_NAME.json"

  /** The recorded server: no network is ever reached, the replay engine answers every request. */
  val config: OpenAiChatConfig =
    OpenAiChatConfig(baseUrl = "http://fixture.invalid/v1", model = "fixture-model")

  private val identity =
    object : ToolDecorator {
      override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> = tool
    }

  fun session(
    adapter: ModelAdapter,
    service: DinnerService,
    decorator: ToolDecorator = identity,
    deduplicateWrites: Boolean = true,
  ): Session =
    Session(
      SessionId("dinner-1"),
      SessionConfig(
        adapter = adapter,
        tools = DinnerTools.registry(service, EpochClock { 0L }, decorator),
        instructions = DinnerInstructions.SYSTEM,
        policy = DinnerPolicy(SaveMode.ALLOW),
        store = InMemorySessionStore(),
        deduplicateWrites = deduplicateWrites,
      ),
    )

  /** The committed fixture, read from the application classpath. */
  fun loadFixture(): Fixture {
    val resource =
      DinnerDemo::class.java.classLoader.getResource(FIXTURE_RESOURCE)
        ?: error("$FIXTURE_RESOURCE is not on the classpath")
    return FixtureJson.decodeFromString(Fixture.serializer(), resource.readText())
  }
}

/** Replays the committed fixture through the HTTP adapter and prints what the session saved. */
fun main(): Unit = runBlocking {
  val fixture = DinnerDemo.loadFixture()
  val engine = FixtureReplayEngine(fixture)
  val repository = InMemoryPlanRepository()
  val result =
    HttpClient(engine).use { client ->
      DinnerDemo.session(
          OpenAiChatAdapter(client, DinnerDemo.config),
          DinnerService(RecipeCatalogues.V1, repository),
        )
        .send(DinnerDemo.USER_MESSAGE)
    }
  if (
    result !is RunResult.Completed ||
      engine.violations.isNotEmpty() ||
      engine.consumed != fixture.interactions.size
  ) {
    System.err.println(
      "replay failed: $result, ${engine.consumed} of ${fixture.interactions.size} interactions served"
    )
    engine.violations.forEach { System.err.println(it) }
    exitProcess(1)
  }
  val plans = repository.list().joinToString { it.planId }
  println("saved $plans, ledger ${repository.ledger().size}")
}
