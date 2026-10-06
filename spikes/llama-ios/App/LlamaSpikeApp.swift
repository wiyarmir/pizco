// Host application for the spike's XCTest bundle. It exists only so the tests run inside a signed
// app process on the device, with that app's data container and that app's jetsam limit; it has no
// behaviour of its own.
import SwiftUI

@main
struct LlamaSpikeApp: App {
    var body: some Scene {
        WindowGroup {
            Text("pizco llama spike — run the tests from run.sh")
                .multilineTextAlignment(.center)
                .padding()
        }
    }
}
