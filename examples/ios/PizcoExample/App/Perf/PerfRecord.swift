#if PERF

  import Foundation

  //
  //  PerfRecord.swift — one performance record and where the Perf build writes what it produces
  //  (P-14). Compiled only into the `Perf` configuration.
  //

  /// One performance record: one case, measured once, in one fresh process.
  ///
  /// `examples/ios/perf.sh` starts every record's process with its own
  /// `devicectl device process launch --terminate-existing`, so `pid` differs between records and
  /// `examples/perf/perf_summary.py` refuses a case whose eleven records do not carry eleven pids.
  /// The field names are the Android `PerfRecord`'s; the metric keys are the ones
  /// `docs/evidence/README.md` maps to its terms, and the runtime ones carry the `bridged` prefix
  /// because they include the Apple facade and the Swift bridge.
  struct PerfRecord: Encodable, Sendable {
    let `case`: String
    var platform = "ios"
    let device: String
    let os: String
    var build = "Perf (Release)"
    let `repeat`: Int
    let warmUp: Bool
    let pid: Int32
    let thermalAtStart: String
    let thermalAtEnd: String
    let metrics: [String: Double]
    let labels: [String: String]
  }

  /// What a measured launch that failed leaves instead of a record: perf.sh copies it into the run's
  /// `failed/` and stops. The figures observed before the failure are kept for diagnosis and never
  /// summarised.
  struct PerfErrorReport: Encodable, Sendable {
    let `case`: String
    let `repeat`: Int
    let nonce: String?
    let error: String
    let metrics: [String: Double]
    let labels: [String: String]
  }

  /// The files a perf launch writes, all under the app's `Documents`, which is where
  /// `devicectl device copy from --domain-type appDataContainer` reads them.
  enum PerfFiles {
    static var documents: URL {
      FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    }

    static var directory: URL { documents.appendingPathComponent("perf", isDirectory: true) }

    static func record(_ name: String, _ index: Int) -> URL {
      directory.appendingPathComponent("\(name)-\(index).json")
    }

    static func error(_ name: String, _ index: Int) -> URL {
      directory.appendingPathComponent("\(name)-\(index).error.json")
    }

    static var verifyModel: URL { directory.appendingPathComponent("verify-model.json") }

    static var thermal: URL { documents.appendingPathComponent("thermal.json") }

    /// Compact, key-sorted JSON on one line, replaced atomically: a reader never sees half a file,
    /// and perf.sh matches `"nonce":"<nonce>"` and `"state":"<state>"` literally.
    static func write<Value: Encodable>(_ value: Value, to url: URL) throws {
      try FileManager.default.createDirectory(
        at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
      let encoder = JSONEncoder()
      encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
      try encoder.encode(value).write(to: url, options: .atomic)
    }
  }

  /// The device and OS a record names: the model identifier (for example `iPhone14,4`) and the OS
  /// version string, both as the process sees them.
  enum DeviceInfo {
    static var machine: String {
      var info = utsname()
      uname(&info)
      return withUnsafeBytes(of: info.machine) { bytes in
        String(decoding: bytes.prefix { $0 != 0 }, as: UTF8.self)
      }
    }

    static var os: String { "iOS \(ProcessInfo.processInfo.operatingSystemVersionString)" }
  }

#endif
