# macOS host — model-gated `pizco-model-llama` JVM suites at head

Label: **macOS host, debug, not device.** Operator: agent session, pending maintainer acceptance
(R-213). Host: Mac Studio M3 Ultra, macOS 27.0, Xcode 27.0, OpenJDK 21.0.9. Revision
`a0e504cf1d005e0b09f4098f7b907d3ad2cc976b`, clean working tree. The JNI shim was rebuilt from
`native/CMakeLists.txt` by the run itself (`buildNativeMacos`, llama.cpp b10978).

Model: `~/models/Qwen3-1.7B-Q4_K_M.gguf`. Its SHA-256 was checked with `shasum -a 256` before the
run and equals `modelSha256` in `pizco-model-llama/pinned.properties`:
`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`.

```sh
PIZCO_LLAMA_MODEL=$HOME/models/Qwen3-1.7B-Q4_K_M.gguf ./gradlew :pizco-model-llama:jvmTest --rerun-tasks
```

Exit 0, `BUILD SUCCESSFUL`. A first attempt failed at `buildNativeMacos` before any test ran: the
local CMake cache under `pizco-model-llama/build/cmake/macos` named the removed Xcode 26.4
toolchain. That generated directory was deleted and the same command was run again; the results
below are from that second run.

## Results (JUnit XML, `build/test-results/jvmTest`)

| Class | What it runs against | Executed | Failed | Skipped |
|---|---|---:|---:|---:|
| `NativeGrammarTest` | llama.cpp's own GBNF parser and the pinned model | 4 | 0 | 0 |
| `LlamaSmokeTest` | the real shim and the pinned model | 5 | 0 | 0 |
| `LlamaAdapterContractTest` | `FakeNative`, a fake native layer | 33 | 0 | 0 |
| `LlamaEngineLifecycleTest` | `FakeNative`, a fake native layer | 4 | 0 | 0 |

`NativeGrammarTest`: every committed grammar parses through llama.cpp, accepts every envelope it
must accept, rejects every envelope it must reject, and an empty tool set has no call branch.
`LlamaSmokeTest`: a constrained round trip calls the tool with the user's arguments; cancelling mid
decode stops the native loop and releases the slot; a generation stopped by the run's wall deadline
leaves the engine reusable; closing releases what the generation held; the identity names the
model file that answered.

The whole module: 13 classes, 110 tests, 0 failures; one skip, `FixtureAuthoringTest`'s
`regenerateFixtures`, the fixture-authoring entry point, which is `@Ignore`d by default because
it writes into the source tree; it is not model-gated.

## What this does not establish

`LlamaAdapterContractTest` and `LlamaEngineLifecycleTest` exercise the adapter and engine over a
fake native layer, so their passes are not evidence about the real shim; the real-shim cases are the
five `LlamaSmokeTest` cases above. Nothing here is phone evidence, a performance figure or a
model-quality result.
