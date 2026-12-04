import SwiftUI

/// The size probes' one entry point, shared by `SizeProbeBare` and `SizeProbePizco` (P-15). It
/// calls `reach()`, which the bare target defines as nothing and the Pizco target defines as the
/// runtime a host reaches.
@main
struct Probe: App {
  var body: some Scene {
    WindowGroup {
      Text("Pizco size probe").task { await reach() }
    }
  }
}
