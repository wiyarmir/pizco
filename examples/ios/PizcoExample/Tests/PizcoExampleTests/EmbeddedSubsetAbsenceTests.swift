import XCTest

/// The embedded device subset is **not** part of this scheme, and this is where that is said out
/// loud.
///
/// `EmbeddedLiveTests` lives in `PizcoExampleDeviceTests`, hosted by the app target that links
/// `PizcoLlama`. The pinned llama.cpp XCFramework has no iOS Simulator slice (R-152), so that
/// target cannot be built here at all — there is no suite to gate on an environment variable and
/// report as skipped, the way the Android twin does. A simulator run that said nothing about it
/// would look like a run in which the embedded evidence simply passed.
///
/// So this case skips, every time, with the reason. It is the visible skip the simulator run is
/// entitled to, and it never becomes a pass.
final class EmbeddedSubsetAbsenceTests: XCTestCase {

  func testTheEmbeddedSubsetDoesNotRunOnTheSimulator() throws {
    let reason =
      "the embedded device subset is EmbeddedLiveTests in the PizcoExampleDeviceTests target, "
      + "which links PizcoLlama and therefore cannot build for the iOS Simulator (R-152/R-191). "
      + "It runs only from examples/ios/device.sh against the iPhone, with "
      + "TEST_RUNNER_PIZCO_EMBEDDED_MODEL set."
    print("SKIPPED EmbeddedSubsetAbsenceTests: \(reason)")
    throw XCTSkip(reason)
  }
}
