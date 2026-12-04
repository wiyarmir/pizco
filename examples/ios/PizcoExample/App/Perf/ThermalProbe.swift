#if PERF

  import Foundation

  /// The thermal gate's probe on iOS (P-14): a launch with `-pizco.thermalProbe` writes
  /// `Documents/thermal.json`, `{"at":…,"nonce":…,"state":"nominal|fair|serious|critical"}`, from
  /// `ProcessInfo.thermalState` at that moment, and exits. It never runs a measured case, and
  /// `examples/ios/perf.sh` launches it afresh on every poll of the gate, so no answer is ever
  /// reused. `nonce` is the launch's `-pizco.perfNonce`, which is how perf.sh tells this launch's
  /// file from one an earlier launch left behind.
  enum ThermalProbe {
    static let argument = "-pizco.thermalProbe"

    struct Reading: Encodable {
      let state: String
      /// Milliseconds since the Unix epoch, on the phone's clock.
      let at: Int64
      let nonce: String?
    }

    /// The thermal state now, by the name `ProcessInfo.ThermalState` gives it.
    static func current() -> String {
      switch ProcessInfo.processInfo.thermalState {
      case .nominal: return "nominal"
      case .fair: return "fair"
      case .serious: return "serious"
      case .critical: return "critical"
      @unknown default: return "unknown"
      }
    }

    static func write(nonce: String?) throws {
      let reading = Reading(
        state: current(), at: Int64(Date().timeIntervalSince1970 * 1_000), nonce: nonce)
      try PerfFiles.write(reading, to: PerfFiles.thermal)
    }
  }

#endif
