package es.wiyarmir.pizco.example.testing

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import es.wiyarmir.pizco.example.session.SessionOwner
import es.wiyarmir.pizco.example.ui.TestOverlay

/**
 * The debug build's `Application`, named by `src/debug/AndroidManifest.xml` and compiled into no
 * other build type.
 *
 * It does three things and nothing else:
 * 1. mints this process's [ProcessInstance] token;
 * 2. installs the death test's nodes into the screen through [TestOverlay], and with them
 *    `testTagsAsResourceId`, so UI Automator — which sees resource ids, not Compose test tags — can
 *    find them from another process;
 * 3. when, and only when, a launch intent carries `pizco.script`, installs the matching
 *    [SessionOwner.Deps] through the seam `MainActivity` already builds its owner from (R-123).
 *
 * The third is in `onActivityPreCreated` because that is the last moment before `onCreate` builds
 * the owner, and the *intent* — which carries the configuration — belongs to the activity, not to
 * the application. An intent without `pizco.script` leaves the seam untouched, so the app launches
 * exactly as it ships and the instrumented suites that install the seam themselves are unaffected.
 */
class DebugApplication : Application() {

  override fun onCreate() {
    super.onCreate()
    ProcessInstance.mint()
    TestOverlay.content = { owner -> DeathTestNodes(owner) }
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    run { TestOverlay.rootModifier = Modifier.semantics { testTagsAsResourceId = true } }
    registerActivityLifecycleCallbacks(TestLaunchInstaller)
  }

  /**
   * `onActivityPreCreated` arrived in API 29 and this app's `minSdk` is 26, so on an older debug
   * build the callback is simply never delivered and the launch extras are ignored. The death test
   * and the managed emulator run on API 34; nothing else reads these extras.
   */
  private object TestLaunchInstaller : ActivityLifecycleCallbacks {
    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
      val configuration = TestLaunch.parse(activity.intent?.extras) ?: return
      SessionOwner.Factory.depsOverride = { context -> TestLaunch.deps(context, configuration) }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityStarted(activity: Activity) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
  }
}
