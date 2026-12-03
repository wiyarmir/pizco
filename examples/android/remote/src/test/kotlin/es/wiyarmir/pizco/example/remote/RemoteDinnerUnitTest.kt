package es.wiyarmir.pizco.example.remote

import kotlin.test.Test
import kotlinx.coroutines.test.runTest

/**
 * The first scripted dinner case on the JVM unit-test classpath (the Android artifacts' JVM view).
 */
class RemoteDinnerUnitTest {

  @Test
  fun savesOnePlanThroughTheScriptedModel() = runTest {
    RemoteDinnerScenarios.savesOnePlanThroughTheScriptedModel()
  }
}
