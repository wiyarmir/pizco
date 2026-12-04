package es.wiyarmir.pizco.sizeprobe

import android.app.Activity
import android.os.Bundle

/**
 * The size probes' one entry point, shared by both flavors (P-15). It hands its intent to `reach`,
 * which the `bare` flavor defines as nothing and the `pizco` flavor defines as the runtime a host
 * reaches.
 */
class Probe : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    reach(intent)
  }
}
