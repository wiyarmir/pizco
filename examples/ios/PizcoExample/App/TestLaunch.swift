#if DEBUG

  import CryptoKit
  import Foundation
  import PizcoScripted
  import PizcoSwift

  //
  //  TestLaunch.swift — the debug-only test configuration of the example app (design §4.3).
  //
  //  A launch carrying `-pizco.script` puts the app under a script instead of a model, in a
  //  storage namespace of the launcher's choosing, optionally suspended at one of the two death
  //  gates. That is the whole surface the XCUITest process-death cases (design §5) have: they run
  //  in their own process, terminate this one, and can configure the app only through
  //  `XCUIApplication.launchArguments` and read it only through the screen.
  //
  //  Everything here is inside `#if DEBUG`. The release build compiles no script, no gate, no
  //  process-instance token and no namespace.
  //
  //  ## The namespace
  //
  //  `storeDir` becomes `<Application Support>/pizco/ns/<storage>`, which holds this case's
  //  session store and shopping list document. A relaunch **never** clears it: the death test
  //  relaunches over the same namespace precisely to see what survived. Only the first launch of a
  //  case carries `-pizco.freshNamespace`, which clears it once, before anything is opened — the
  //  XCUITest process cannot reach the app's container itself, so the app is the only thing that
  //  can make a case start clean (R-189).
  //

  enum TestLaunch {

    static let argumentScript = "-pizco.script"
    static let argumentCase = "-pizco.case"
    static let argumentGate = "-pizco.gate"
    static let argumentStorage = "-pizco.storage"
    /// A bare flag: clear this namespace once, at launch, before anything reads it.
    static let argumentFreshNamespace = "-pizco.freshNamespace"

    /// What the scripted model does. The test never picks these values; they are pinned here.
    static let itemName = "milk"

    /// Above `ShoppingPolicy`'s confirmation threshold of 10, so the write goes through a real
    /// pending confirmation — design §5 step 2 confirms it through the UI before the gate.
    static let quantity = 12

    /// The one intended addition every script in a case names. `call-same-request-id` reuses it on
    /// purpose: that is what makes step 6 a retry of the *same* operation rather than a second one.
    static let requestId = "death-request"

    /// The operation key `AddItemTool` mints for `requestId` (R-128).
    static var operationKey: String { addItemOperationKey(requestId: requestId) }

    enum Script: String, CaseIterable {
      /// One `add_item` call for `requestId`, then a final answer.
      case callThenRespond = "call-then-respond"
      /// Text only: the relaunch script, which must not touch the list.
      case respondOnly = "respond-only"
      /// The retry: the same `add_item` call with the same `requestId`, then a final answer.
      case callSameRequestId = "call-same-request-id"
    }

    /// Where the tool suspends for ever, so the process can be terminated at a known point.
    enum Gate: String, CaseIterable {
      /// Before the domain effect, after core has persisted the unresolved WRITE record (R-176).
      case A
      /// After the item and its ledger entry are committed, before the tool returns success.
      case B
    }

    struct Configuration: Equatable {
      let script: Script
      let caseName: String
      let gate: Gate?
      let storage: String
      let freshNamespace: Bool
    }

    struct LaunchError: Error, Equatable, CustomStringConvertible {
      let message: String
      var description: String { message }
    }

    /// The configuration a launch's arguments name, or nil when they carry no `-pizco.script` and
    /// the app must run exactly as it ships.
    ///
    /// Every other malformed input throws: a debug build that silently ignored an unknown script
    /// or a missing namespace would run against the app's *real* storage and quietly answer a
    /// different question from the one the test asked.
    static func parse(_ arguments: [String]) throws -> Configuration? {
      func value(_ flag: String) -> String? {
        guard let index = arguments.firstIndex(of: flag), index + 1 < arguments.count else {
          return nil
        }
        let next = arguments[index + 1]
        return next.isEmpty ? nil : next
      }
      guard let scriptName = value(argumentScript) else { return nil }
      guard let script = Script(rawValue: scriptName) else {
        throw LaunchError(
          message:
            "\(argumentScript)=\(scriptName) is not one of "
            + Script.allCases.map(\.rawValue).joined(separator: ", "))
      }
      guard let caseName = value(argumentCase) else {
        throw LaunchError(message: "\(argumentScript) needs \(argumentCase)")
      }
      guard let storage = value(argumentStorage) else {
        throw LaunchError(message: "\(argumentScript) needs \(argumentStorage)")
      }
      guard storage.allSatisfy({ $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" }) else {
        throw LaunchError(
          message:
            "\(argumentStorage)=\(storage) must be one path segment of letters, digits, '-' "
            + "and '_'")
      }
      var gate: Gate?
      if let gateName = value(argumentGate) {
        guard let parsed = Gate(rawValue: gateName) else {
          throw LaunchError(
            message:
              "\(argumentGate)=\(gateName) is not one of "
              + Gate.allCases.map(\.rawValue).joined(separator: ", "))
        }
        gate = parsed
      }
      return Configuration(
        script: script,
        caseName: caseName,
        gate: gate,
        storage: storage,
        freshNamespace: arguments.contains(argumentFreshNamespace)
      )
    }

    /// How the `launch.config` node is spelled, in the launcher's terms and the app's alike.
    static func describe(_ configuration: Configuration) -> String {
      "\(configuration.script.rawValue)/\(configuration.caseName)/"
        + "\(configuration.gate?.rawValue ?? "none")/\(configuration.storage)"
    }

    /// The storage namespace `configuration` runs in. Created on demand.
    static func storeDir(_ configuration: Configuration) -> URL {
      SessionModel.defaultStorageDirectory()
        .appendingPathComponent("ns", isDirectory: true)
        .appendingPathComponent(configuration.storage, isDirectory: true)
    }

    /// Clears the namespace, and only when the launch asked for it. Called once, before the model
    /// is built, so nothing has read the files it removes.
    static func prepareNamespace(_ configuration: Configuration) {
      guard configuration.freshNamespace else { return }
      try? FileManager.default.removeItem(at: storeDir(configuration))
    }

    /// The scripted turns `script` plays, in order.
    static func steps(_ script: Script) -> [ScriptedStep] {
      let call = ScriptedStep.respond(
        text: "",
        calls: [
          ModelAction(
            id: "action-\(requestId)",
            toolName: "add_item",
            arguments: .object([
              "name": .string(itemName),
              "quantity": .integer(Int64(quantity)),
              "request_id": .string(requestId),
            ]))
        ])
      switch script {
      case .callThenRespond:
        return [call, .respond(text: "added \(itemName)")]
      case .respondOnly:
        return [.respond(text: "nothing to do")]
      case .callSameRequestId:
        return [call, .respond(text: "added \(itemName) again")]
      }
    }

    /// The dependencies the app runs with under `configuration`: the scripted adapter in place of
    /// a model, the namespace in place of the app's own directory, and the gate's hooks in place of
    /// `NoHooks`. Everything else — the repository, the store, the registry, the policy, the
    /// session — is the app's own.
    @MainActor
    static func deps(_ configuration: Configuration) -> SessionDeps {
      DeathGates.shared.reset(configuration)
      let scripted = ScriptedAdapter(steps(configuration.script))
      let counted = CountingAdapter(scripted)
      return SessionDeps(
        storeDir: storeDir(configuration),
        adapterConfiguration: .none,
        adapterFactory: { _ in
          AdapterHandle(
            adapter: ModelAdapter.host(counted, identity: "scripted"),
            identity: "scripted",
            close: {})
        },
        toolHooks: DeathGates.shared.hooks(configuration)
      )
    }
  }

  /// The debug-only checksum launch: `-pizco.checksum <path>` prints the SHA-256 of a file in the
  /// app's container and exits, and nothing else about the app runs.
  ///
  /// It exists because the model reaches the phone through `xcrun devicectl device copy to`, which
  /// reports no digest, and nothing on the host can read inside the container. The app is the only
  /// thing that can answer "is the file that arrived the file `pinned.properties` names", so
  /// `device.sh` asks it, on the device, before any suite runs.
  enum ChecksumLaunch {
    static let argument = "-pizco.checksum"

    /// The line `device.sh` greps for.
    static let prefix = "pizco.checksum"

    /// Prints and exits when the launch asked for a checksum; returns otherwise.
    static func runIfRequested(_ arguments: [String]) {
      guard let index = arguments.firstIndex(of: argument), index + 1 < arguments.count else {
        return
      }
      let path = resolveContainerPath(arguments[index + 1])
      if let digest = sha256(ofFileAt: path) {
        print("\(prefix) \(digest) \(path)")
      } else {
        print("\(prefix) unreadable \(path)")
      }
      // Flushed before exiting: `devicectl … --console` reads this process's stdout.
      fflush(stdout)
      exit(0)
    }

    /// Streamed in chunks: the pinned GGUF is about a gigabyte and must not be read into memory.
    private static func sha256(ofFileAt path: String) -> String? {
      guard let handle = FileHandle(forReadingAtPath: path) else { return nil }
      defer { try? handle.close() }
      var hasher = SHA256()
      while true {
        do {
          let read = try autoreleasepool {
            guard let chunk = try handle.read(upToCount: 1 << 20), !chunk.isEmpty else {
              return false
            }
            hasher.update(data: chunk)
            return true
          }
          if !read { break }
        } catch {
          return nil
        }
      }
      return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
  }

  /// Counts every request the facade hands the script, live, so the death test can read the count
  /// off the screen. Design §5 step 5 asserts it stays 0 across the refused send, which is how
  /// "core refused before generating" is proved rather than assumed.
  final class CountingAdapter: PizcoModelAdapter {
    private let inner: ScriptedAdapter

    init(_ inner: ScriptedAdapter) { self.inner = inner }

    func generate(_ request: HostModelRequest, emitter: any Emitter) async {
      await MainActor.run { DeathGates.shared.recordRequest() }
      await inner.generate(request, emitter: emitter)
    }
  }

#endif
