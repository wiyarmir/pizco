package es.wiyarmir.pizco.example.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import es.wiyarmir.pizco.example.session.SessionOwner

/**
 * Extra content [SessionScreen] draws at the bottom of the screen. **Null in the app, always.**
 *
 * The debug test configuration (`src/debug`, design §4.2) needs two nodes in the composition that
 * the app itself has no reason to draw: the gate readiness node the death test waits for, and the
 * process instance token that proves a relaunch is a new process. Neither can live in `src/debug`
 * alone — the composition is built here, in `src/main`, and a debug source set cannot reach into it
 * — and neither belongs in the app's own UI.
 *
 * This is the same shape, and the same trade, as `SessionOwner.Factory.depsOverride` (R-123): one
 * nullable static in shipped code, written only by code the release build does not compile, so the
 * release build draws nothing extra and carries no gate. The alternative — moving the whole screen
 * into a variant-aware source set, or shipping a debug-only activity the test would have to launch
 * instead of `MainActivity` — is more machinery for the same one seam, and the second would stop
 * the test from driving the real app.
 */
object TestOverlay {
  /**
   * Given the owner the screen is drawing, because some of what the death test must read — the
   * `RunEvent`s core emitted, above all `ActionDeduplicated` — exists nowhere else: an outside
   * process sees the screen and the app's files, and events are in neither.
   */
  @Volatile var content: (@Composable (SessionOwner) -> Unit)? = null

  /**
   * Applied by [MainActivity] to [SessionScreen]'s root. `Modifier` in the app, always; the debug
   * configuration sets `testTagsAsResourceId` here, because a black-box driver sees resource ids
   * and not Compose test tags, and that flag has to sit on an ancestor of every tagged node.
   */
  @Volatile var rootModifier: Modifier = Modifier
}
