import Foundation

//
//  DeviceScenario.swift — one of the four shared scenarios, loaded **verbatim** from
//  `evaluation/device-scenarios` (design §6.3).
//
//  The files are bundled by a folder reference in `project.yml` that points straight at the
//  repository's own directory: there is no copy of them under `examples/ios`, so the two suites
//  cannot run different scenarios. `README.md` beside those files is the authority for the shape.
//

struct DeviceScenario: Decodable, Sendable {
  static let format = 1

  let id: String
  let format: Int
  let description: String
  let prompt: String
  let expectedOutcome: ExpectedOutcome
  let confirmation: ConfirmationAnswer?
  let store: StorePredicates
  let cancellation: CancellationTrigger?

  enum ExpectedOutcome: String, Decodable, Sendable {
    case completed
    case awaitingInput = "awaiting_input"
    case cancelled
  }

  enum ConfirmationAnswer: String, Decodable, Sendable {
    case approve
    case reject
  }

  struct StorePredicates: Decodable, Sendable {
    let itemsPresent: [ExpectedItem]
    let itemsAbsent: [String]
    let ledgerLength: Int
  }

  struct ExpectedItem: Decodable, Sendable {
    let name: String
    let quantity: Int
  }

  struct CancellationTrigger: Decodable, Sendable {
    static let afterFirstNativeToken = "after_first_native_token"
    let trigger: String
    let boundMillis: Int64
  }

  /// Every scenario in `directory`, by file name. Decoding is strict about the fields it knows and
  /// refuses a file whose `format` is not this one: a scenario this app does not understand is a
  /// scenario it must not claim to have run.
  static func load(from directory: URL) throws -> [DeviceScenario] {
    let names = try FileManager.default.contentsOfDirectory(atPath: directory.path)
      .filter { $0.hasSuffix(".json") && !$0.hasSuffix(".schema.json") }
      .sorted()
    let decoder = JSONDecoder()
    return try names.map { name in
      let data = try Data(contentsOf: directory.appendingPathComponent(name))
      let scenario = try decoder.decode(DeviceScenario.self, from: data)
      guard scenario.format == DeviceScenario.format else {
        throw ScenarioError("\(name) declares format \(scenario.format), expected \(format)")
      }
      return scenario
    }
  }
}

struct ScenarioError: Error, CustomStringConvertible {
  let message: String
  init(_ message: String) { self.message = message }
  var description: String { message }
}

/// The bundled copy of `evaluation/device-scenarios`, as a folder reference.
func bundledScenariosDirectory(in bundle: Bundle) throws -> URL {
  guard let url = bundle.url(forResource: "device-scenarios", withExtension: nil) else {
    throw ScenarioError("device-scenarios is not in \(bundle.bundleURL.lastPathComponent)")
  }
  return url
}
