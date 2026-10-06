// One test per candidate GGUF. `run.sh` gives each its own `xcodebuild test-without-building`
// invocation, so each candidate's load timing and footprint are measured in a process that has not
// loaded a model before — that is what "fresh-process" means in the log.
//
// Models are read from `PIZCO_SPIKE_MODELS` when it is set, and otherwise from the host app's
// `Documents/` on iOS, where `run.sh` copies them with `devicectl device copy to`. On macOS the
// default is `~/models`: `xcodebuild` does not forward the shell's environment into the test host,
// so a default beats env plumbing through the scheme for a spike.
// A candidate whose file is absent is skipped rather than failed: which candidates were present is
// itself recorded in the log.
import LlamaSpikeKit
import XCTest

#if canImport(UIKit)
    import UIKit
#endif

final class SpikeTests: XCTestCase {
    func testQwen3_1_7B_Q4_K_M() throws { try runCandidate("Qwen3-1.7B-Q4_K_M.gguf") }

    func testQwen3_1_7B_Q6_K() throws { try runCandidate("Qwen3-1.7B-Q6_K.gguf") }

    /// The upper-bound experiment: a 4B model on a 4 GB device. It runs like the others and the log
    /// records what happened, including the process being killed.
    func testQwen3_4B_Q4_K_M() throws { try runCandidate("Qwen3-4B-Q4_K_M.gguf") }

    private func runCandidate(_ fileName: String) throws {
        let directory = Self.modelsDirectory()
        let model = directory.appendingPathComponent(fileName)
        guard FileManager.default.fileExists(atPath: model.path) else {
            throw XCTSkip("no \(fileName) in \(directory.path)")
        }

        let log = SpikeLog()
        log.line("host=\(Self.hostDescription())")
        log.line("models-directory=\(directory.path)")
        Spike.run(modelPath: model.path, label: fileName, log: log)

        // iOS: the app container, which run.sh pulls off the device. macOS: next to the models,
        // so nothing is written into the user's own Documents folder.
        let destination = Self.logDirectory().appendingPathComponent("spike-\(fileName).log")
        try log.write(to: destination)
        XCTAssertTrue(log.text.contains("RESULT=completed"), "the spike did not reach the end")
    }

    private static func hostDescription() -> String {
        #if canImport(UIKit)
            return "\(UIDevice.current.model) iOS \(UIDevice.current.systemVersion)"
        #else
            let os = ProcessInfo.processInfo.operatingSystemVersion
            return "macOS \(os.majorVersion).\(os.minorVersion).\(os.patchVersion), "
                + "\(ProcessInfo.processInfo.processorCount) cores, "
                + "\(ProcessInfo.processInfo.physicalMemory / 1_073_741_824) GiB RAM"
        #endif
    }

    private static func logDirectory() -> URL {
        #if canImport(UIKit)
            return documentsDirectory()
        #else
            return modelsDirectory()
        #endif
    }

    private static func documentsDirectory() -> URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    }

    private static func modelsDirectory() -> URL {
        if let override = ProcessInfo.processInfo.environment["PIZCO_SPIKE_MODELS"],
            !override.isEmpty
        {
            return URL(fileURLWithPath: override, isDirectory: true)
        }
        #if canImport(UIKit)
            return documentsDirectory()
        #else
            return FileManager.default.homeDirectoryForCurrentUser
                .appendingPathComponent("models", isDirectory: true)
        #endif
    }
}
