import SwiftUI

/// The minimal SwiftUI example (design §4.3): a shopping list, an `add_item` tool keyed by
/// `request_id`, a confirmation policy, an app-owned file session store, the durable list and
/// ledger, settings for the adapter, and a recovery control that resolves from the ledger.
///
/// The debug build additionally honours the four launch arguments the XCUITest death cases drive
/// it with. The release build compiles none of that: `TestLaunch`, `DeathGates` and the scripted
/// adapter are all inside `#if DEBUG`.
@main
struct PizcoExampleApp: App {
  @StateObject private var model: SessionModel

  init() {
    _model = StateObject(wrappedValue: SessionModel(deps: PizcoExampleApp.deps()))
  }

  var body: some Scene {
    WindowGroup {
      SessionView(model: model)
    }
  }

  @MainActor
  private static func deps() -> SessionDeps {
    #if DEBUG
      // Answers `-pizco.checksum <path>` and exits; nothing below runs in that launch.
      ChecksumLaunch.runIfRequested(ProcessInfo.processInfo.arguments)
      do {
        if let configuration = try TestLaunch.parse(ProcessInfo.processInfo.arguments) {
          // Once, before anything opens the namespace, and only when the launch asked (R-189).
          TestLaunch.prepareNamespace(configuration)
          return TestLaunch.deps(configuration)
        }
      } catch {
        // A debug build that ignored a malformed test launch would run against the app's real
        // storage and quietly answer a different question from the one the test asked.
        fatalError("\(error)")
      }
    #endif
    return SessionDeps(storeDir: SessionModel.defaultStorageDirectory())
  }
}
