package es.wiyarmir.pizco.example.remote

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/** The scripted dinner cases on the device, against the artifacts this build resolved. */
@RunWith(AndroidJUnit4::class)
class RemoteDinnerTest {

  @Test
  fun savesOnePlanThroughTheScriptedModel() = runTest {
    RemoteDinnerScenarios.savesOnePlanThroughTheScriptedModel()
  }

  @Test fun aReplayedSaveWritesOnce() = runTest { RemoteDinnerScenarios.aReplayedSaveWritesOnce() }
}
