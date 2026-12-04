# Roadmap

Status: living document · started 2026-09-06. Binds the [testing strategy](testing-strategy.md)'s implementation order to milestones. Each milestone gets a detailed task plan under `docs/superpowers/plans/` when it starts; this page records scope and the decisions already taken (see `decisions/rulings.md`).

| Milestone | Strategy step | Scope | Exit evidence |
|---|---|---|---|
| **1.2** — done (PR #1, fe10568) | 1 — core regressions as sequence tests | Explicit `Step` results; pure transition module; operation identity and replay barriers; decision identity; deadlines during suspension; barrier fixtures in `pizco-testing`; the twelve Layer-1 sequence rows | `SequenceTest` covers every Layer-1 row with barrier-controlled ordering; PR #1 findings closed |
| **1.3** — done (PR #1, fe10568) | 1 — core regressions as sequence tests | Durable `ActionKey` scoping approvals/recovery/reconciliation across runs and provider call-id reuse; unresolved-write barrier independent of `deduplicateWrites`; live budget usage threaded into recovery checkpoints | PR #1 follow-up review findings G1–G4 closed with the reviewer's named regression tests |
| **2** — done (PR #2, 6487a5e) | 2 — reference application and scenario runner | `examples/shared-domain` (recipe catalogue, four tools, in-memory and persistent repositories, committed-operation ledger); `evaluation/` scenario runner over JSON scenario files with Kotlin predicates; JVM runner | A wrong final plan fails even when the model claims success; the initial scenario set runs with the scripted adapter on every PR. `./gradlew :evaluation:test` and `./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"` (eleven scenarios, exit 0) |
| **2.1** — done (PR #6, `decdd6f`) | 3 — one real model adapter, protocol replay, and a minimal Swift spike | `pizco-model-http`: OpenAI-compatible chat completions with streaming SSE and tool calls, injected Ktor client; fixture recorder/replayer below `ModelEvent`; local HTTP fault server; credential-gated live smoke; a minimal Swift export/consumption spike (R-45) alongside the HTTP adapter, to challenge Kotlin-only signatures before the API expands further | `pizco-model-http` builds and runs its protocol tests on JVM, Android host, iOS, macOS and JS; the fault server (JVM, real sockets) produces the specified `ModelFailure` codes; every committed fixture replays offline through the real decoder under four chunkings and an altered outbound context fails with a diff; the live smoke is reported as skipped without credentials, never as passed; the Swift executable probe asserts a deterministic scripted result and `direct-probe.log` records the direct-export limitations ([ADR 0006](decisions/0006-http-adapter-and-swift-probe.md)). `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosArm64MainKlibrary iosSimulatorArm64Test macosArm64Test jsNodeTest`, `spikes/swift-probe/run.sh`, and `./gradlew :evaluation:run --args="--scenarios evaluation/scenarios --adapter http"` (exit 2, unconfigured). **Live evidence (2026-09-10):** the configured smoke passed against local Ollama (`qwen3.8:27b-mlx`, MLX nvfp4), exercising streamed PONG, `add(2, 3)`, and a final response of 5. The sanitised, complete wire capture is committed as `pizco-model-http/fixtures/ollama-add-round-trip.json` (`synthetic: false`) and replays under all four chunkings. Synthetic fixtures remain for deterministic edge-case coverage. |
| **2.2** — harness and initial reports in PR #7; controlled comparisons committed; clarification limitations documented | 4 — initial live task set | Twenty reviewed tasks in `evaluation/tasks/` (6 straightforward, 4 ambiguous, 3 missing-recipe, 3 changed-preference, 2 denied-write, 2 lost-acknowledgement), six held out and frozen by the commit that added `evaluation/tasks/HELD_OUT.md`; three evidence predicates over the run trace with four wrong drivers proving they bite; `ClarificationDriver` (`shapes-v2`, clause-by-clause) with `HUMAN_REVIEW` as a third status; the three variants `all` / `state-dependent` (domain gate on `save_plan`) / `baseline` (deterministic planner, eight tasks); sequential `LiveRunner` with complete attempt records and dispositions; `ReportWriter` run sets and manifest-checked comparisons; the `live` and `compare` CLI modes ([ADR 0007](decisions/0007-initial-live-task-set.md), R-64…R-79) | **Landed in PR #7:** `./gradlew ktfmtCheck :evaluation:test`, `./gradlew jvmTest :evaluation:test`, `./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"` (eleven scripted scenarios pass), `./gradlew :evaluation:run --args="live --tasks evaluation/tasks --variant baseline --repeats 1 --out <dir>"` (twenty attempts, eight model outcomes, all eight passed, twelve not applicable), `./gradlew :evaluation:run --args="compare --dimension variant --sets <a> <b> --out <file>"` (exit 0), and `./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model x --variant all --out <dir>"` (exit 2, unconfigured). **Executed evidence:** both locally served models under both tool variants at three repeats, plus the baseline (300 attempt records), are committed under [evaluation/reports](../evaluation/reports/README.md). Model and baseline comparisons pass the manifest gate; the committed variant comparisons are the explicitly incompatible documents produced while resident-memory observations were still treated as stable configuration, retained as generated. The comparator was corrected in this PR and the same run sets now compare under the variant dimension; the controlled comparisons are committed in the September 11 report directories, preserving the original incompatible documents. Clarification-driver limitations remain documented. These reports retain their clarification limitations and do not establish embedded inference reliability. |
| **3.1** — done (PR #8, 99af39b) | 5 — Swift consumption | `pizco-interop-apple`: a Kotlin facade of export-safe shapes over `pizco-core`, packaged as a release static XCFramework (`iosArm64`, `iosSimulatorArm64`, `macosArm64`; iOS 17.0 / macOS 14.0), with a reviewed export boundary enforced by `:pizco-interop-apple:headerCheck` and `tools/apple-header-check`; `swift/PizcoSwift`, a SwiftPM package with an `actor Session`, a pull event stream, and Swift-authored tool, store, policy and model adapter over a start/completion/cancel-token handshake ([ADR 0008](decisions/0008-swift-facade-and-apple-packaging.md), R-80…R-114) | **Landed in PR #8:** `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test` (exit 0); `swift/PizcoSwift/build.sh` (exit 0) — 34 Swift tests in 5 suites on `platform=macOS` and on an iPhone 16 / iOS 18.4 Simulator, against the packaged XCFramework through SwiftPM under strict concurrency with warnings as errors, with the linkage to the freshly built artifact proved from the build products (R-101); `swift/PizcoSwift/release.sh` (exit 0, zip + checksum, nothing uploaded); `spikes/swift-probe/run.sh` with its committed log unchanged. Twelve Kotlin test classes run on `macosArm64` and `iosSimulatorArm64`. **Labels:** session recreation, not process death; iOS Simulator and macOS, never device. **Maintainer evidence (2026-09-14):** all 36 Swift tests passed on each destination, including all four live checks against local Ollama `qwen3.8:27b-mlx` with zero skips. Cancellation waits for model output (R-114). Updated native tests and header checks passed; self-hosted CI at `3010a72` passed. See [the evidence report](evidence/2026-09-14-apple-live.md) and ADR 0008. Exit criteria are met; merge remains separate. |
| **3.2** — done (PR #9, `6d41fc5`); live evidence recorded; review corrections implemented (R-148, R-149) | 5 — Android consumption | `maven-publish` on `pizco-core` and `pizco-model-http` (root metadata plus one publication per target); `examples/android`, a standalone Gradle build holding a Compose app that consumes core directly — host-authored tool with a model-minted operation key, confirmation policy, app-owned `FileSessionStore`, ViewModel-owned session with a single admission slot, cancellation, recovery and session recreation — plus `:app:verifyPizcoResolution`, which proves every Pizco artifact on five classpaths came from a fresh build-local Maven repository by SHA-256 ([ADR 0009](decisions/0009-android-consumer-and-maven-packaging.md), R-115…R-138) | **Landed in PR #9:** `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test` (exit 0); `examples/android/build.sh` (exit 0) — both coordinates resolved from a `mktemp -d` evidence repository and checksum-matched on `debugCompileClasspath`, `debugRuntimeClasspath`, `debugUnitTestRuntimeClasspath` and `debugAndroidTestCompileClasspath`, then 38 JVM unit tests and 20 consumer cases (`ConsumerSubsetTest` 18, `ActivityConsumerTest` 2) on the headless Pixel 6 / API 34 AOSP arm64-v8a managed device `dev34_default_arm64-v8a_Pixel_6` — 0 failures, 0 skipped — plus the 4 `LiveSubsetTest` cases skipped by design; `cd examples/android && ./gradlew :app:testDebugUnitTest` (exit 0, the included-build iteration mode); `swift/PizcoSwift/build.sh`, `spikes/swift-probe/run.sh` and its committed log unchanged (all exit 0). CI runs `examples/android/build.sh` as its `Android consumer` step. **Labels:** emulator evidence, never device; session recreation, not process death. **Maintainer run (2026-09-15):** 48 JVM unit tests and all 27 instrumented cases passed in the final full run, including all four live cases against local Ollama `qwen3.8:27b-mlx`, with zero skips. The action-key and UI-settling test assertions were corrected (R-146, R-147) before the final invocations; production code was unchanged. Direct Gradle tasks bypassed the evidence script's unsafe cleanup. [Evidence](evidence/2026-09-15-android-live.md) records the executed runs and the rejected zero-test invocation, coordinates, hashes, model and emulator identity. The maintainer live step is complete; the separate review findings remain open, and earlier unexplained runner interruptions are documented. |
| **3.3** — done (PR #10, `0fd2673`); code, simulator and emulator evidence; **Android device acceptance closed (Pixel run4); iPhone spike and death cases passed, R-150 confirmed; held-out corpus complete at 71c2f69; iOS embedded acceptance closed October 5 (R-237)** | 5 — on-device inference | `pizco-model-llama`: one shared Kotlin action protocol (envelope, history, schema-to-GBNF, incremental extraction) on `jvm`, `android`, Apple and `js`, with the whole generation implemented once as a C ABI over llama.cpp b10978 and thin JNI and Swift bindings; `LlamaEngine`/`LlamaAdapter` with non-queuing admission, close refused while generating and cancellation that awaits the native loop's exit; `LlamaBridge` in the existing `Pizco.xcframework` (no second framework) and the `PizcoLlama` SwiftPM product; durable file-backed domain and ledger in both example apps; process-death tests at two gates driven from a separate process (`examples/android/deathtest` with UI Automator, XCUITest on iOS); `evaluation --adapter llama` with per-response envelope/argument/effect grading, `compare --dimension mode` and `evaluation/desktop-llama.sh`; four shared device scenarios and one `DeviceAttempt` schema; the device scripts ([ADR 0010](decisions/0010-embedded-inference.md), R-150…R-238) | **Landed on the branch:** `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest :pizco-interop-apple:headerCheck :tools:apple-header-check:test` (exit 0); `examples/android/build.sh` (exit 0) — `pizco-core-android`, `pizco-model-http-android` and `pizco-model-llama-android` at 0.1.0 resolved from a `mktemp -d` evidence repository and checksum-matched on all five classpaths, then **94 JVM unit tests** (0 skipped) and, on the headless Pixel 6 / API 34 AOSP arm64-v8a managed device `dev34_default_arm64-v8a_Pixel_6`, **23 instrumented cases** (`ConsumerSubsetTest` 18, `ActivityConsumerTest` 5) and the **two process-death cases** of `deathtest`'s `ProcessDeathTest`, 0 failures — with `EmbeddedLiveTest` (1) and `LiveSubsetTest` (4) reported as skipped, never passed; `examples/ios/build.sh` (exit 0) — **43 unit tests** (1 skipped: the embedded subset, which cannot build for the simulator) and the **two XCUITest death cases** on an iPhone 16 / iOS 18.4 Simulator, plus the assertions that the simulator app links no llama.cpp symbols and the release binary carries no gate or launch argument; `swift/PizcoSwift/build.sh` (exit 0) — against the packaged XCFramework, `PizcoLlama` linked on macOS and correctly absent on the simulator; the macOS package suite holds 55 cases, and with the pinned model enabled 51 passed and the four HTTP live cases skipped ([2026-10-05 summary](evidence/2026-10-05-iphone-13-mini/macos-tests-summary.json)); `./gradlew :pizco-model-llama:jvmTest --rerun-tasks` without `PIZCO_LLAMA_MODEL` (exit 0) — the 9 model-gated cases (`NativeGrammarTest` 4, `LlamaSmokeTest` 5) print their skip reason, which the CI step greps for; `spikes/swift-probe/run.sh` and its committed log unchanged (exit 0). **Current evidence:** simulator/emulator checks above retain their labels. Physical Pixel runs through [run4](evidence/2026-09-30-pixel-11-pro-llama-run4.md) and the 84-attempt desktop development reports are committed; their results are summarized below. Pixel run4 (2026-09-30) completed all 24 attempts, all six cancellation/reuse checks and both death cases with no harness failures, after R-232 repaired the record pull, so **Android device acceptance is closed**; model quality is 6 passed / 12 failed on the 18 non-cancellation tasks. On the [physical iPhone 13 mini](evidence/2026-09-30-iphone-13-mini-llama.md) the feasibility spike completed for both 1.7B candidates, confirming the unchanged Q4 pin (R-228), and both process-death cases passed. **Desktop corpus complete:** the [36 held-out attempts](evidence/2026-09-30-desktop-llama-held-out.md) ran at frozen commit `71c2f69` (R-234), with 0 passed, 24 failed and 12 human review. **iOS embedded acceptance closed:** the [October 5 matrix](evidence/2026-10-05-iphone-13-mini-llama.md) completes all 24 attempts with zero harness failures and six passing cancellation/reuse checks after R-235/R-236. Model quality: 12 passed / 6 failed; six cancellation cases separate. All maintainer evidence is recorded (R-237). |
| **4.1** — done (PR #11, `9f560ff`) | 6 — broaden evidence | Generated operation sequences in `pizco-testing` (`GeneratedSequenceTest`): kotest-property choice lists interpreted against an independent reference model; `LedgerTool`/`CountingStore` fixtures; invariants I1–I6; refusal table; cancellation guarantee; mandatory coverage; symbolic regressions ([ADR 0011](decisions/0011-generated-sequences-and-reference-model.md), R-243…R-269) | Run 2026-10-07 at `faca963`, all exit 0: `./gradlew ktfmtCheck`; `./gradlew :pizco-testing:jvmTest`; `./gradlew :pizco-testing:testAndroidHostTest :pizco-testing:iosSimulatorArm64Test :pizco-testing:macosArm64Test :pizco-testing:jsNodeTest`; `./gradlew :pizco-testing:compileTestKotlinIosArm64`. 187/187 tests on each of the five executing targets at `faca963`; the jvm row was re-executed with `./gradlew :pizco-testing:jvmTest --rerun` on 2026-10-07 at `61b16d7`, exit 0, 188/188 (0 failures, 0 errors, 0 skipped), and the other four targets' figures stay from the `faca963` run; coverage satisfied; no defects found in this run ([evidence](evidence/README.md)) |
| **4.2** — done (PR #13, `7317584`) | 6 — broaden evidence | Kotlin/JS browser consumer (`examples/browser`), IndexedDB persistence, headless-Chrome library suites, Playwright lifecycle and HTTP evidence; live path opt-in ([ADR 0012](decisions/0012-browser-consumer-and-indexeddb-persistence.md), R-271…R-321) | `examples/browser/build.sh` run 2026-11-04 at `d55a24a`, clean tree, exit 0: four published JS modules resolved from a fresh evidence repository, all SHA-256 matched; consumer unit suite 47 executed, 0 skipped, 0 failed (Karma / headless Chrome 156.0.8078.81); Playwright 11/11 deterministic scenarios passed (Playwright / bundled Chromium 156.0.8078.4). Library suites in headless Chrome: `./gradlew :pizco-core:jsBrowserTest :pizco-testing:jsBrowserTest :pizco-model-http:jsBrowserTest :examples:shared-domain:jsBrowserTest`. First green CI run 37798938241 at `103f0aa`; agent run pending maintainer acceptance (R-213); no live model run ([evidence](evidence/2026-10-08-browser-consumer.md)) |
| **4.3** — done (PR #14, `091894c`; adjudication PR #15, `fabd1e6`; confirmed in the maintainer's stead, R-344) | 6 — broaden evidence | Held-out 100-task corpus `corpus-v1` (100 tasks, 37 families, two strata, ten categories), any-of grading with frozen answer validators, the resumable `campaign` runner with `report` and blinded `packets`, the two-commit freeze, family-bootstrap statistics ([ADR 0013](decisions/0013-corpus-evaluation.md), R-322…R-344) | Campaign `eval-1` run 2026-11-25 by `evaluation/corpus-campaign.sh` at recording commit `f769ccd` (frozen `cbd5488`), exit 0: 2,400 of 2,400 attempts, 0 interrupted, 0 unrun; completion candidate (Qwen3-1.7B Q4_K_M) 0 / 1,200, reference (Qwen3.8-27B Q4_K_M, a new configuration) 660 / 1,200; the brief's four gate measures answered; duplicate effects 0; 286 packets, re-rendered without the `null`-argument model tell (R-340) adjudicated blind by codex (R-341, R-342, R-343) and confirmed by a blind codex pass in the maintainer's stead, 286 of 286 (R-344): 80 success, 206 failure, 0 indeterminate, adjudicated completion 740 / 2,400 (`SECONDARY.md`, labelled model-adjudicated and confirmed in the maintainer's stead; primary results unchanged). Desktop model-quality evidence, not device evidence; agent run pending maintainer acceptance (R-213) ([evidence](evidence/2026-11-25-corpus-v1-eval-1.md)) |
| **4.4** — done (PR #17, `b6456fe`); outcome: candidate unsuitable under the tested contract and budgets (R-435) ([spec](superpowers/specs/2026-11-26-m4-4-search-contract-design.md), R-345) | 6 — broaden evidence | Search-contract alignment and small-model viability: the `search_recipes` arms A0 (control), A (wording), B (recovery feedback, tool v2), C (tags matched by the text query, tool v2) and conditionally A+B, selected by a pre-registered rule on a versioned, corpus-graded copy of the 14 development tasks; the selected contract shipped to every consumer; a fresh 100-task `corpus-v2` authored by isolated, blind roles; campaign `eval-2` against the viability gate (candidate completion ≥ 0.30 cell-averaged with 95% family-bootstrap lower bound ≥ 0.20, zero unauthorized or duplicate committed effects) ([ADR 0005](decisions/0005-reference-application-and-scenario-runner.md), [ADR 0013](decisions/0013-corpus-evaluation.md), R-345…R-443) | **Search semantics:** ADR 0005 "Search contract", tested in `examples/shared-domain` (`DinnerServiceTest.combinedFiltersStayConjunctive`, `aGenuineNoMatchReturnsNothing`; `DinnerToolsRuntimeTest.quickQueryWithQuickTagThenSaveCommitsQuickRecipesOnce` for a user constraint kept through to the saved plan). **Smoke** ([record](evidence/2026-11-26-m4-4-smoke.md)): three legacy reports reproduced; smoke run 1, 160 planned entries over five contracts, all five integration checks verified, no repair, no completion figure. **Development experiment** ([record](evidence/2026-11-26-m4-4-development.md)): batch 1 (A0, A, B, C) 1,344 of 1,344 and batch 2 (A0, A+B) 672 of 672, both complete; candidate gains 0 for A, B and A+B and 22/168 for C, below 0.30; no arm eligible, A0 retained (R-386), so no exploratory replay ran (Q7) and the arms were removed (R-387). **corpus-v2:** 100 tasks in 39 families by isolated blind roles (R-415, R-416, R-430), frozen at `6a4cd70` with `FREEZE.json` at `66ba8a7` (R-431). **eval-2** ([record](evidence/2026-11-27-corpus-v2-eval-2.md)), run 2026-11-27 by `evaluation/corpus-campaign.sh` at `66ba8a7`, exit 0: 2,400 of 2,400 entries resolved, 0 interrupted, 0 retried, 0 unrun, no `INVALIDATION.md`; candidate (Qwen3-1.7B Q4_K_M) 0 / 1,200 passed, reference (Qwen3.8-27B Q4_K_M) 442 / 1,200; viability statistic 0.000, 95% family bootstrap [0.000, 0.000], gate not met; the brief's four gate measures answered; adapter failure codes none; duplicate and unauthorized effects 0 for both models; a resident Ollama runner worsened both models' timing and caused seven reference deadline stops, which cannot move the gate (R-434). **Outcome:** "Candidate unsuitable under the tested contract and budgets" (R-435); 6 packets, model-adjudicated and confirmed in the maintainer's stead (R-439…R-442): 0 success, 4 failure, 2 indeterminate in `SECONDARY.md`; primary results and the gate unchanged. Desktop model-quality evidence, not device evidence; agent run pending maintainer acceptance (R-213) |
| **5** — in progress ([spec](superpowers/specs/2026-12-03-m5-runtime-beta-design.md), R-445…R-447) | brief stage 4 — portable beta (after strategy step 6) | GitHub Packages publication of `pizco-core`, `pizco-model-http`, `pizco-testing` and the example `shared-domain` with remote JVM and Android consumers and the Integration gate; bounded image input (ordered parts, images by reference, capability-checked, session format 2); release-configuration runtime performance on the Pixel 11 Pro and iPhone 13 mini (R-238) | Two remotely verified checkpoints `v0.1.x` and `v0.2.x` with committed release manifests; the getting-started published-artifacts path executed; image-input tests on every core target, Swift tests and one live Ollama smoke; accepted release-configuration records from both devices |

## Milestone 2 follow-ups (recorded 2026-09-09, from the PR #2 final review)

Not merge-blocking; each is a small PR or folds into the next touch of the file.

- Transcript growth bounding as its own PR before M2.1 (R-50) — done (PR #5).
- `completedActions` retention: committed dedupe history may expire (permits eventual re-execution
  of an old operation); unresolved-write barriers (`Started`/`Uncertain`) must never expire (replay
  of an unknown-outcome write); needs its own ruling on retention windows.
- `FilePlanRepository`: delete the temp file on a failed write; `list()` ordering should match
  `InMemoryPlanRepository`; the `open()` registry race between same-JVM threads is closed by the
  reservation but the loser's channel handling deserves a test that observes the registry.
- Catalogue supply invariants for the `quick` (scenario 6) and four-vegetarian (scenario 7)
  scenarios, and pin the ids seeded by scenarios 7 and 8.
- `when` instead of casts on single-variant sealed types (`SaveConflict`, `DinnerPolicy` input).
- De-duplicate the search→save→text triple across driver scripts; run the scenario suite once
  instead of twice in `ScenarioSuiteTest`; share the `scenariosDir` helper across test classes.
- `MainTest`: empty scenario directory should not exit 0.

## Milestone 2.2 follow-ups (recorded 2026-09-10, from the M2.2 build)

Not merge-blocking; each is a small PR or folds into the next touch of the file.

- A `SKIPPED` scenario report for any reason other than "baseline not applicable" is also mapped to
  `UNSUPPORTED_CAPABILITY`; an unknown catalogue would read as a variant limitation rather than the
  data error it is.
- `LiveRunner.record(...)` takes many positional parameters, and `gradeOverride` is a test-only hook
  living on a production class.
- A `Checkpoint` whose fields are all null passes `committedSequence` vacuously.
- `SaveGate.servingsFromClarification` is a public `var`; only the runner should set it.
- `runset.json` carries no derived aggregates by design (they are computed at render time); a reader
  that wants them without the renderer has to recompute them.
- The `live` and `compare` flag parsing consumes the next token blindly, consistent with how
  `--scenarios` has always parsed.
- `LiveRunner.unauthorizedEffects` counts the whole ledger when `confirmation == reject`, rather
  than only the commits the rejection covers; no corpus task uses `confirm`, so the branch is
  untested.
- `Manifest.taskDirHash` hashes the decoded task set, not the directory, so an edit to
  `HELD_OUT.md` (or any other non-task file in `evaluation/tasks/`) leaves it unchanged. The KDoc
  and the summary header now say "decoded task set"; renaming the field is the follow-up.

## Milestone 3.1 follow-ups (recorded 2026-09-11, from the M3.1 build)

Not merge-blocking; each is a small PR or folds into the next touch of the file.

- `EventSink.onEvent` returning a Boolean (a detach request) so a Swift sink can signal failure
  without throwing. Today a throwing Objective-C callback aborts the process, so
  `RunOutcome.hostCallbackFailure` is unreachable from Swift (R-107, one of the open rulings —
  R-88, R-90, R-107, R-108, R-109 and R-110, each carrying its closing condition). It is an exported-API change and needs a header-check update.
- A nameable stall budget clamped below the remaining wall, instead of the half-wall rule (R-92) —
  or a core opt-out of the `emit` deadline wrapper, so the facade does not have to out-race core's
  own timer to detach a stalled sink.
- `ToolResultKind` and `PolicyOutcomeKind` are exported and used by no facade signature (R-88):
  delete both, or give them a use.
- `swift test` has no warnings-as-errors: `SwiftSetting.treatAllWarnings(as:)` is unavailable at
  swift-tools-version 6.0, so only `build.sh`'s xcodebuild path enforces it. A bare `swift test` is
  weaker than CI.
- The blocking-sink test parks a `Dispatchers.Default` thread for 5 s; that is a hazard on a
  single-core runner.
- A registry or adapter bound to two live sessions reports its late completions on the later one
  (R-86's cost). Core serialises runs, but `open`/`reconcile` can overlap one.
- Swift Export migration: the facade's shapes are export-clean by construction, so the switch
  should be a packaging change rather than an API change. Revisit when Swift Export leaves Alpha.

## Milestone 3.2 follow-ups (recorded 2026-09-14, from the M3.2 build)

Not merge-blocking; each is a small PR or folds into the next touch of the file.

- A **JVM artifact consumer**, so the `jvm` publication is evidenced rather than only produced.
  Today only the root metadata and the `android` publication are consumed and tested (ADR 0009).
- **`compileSdk 37`** for the consumer and the library modules, as an explicit amendment, when the
  Compose and lifecycle versions it unblocks are wanted (R-117).
- **A generated constant for `Pizco.VERSION`**, so the number lives only in `gradle.properties`
  instead of being a literal two tests keep in step with it (R-127).
- Core, from consuming it directly (ADR 0009's friction list): a result type for
  `Session.reconcile` instead of `require(resolution !is Abort)`; the decoded input on
  `PendingConfirmation` alongside its raw arguments; a stated ownership convention for resources
  injected into a `ModelAdapter`; a no-input tool shape so every host stops inventing an empty
  `@Serializable object`; and KDoc guidance on `open()`'s non-queuing run lock and what a host must
  do about it (R-119).
- A **`pizco-android` helper library** only if that friction list warrants one; the milestone
  deliberately shipped none.
- **Stale gradle-managed emulators**: `build.sh` kills them itself, but any other job that drives a
  managed device on the self-hosted runner needs the same guard, or it fails with a misleading
  GPU-option message (R-135).
- **The example store is single-owner per process** by design and nothing enforces it. On Android a
  second process is a real possibility; a host that needs one has no guidance from core (R-132).

## Milestone 3.3 follow-ups (recorded 2026-09-15, from the M3.3 build)

Not merge-blocking; each is a small PR or folds into the next touch of the file. Grouped by area.

**The spike and the model ruling.** The spike's tokens-per-second label is off by one token, and the
Q6_K candidate's output is truncated in the log without a label saying so. `backendAndroid=cpu` is
pinned in `pinned.properties` and has never been measured against anything.

**The protocol module.** `Str` enum values are emitted into GBNF without JSON escaping, so an enum
value containing a quote would produce an invalid grammar; `resolveEscape` treats its hex digits as
signed; `Extractor.finish`'s KDoc does not say what it returns for an unterminated string; and
`JsonSchemaCheck`/`SchemaCheck` KDoc claims more about unknown keywords than the code checks.

**The native build.** `CMakeLists.txt` repeats the llama.cpp source SHA literal that also lives in
`pinned.properties`. Two admission mechanisms guard one generation — the Kotlin/Swift slot and the shim's own
busy flag — with no ruling on which is authoritative. `pl_grammar_accepts` answers only "no token is
rejected", not "the grammar reached an accepting state".

**Evaluation.** `EffectGrade.predicateRefs` lists the attempt's predicate names on every response
that dispatched an effect, failed dispatches included. `compare --dimension mode` is not
self-enforcing beyond the manifest gate's field list. `desktop-llama.sh` passes `"$*"` unquoted into
the Gradle argument string. ADR 0007's addition
calls this an "embedded llama harness"; it is a desktop harness, and the phrase should go.

**Measurement honesty.** The PSS and cancellation sampling windows include `close()`; the decode
rate is off by one token; `CYCLE_LABEL` does not record that cycle 1 also generated.

**The device and death-test scripts.** `examples/android/device.sh` does not fail unless both cases actually
executed; a resolution is asserted by substring; and the `resolve-succeeded` tag names a button that
resolves either way. The iOS device-ordering check exempts the `env … xcodebuild` line from its udid
assertion, and its dry-run checksum fixture is trivially equal to the expected value. The iOS
measurement code still uses `NSLock` helpers where the rest of the target is actor-isolated.

**The iOS device subset, after R-214/R-216.** Closed by R-218: the Swift suite now takes the same
measured five-minute deadline through `DeviceRunBudgets` and `SessionDeps.budgets`, and grades
`engineReusable` on the probe's own generation — that it exists and decoded tokens — predicate for
predicate with the Android suite. (R-218 originally copied R-216's predicate, which also required
the engine's last generation not to be `cancelled`; that term is set by the run's own wall deadline
and was removed from both suites by R-225.) Both suites grade identically, so one `DeviceAttempt` field means one thing. Bringing the
cancellation scenario under the simulator self-test also found that `SessionModel.cancel` never
cancelled the run at all — it cancelled only the consuming task, and core generated on until its
wall deadline — which is fixed as R-219. The iPhone has since run the subset under that deadline
(R-237); the figure itself remains the Pixel's measurement.

**One simulator and one AVD, shared by CI and the developer.** The self-hosted runner is the
maintainer's Mac, so a CI job and a local `examples/ios/build.sh` or `examples/android/build.sh`
compete for the same iOS Simulator device and the same managed AVD; a concurrent local run makes
CI's XCUITest death cases fail as "crash with signal kill", which reads as a product defect and is
not one. Follow-up: clone a simulator per run (`xcrun simctl clone`/`create` with a run-scoped name)
and give the managed device a run-scoped AVD, so neither run can evict the other. Until then, check
`gh run list --branch <branch>` and wait for the runs to complete before starting a local suite.

**Durability.** Neither example fsyncs the containing directory after the rename, so the commit is
atomic within a running system and makes no power-loss claim (none is made). The SwiftPM package's
"artifacts must exist" note should say what to run when they do not.

**From the final whole-branch review (2026-10-05).** Minors deferred during the build and not
listed above:

- *Test robustness.* `GrammarTest`'s shared-terminal-rules check cannot fail (its input is a map's
  keys); the JVM prompt-vs-decode cancellation tests differ only by step index; `FakeNative`'s plain
  lists are written from IO threads, and Swift has no `FakeNative` twin; the Swift deadline test
  sleeps past the deadline before cancelling instead of racing cancel and expiry as the Kotlin twin
  does; `EngineContractTests.swift` has an unbounded await; the failing-rename store test starts with
  no document, so "old file intact" is not asserted; the stored ledger output is not asserted equal
  to the tool's output; the `resolve-did-not-happen` button is unexercised; the Android step-5
  item/ledger counts come only from UI nodes; R-211's fail-if-model-missing has no host-side test;
  the unknown `PIZCO_PARTITION` branch of `desktop-llama.sh` is untested; the ConsumerSubsetTest
  item5b flake (seen once on a loaded emulator) is unexplained, unlike its Swift twin (R-223).
- *Grading fidelity.* `GradingRecorder` copies its list per event (quadratic); the iOS rejection
  code is parsed back out of `"<code>: <message>"`; the adapter-failure marker and core's
  `envelopeReason` differ (adapter code against `model_error`) with one fixture only; the iOS
  256-event window could shift decode-reason joins on a long run; the device schema's `grades` has
  `required: []` and the device report prints no grade counts; `--only` for a task in the other
  partition says "no such task"; the "deferred in this implementation" literal is duplicated between
  `Records.kt` and `LiveRunner`; the reports README calls the held-out comparison a section though
  it is a separate file; the runner's `--out` has no non-empty guard of its own.
- *Native and lifecycle.* `PL_E_BUFFER_TOO_SMALL` has no caller that can reach it; unwritten JNI
  status arrays should default to `E_NATIVE` so a missing write fails loudly; the nested
  `NonCancellable`/IO `withContext` frames could be one; `open()`'s caller-owns-what-it-receives
  residual deserves one KDoc sentence; a residual window remains between core's wall timer and the
  shim deadline (harmless since R-225 grades on tokens); `thermalState`'s vocabulary differs from
  the schema description and fixture, and its `NewApi` guard sits inside `runCatching`; the first
  attempt's after-close RSS/PSS is sampled after cycle 3 rather than its own close; the
  `firstTokenNanos` origin wording; a kindless installation is treated as HTTP; the spike's
  `add_special` adds a BOS to an already templated prompt.
- *Scripts and docs.* The spike's "40 bytes" are characters, `run.sh`'s checksum loop status is
  lost in the `tee` pipeline, and the pinned keys' naming is inconsistent; the `CMakeLists.txt`
  header still says AGP builds the Android library through `externalNativeBuild`; CI repeats the
  NDK and CMake literals from `libs.versions.toml`; `DeviceGrading.swift` cites
  `ActionRejectedFormatTest` (the file is `EventFieldFormatTest.kt`); the Swift refusal text says
  "by the model" where Android says "by the owner"; the diagnostic fixture's item name is prose;
  the release-dex claim is proven on an intermediate, not the APK; `swift/PizcoSwift/build.sh`'s `verify_llama` comment documents `$1` only; R-188's
  wording is broader than its 2026-09-14 evidence; long lines in ADR 0006 and ADR 0010.
- *Packaging drift check.* `swift/PizcoSwift/release.sh` writes its `Package.swift.template` from a
  heredoc; a check that it stays in step with the committed `Package.swift` (products, targets,
  linkage type) would have caught the template lagging R-229's static linkage.

Physical-device findings from 2026-09-30:

- The iOS hashing-memory defect and cancellation observation are resolved by R-235/R-236;
  the [October 5 matrix](evidence/2026-10-05-iphone-13-mini-llama.md) closes acceptance without
  changing the model or engine configuration (R-237).
- Give device attempt files a run-specific directory on both platforms. The corrected Android
  pull no longer loses filenames (R-232), but an interrupted or filtered run can still leave
  older files on the device. Run4's complete fresh matrix is independently verified.
- **Small test and doc residues (from the per-task reviews).** The §2.5 ask_user→answer→call
  fixture ends in a respond rather than a call; all-optional object grammars yield a doubly-nullable
  alternation (correct, ambiguous); the scenario README does not state that the cancellation
  contract's `started` is the adapter's first `ModelEvent`; the Swift adapter checks
  `Task.isCancelled` after `await emit` (parity with Kotlin, one queued event may pass); several
  README and roadmap table cells exceed the files' prose wrap.
- **Release-configuration device performance (R-238).** Spec §6.4 and the evidence guide require device
  performance figures from release-configuration runs. Both device matrices are debug correctness
  runs, so this is deferred, not waived: run the embedded subset in a release configuration on each
  device and report per platform, under the evidence guide's terms, never combined.

## Milestone 3.3 maintainer todos (recorded 2026-09-15)

**Current status, 2026-10-05: all maintainer correctness evidence is complete (R-237); release-configuration device performance is not claimed (R-238).** The
[iPhone matrix](evidence/2026-10-05-iphone-13-mini-llama.md) has 24 fresh records, zero harness
failures and six passing cancellation/reuse contracts. Hashing and observation fixes retain the
original pin and gates. Pixel run4, the iPhone spike, both physical death-test suites and the
84 development / 36 frozen held-out desktop attempts remain the separate evidence for their
claims. PR #10 awaits final review and CI. The dated updates below retain the earlier outcomes.


Update 2026-09-30 (held-out): the [36-attempt frozen desktop run](evidence/2026-09-30-desktop-llama-held-out.md)
at `71c2f69` completed, with all three mode comparisons compatible. Results: 0 passed, 24 failed,
12 human review, with identical counts in both modes. The desktop corpus evidence requirement
is closed; the iOS embedded matrix remains the open acceptance item. R-234 records the freeze
and the rule for any later tuning based on these now-observed results.

Update 2026-09-30: the [physical iPhone record](evidence/2026-09-30-iphone-13-mini-llama.md)
confirms Q4/Q6 spike feasibility and R-150's unchanged Q4 pin (R-228). Consumer packaging defects
are fixed (R-227/R-229), but the full app and an isolated ambiguity diagnostic were killed for
`vm-pageshortage`. After the maintainer enabled UI Automation, both physical iPhone death tests
passed. iOS embedded acceptance remains open (R-230). [Pixel run4](evidence/2026-09-30-pixel-11-pro-llama-run4.md) completes all 24 attempts:
all six cancellation/reuse checks pass, both death cases pass, and no harness failures remain.
Model quality is 6 passed / 12 failed across the 18 non-cancellation tasks. R-232 repairs the
one-file adb pull, recovering and verifying all records without rerunning inference. Android
acceptance is closed. The held-out corpus was later run once at the frozen commit `71c2f69` (R-234, update above).

Update 2026-09-22: R-226 implements both proposed prompt descriptions and aligns the llama ask_user guard with HTTP. The [fresh 84-attempt development run](evidence/2026-09-22-desktop-llama-prompt-tuning.md) still records 0 passed, 54 failed and 30 human review. No held-out freeze was selected. Pixel run4 and both iPhone runs remain blocked on device availability; neither phone was accessible this session.

Update 2026-09-18 (latest): run3's four `engineReusable` failures are explained and fixed by R-225 — they were the run's own wall deadline being recorded as a cancellation, plus an unbounded probe generation — so the constrained 2-of-3 cancellation gate's 0/3 is a harness verdict and not an engine one. **A run4 on the Pixel is needed** to re-establish Android acceptance at this head; the run3 record itself is the maintainer's and is untouched.

Update 2026-09-18 (later): `evaluation/desktop-llama.sh` gained the partition selector, the occupied-directory refusal and a freeze gate that is evaluated before the development half (R-224); the held-out todo below carries the new invocation. The development records committed that day are untouched.

Update 2026-09-18: the [Mac Studio development corpus](evidence/2026-09-18-desktop-llama.md) completed all 84 attempts and three controlled mode comparisons at 6266173. Results: 0 passed, 54 failed, 30 human review; all 168 response envelopes valid. The 36 held-out attempts were skipped and await a frozen commit. This supersedes earlier statements that no desktop corpus has run, while model confirmation and held-out evidence remain open.

Update 2026-09-18: [Pixel run3](evidence/2026-09-18-pixel-11-pro-llama-run3.md) produced all 24 records, recovered from the continuing on-device process after USB disconnected. All 93 JVM tests and both death cases passed. Four cancellation reuse probes exhausted the five-minute deadline; the constrained 2-of-3 gate fails (0/3), so Android acceptance remains open. Native cancellation itself exited in 10–36 ms on all six repeats. The host Gradle invocation failed on disconnection and is not claimed green. iPhone and corpus work remain pending.

Update 2026-09-17: the [physical Pixel run](evidence/2026-09-17-pixel-11-pro-llama.md) verified model transfer/checksum and both death cases. Embedded generation remains blocked by signed tagged-pointer handling; the device script loses app/model state across Gradle test invocations, and Compose UI tests fail on Android 17. Earlier never-executed/no-device-evidence statements below describe the initial milestone snapshot and are superseded for this partial Android run. Android acceptance, iPhone evidence and the corpus remain open.

Update 2026-09-17 (agent session, pending maintainer acceptance): the three defects that run named are addressed on the branch — the signed tagged-pointer handling (R-209), the device script's install/push/pull lifecycle (R-210, R-211) and the Android 17 Espresso incompatibility (R-212). The rerun that would confirm them on the phone did **not** happen: the Pixel was locked with a secure keyguard and dozing, and the agent session cannot unlock it. See [the rerun record](evidence/2026-09-17-pixel-11-pro-llama-run2.md) (R-213) for the exact device state and for what the emulator does and does not establish. The Android device run remains the open item; a rerun is expected to pull its records and still fail the embedded cancellation gate, which is a separate, unfixed defect.

Update 2026-09-17 (agent session, second attempt): the cancellation-gate failure the note above called "a separate, unfixed defect" was diagnosed and is fixed — it was **three harness defects, not an engine defect**: the device suite inherited core's 60 s wall deadline (R-214), it read the pending confirmation from the owner's derived UI state instead of core's terminal result (R-215), and it graded `engineReusable` on the probe's *run* completing rather than on the engine running a further generation (R-216). `device.sh` also pulled into the maintainer's own raw evidence directory and now takes a run label and refuses an occupied directory (R-217). **`examples/android/device.sh` still has not been run on the phone**, so there is no run3 record: the Pixel was unlocked at 11:45 UTC, relocked behind its keyguard by 12:00 UTC when the run would have started, and was physically detached from USB by 12:13 UTC. An uncommitted direct `am instrument` diagnostic taken while it was attached produced three records at this head — `policy-denied-write/constrained/1` passed, and `cancel-during-generation/constrained/1` recorded the whole contract holding with `engineReusable: true` — which is one repeat of two scenarios in one mode and is **not** the 2-of-3 gate, not the full matrix and not evidence. The next rerun should pass `PIZCO_RUN_LABEL=run3`.

Update 2026-09-17 (agent session, third attempt): the iOS device subset was brought in line with the two Android fixes — the same measured five-minute deadline carried by `SessionDeps.budgets` and the same engine-graded `engineReusable` (R-218) — and driving all four scenarios through the simulator self-test exposed a third, iOS-only defect: `SessionModel.requestCancel` cancelled the consuming task and not the run, so a cancel took **300 s** (core's newly raised wall deadline) instead of milliseconds and the app's own Cancel button never ended a run either; it now cancels the `RunStream` (R-219). **No iPhone was available**, so `examples/ios/device.sh` was not run, there is no iOS device record, and the deadline figure is still the Pixel's measurement rather than an iOS one. The evidence for these three is `examples/ios/build.sh` on the simulator.

- **iPhone feasibility spike completed, 2026-09-30.** The physical iPhone 13 mini completed
  both 1.7B candidates; R-228 confirms R-150 and clears the provisional pin. The 4B test was
  killed. The first full consumer matrix was also killed after one successful attempt (R-230),
  so the spike does not close iOS acceptance. See `spikes/llama-ios/spike.log` (the iPhone run;
  the macOS run is that file at revision 39dd015) and the dated device evidence.
- **The b10978 XCFramework has no iOS simulator slice** (`ios-arm64` and `macos-arm64_x86_64` only).
  Ruling **R-152**: simulator builds of the iOS example exclude `PizcoLlama`, so the simulator
  XCUITest and any CI `build-for-testing -destination 'generic/platform=iOS Simulator'` cover the
  app without embedded inference. Physical-device runs and the macOS spike (`spikes/llama-ios/spike.log`
  at revision 39dd015) are the evidence that llama works. Building a simulator slice from source with `cmake` would lift the restriction and
  is not planned.
- **Android device subset completed, 2026-09-30.** Pixel run4 passed both death cases and
  all six cancellation/reuse checks. All 24 fresh records were recovered after repairing the
  collection bug (R-232). See the [run4 record](evidence/2026-09-30-pixel-11-pro-llama-run4.md)
  for the retained model-quality failures and passing harness verdict.
- **iOS device subset completed, 2026-10-05 (R-237).** Earlier invocation: `DEVELOPMENT_TEAM=<team> examples/ios/device.sh <udid>` against the
  iPhone 13 mini, committed as `docs/evidence/<date>-iphone-13-mini-llama.md`. The 2026-09-30 invocation reached hardware and exposed packaging defects (R-227/R-229),
  UI-automation initialization failure and consumer memory pressure. UI automation is now enabled
  and both death tests passed; the October 5 matrix closes the remaining embedded item.
- **Desktop corpus completed.** The latest 84 development attempts (September 22) and
  [36 held-out attempts](evidence/2026-09-30-desktop-llama-held-out.md) at frozen commit `71c2f69`
  are committed separately, with three controlled mode comparisons per partition. No tasks
  passed in either partition. The raw records retain human review separately from failure.
- **Measurement vocabulary is already written**: [docs/evidence/README.md](evidence/README.md)
  defines every design §6.4 term, the grading vocabulary and the label set, so the three records
  above use one vocabulary (R-196); dated records preserve their different acceptance outcomes.

## Milestone 4.1 follow-ups (recorded 2026-10-07, from the M4.1 build)

Not merge-blocking; each is a small PR or folds into the next touch of the file.

- **Recover/Reconcile on a cancelled run's barrier is never generated.** The interpreter settles a
  cancelled run conservatively (in-flight attempts unresolved, no binding) while the harness
  settles it from durable evidence and binds the keys it finds (R-249, R-256); until the two agree,
  the generator cannot target that barrier.
- **Overlap candidates omit `Reject`.** Spec §1.5 lists `Reject` among the overlapping calls; the
  interpreter draws only `Send`, `Approve`, `Recover` and `Reconcile`.
- **Harness gaps from Task 7.** `Coverage` has no unit test and classifies reconcile-active/resolved
  from `snapshotAfter`, silently dropping the event when it is null; the `MALFORMED` message names
  only the store-refusal cause; no test shows a fired slot surviving `LedgerTool.unschedule`.
- **Thin unit coverage of the model.** `ReferenceModelTest` barely exercises the `StoreRefusal`
  and `Reopen` retargeting paths and `Reject`; they are reached through the property and the
  mandatory prefixes, not pinned by direct tests.
- **`C-rejected` baseline is the in-memory snapshot.** A `Rejected` record produced before a cancel
  barrier but not durable could make the post-reopen count go negative once `CancelRun` scripts
  carry `Deny` writes; no failure has been observed.
- **Some checks are looser than ADR 0011's invariant table.** `I4`'s second explanation clause
  (`Checks.kt`, the `explained` computation) matches a committed record to a resolved attempt by
  `ActionKey` rather than `ActionId`, so under dedupe off a phantom committed record would be
  explained by any resolved attempt sharing its key (still caught by `C-entries`, so not a silent
  pass, but weaker than ADR 0011's I4 table); `I1` checks authorisation only through `I2`, not
  "valid at entry time"; `I6` checks run ids only for entries in the cancel step; `C-rejected` and
  the held-overlap checks are count-based.

## Milestone 4.2 follow-ups (recorded 2026-10-08, from the M4.2 build)

Not merge-blocking; each is a small PR or folds into the next touch of the file.

- **Domain.** `concurrentSameKeyCommitsWriteOnce` interleaves weakly under `runTest`; the
  tool-boundary test does not pin the new `idempotency_key_reused` message text. The
  `SavePlanTool` revision-mismatch message prints `current` twice ("expected baseRevision …");
  pre-existing and out of the milestone's scope.
- **Storage bridge.** `errorName` on a non-DOM throwable may read a Kotlin name; the direct
  delivery path can precede the abort event when `body` itself aborted and then threw (comment
  wording); callback and upgrade exceptions lose their cause (only `window.onerror` sees it);
  `deleteDatabase` does not catch a synchronous throw; bridge and repository tests leave
  connections open. `IndexedDbSessionStore`:
  the cancelled-write test accepts either outcome; `createWhenPresentIsConflict` does not assert
  `conflict.current`, and no test covers a conflict whose current record has a newer format.
  `IndexedDbPlanRepository.ledger()` sorts by `committedAtMillis` with no tie-breaker; some tests
  assert ledger size only; redundant `toList()` copies.
- **Consumer build.** `pizcoGroup` is defined twice in `examples/browser/build.gradle.kts`
  (faithful port of the Android file); `PizcoArtifactTest`'s `indexedDB` assertion is roundabout.
- **Owner.** The `cancel()` fallback can mask a handler that never published `cancelled` (pin
  `lastResultCode == "cancelled"`); a `session.open` that throws (rather than returning `Left`)
  inside `openSession` still leaves the phase at `opening`;
  `approve`/`reject`/`recoverFromLedger` return `Busy` for "nothing pending"; cancel during the
  opening join or mid-recreate is untested; the `recoverFromLedger` test races the abandoned
  owner's cleanup; no owner test covers the `reconcile` path; `TestHook` has no automated test
  (checked by hand over the DevTools protocol).
- **E2E tooling.** `@types/node` 26.x on Node 24 with no `engines` floor; held responses are not
  released on client abort; `helpers.requests` does not check `r.ok`; tests close contexts without
  `try`/`finally`; an unused `live` constant in `playwright.config.ts`; bare `textContent()` reads
  of `hook-read`/`revision` after `openApp` could read `''` (fails loudly, never falsely passes);
  yarn's `DEP0169` deprecation noise.
- **Scripts and CI.** Terminal output of `live.sh` is not scanned for the key (only the retained
  directories are); `check_playwright_report` is keyed by title only and the gate fixtures are
  flat; the duration falls back silently to "not found"; a stale unit results directory is not
  cleared; the unit floor is not gate-tested; trailing space after the Chrome version; the live
  recreation test's timeout against three 180 s waits; "Karma browser" reports the installed
  binary's version, not necessarily the one Karma launched (`CHROME_BIN`); the CI browser step
  relies on an earlier Gradle JS step having provisioned yarn. Karma timeouts: the two
  `karma.config.d/mocha-timeout.js` files are identical, the `pizco-testing` build-script comment
  does not point at them, and the 15 s value lives in four places.
- **Plain JavaScript/TypeScript consumption** (`@JsExport`) — not attempted; the consumer is
  Kotlin/JS only.
- **Tab or process termination evidence** in the browser — not claimed (reload only).
- **Eviction and power-loss durability** of IndexedDB — not claimed.
- **A JVM Maven consumer** — `jvm` artifacts remain produced, not evidenced (carried from ADR 0009).
- **A live browser model run** through `examples/browser/live.sh` — the path exists and its
  argument checks were run; no run against a real model has been performed or recorded.

## Milestone 4.3 follow-ups (recorded 2026-11-25, from the M4.3 build)

- **`identity` prints the conversion keys**: extend `evaluation identity` to print
  `general.source.*`, `general.repo_url` and `general.sampling.*` (or "not present in header"),
  so spec §2.2's conversion details come from the command rather than a separate script.
- **`RUBRIC.md` of the next corpus version states that "unclassifiable" is the driver's limit, not
  an adjudication outcome** (R-341), so the category lines cannot be read as making every
  classifier miss indeterminate. **Closed by M4.4:** `evaluation/corpus-v2/RUBRIC.md` states R-341
  (spec §1.6).
- **Record the adapter failure code**: a `failed(model_error)` attempt record keeps neither the
  adapter's code (`llama_context_overflow`, `llama_deadline`, …) nor its message, so the five
  eval-1 cases are explained from timings only; add the code to the attempt record. **Closed by
  M4.4:** `AttemptRecord.adapterFailureCode` and `SUMMARY.md`'s adapter-code table (R-363).
- **The candidate's free-text `query`**: eval-1's candidate adds a `query` to `search_recipes`
  that matches nothing in 919 of 1,095 first searches and then stops to ask (R-338); a next corpus
  or evaluation version should decide whether the tool description, the tool's matching or the
  prompt changes, as a new version, never as tuning of eval-1. **Closed by M4.4:** wording (A),
  recovery feedback (B) and tag matching (C) were tested against A0 under a pre-registered rule;
  none was eligible and A0 was retained (R-386); eval-2 then missed the viability gate (R-435).
- **Writer error can hide the attempt's error**: in `CampaignRunner`'s `finally`, an exception
  from the record writer replaces the attempt's own; attach it with `addSuppressed` instead.
- **`FreezeCheck` pathspecs and publish durability**: use `:(literal)` on every git pathspec
  consistently, and the store publishes without an `fsync` before the link or rename.
- **Execution ordinal on resume**: re-running a live-`Interrupted` entry reuses its execution
  ordinal (labels only; no record is overwritten).
- **`campaign.json` mode**: the file published through the `createTempFile` hard link has mode
  0600; widen it to the umask's default.
- **Competing-creator test**: the test of two creators of `campaign.json` accepts any failure type
  from the loser; assert the create-only refusal itself.
- **`revision` on `ambiguous` and `missing_recipe` entries**: their `completed` entries carry no
  `revision` predicate; a next corpus version should add it where a save is expected. **Closed by
  M4.4:** `CorpusV2Test.revisionWhereASaveIsExpected` and the development copy (R-358).
- **Record `maxRepairs` and `maxOutputTokens` in the manifest**: eval-1 ran with `maxRepairs` 1
  (core's default) and `maxOutputTokens` uncapped, and neither `campaign.json` `budgets`
  (`BudgetRecord`) nor the `SUMMARY.md` budgets line shows them (R-339). Record both, and set them
  explicitly from the task budgets, in the next evaluation version (harness change, eval-2).
  **Closed by M4.4:** all five budgets are stated, applied and recorded (R-362).
- **`progress.json` on a deadline stop**: `Progress.finishedAt` is set only when every entry is
  complete, so the actual end of a deadline-stopped campaign (spec §4.1) is recoverable only from
  the attempt records; record it. **Closed by M4.4:** the `runner.jsonl` stop record and
  `progress.json` `stops` (R-364).
- **`excludesIngredients` checks every plan**: the predicate iterates all of `observed.plans`, not
  the plan the entry selects; no corpus-v1 task combines it with an initial plan, but a corpus-v2
  task would. **Closed by M4.4:** it grades the selected plan
  (`PredicateTest.excludesIngredientsGradesTheSelectedPlanNotASeededOne`, `28999a6`).
- **Harness deferred minors from the M4.3 build** (none affects an eval-1 record):
  - `ScenarioRunner` has no test of the `saveProposals` / `policyRejectedSaves` event counting
    that feeds `answerReportsDenial`.
  - `Main.kt`'s summary does not count `HUMAN_REVIEW` and its detail is empty for `acceptable`
    tasks (corpus runs go through `LiveRunner`, not that summary).
  - `missingRecipeExplained(emptyList())` is silently indeterminate; a `require` would catch the
    authoring defect. **Closed by M4.4:** task loading refuses it (`Scenario.kt`, spec §6.1).
  - `templateFamily` is a pinned `chatml` constant, printed for the reference's template too;
    derive it from the template (the template SHA-256 stays the identity).
  - The llama cancellation smoke test awaits `firstDelta` without a timeout, so a throwing
    `generate` hangs a maintainer run (model-gated; not CI).
  - The footprint sampler runs outside the attempt's catch: a read that throws aborts the campaign
    with exit 2 and leaves the entry interrupted (recoverable) instead of a `HARNESS_DEFECT`
    record.
  - `FREEZE.json`'s `frozenTree` is read but never compared with the frozen commit's tree.
  - Exit codes: a missing `git` is a stack trace, not exit 2; mid-run failures exit 2 like usage
    errors; exit 3 is not tested through `runCampaign`; a failed `installDist` in
    `corpus-campaign.sh` exits 1, which the script header (refusals exit 2) does not document.
  - `campaign report` loads tasks with `CorpusFiles.loadAll` while `runCampaign` uses
    `ScenarioFiles` for `evaluation/tasks`; they agree today, and a mismatch is a hash refusal,
    not a wrong report.
  - `runCampaign` takes an unused `env` parameter (`@Suppress("UNUSED_PARAMETER")`); drop it or
    document why the dispatcher signature needs it.

## Milestone 4.4 follow-ups (recorded 2026-11-27, from the M4.4 build)

- **Recipe-inclusion predicates for a later corpus schema** (R-403, R-423): `Expectation` cannot
  require that an available dish named in the request appears in the saved plan (corpus-v2 71, 75,
  76; corpus-v1 77) or that a stored plan's other dinners are kept (corpus-v2 05–08, 16–19, 31–33,
  41–44, 64–65, 94–96), so a run that drops a named dish or rebuilds a stored plan can pass; add
  such predicates in any later corpus version (none is planned, R-444), never to a frozen one.
- **Compare corpus-v1 and corpus-v2 absolute scores only when stratified by tag constraint**
  (R-416, R-430): fewer corpus-v2 tasks involve a tag (44 against 65 in the frozen corpus's bias
  check, overlap-bias-3, R-430; the earliest round, overlap-bias-1, counted 46 of 117 against 67 of
  113 request turns that set one, R-416), which gives a tag-word share of 0.376 against 0.566 in
  `evaluation/corpus-v2/CORPUS.md`; an unstratified comparison mixes what the corpus measures with
  model behaviour. The eval-2 record applies it.
- **The candidate after M4.4's outcome** (R-435): Qwen3-1.7B Q4_K_M is unsuitable under the
  tested contract and budgets. **Closed by R-444:** model selection is the host's job, and no
  replacement-candidate or narrower-scope milestone is planned.
- **Check the resident Ollama runner before any later model run on this host** (R-434): it served
  requests during eval-2, worsened both models' timing and caused reference deadline stops; a
  campaign that needs the reference control without contention reruns it under a new evaluation
  version.
- **Deferred minors from the M4.4 build** (R-437, triaged in R-443), none affecting a recorded
  result:
  - `DinnerServiceTest` checks the `cumin` ingredient match twice (`searchQueryMatchesIngredients`
    and the moved literal test); keep one.
  - The comment of `CampaignStoreTest.resumeWithReorderedContractsIsRefused` names the removed
    `--contracts` option; describe the manifest's contract list instead.
  - Campaign progress is recomputed from disk after every attempt: `CampaignRunner` calls
    `CampaignStore.writeProgress()`, whose `progress()` re-decodes every final record, lists every
    entry's numbered stems and re-reads `runner.jsonl`, so the bookkeeping is O(n²) in plan size
    (batch 1's median finish-to-next-start gap rose by quarter from 72 to 167, 242 and 328 ms);
    maintain it incrementally.
  - `docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh` runs
    `pgrep -f Runner.Worker`, which matches its own literal in a wrapper's argv (fail-safe: a
    false busy only, never a false idle); use `pgrep -f '[R]unner.Worker'` in the next copy and
    leave the committed M4.3 script as it is.
  - The eval-2 adjudication drivers call `launch … || die`
    (`evaluation/reports/2026-11-27-corpus-v2-eval-2/adjudication-method/lib.sh`), which disables
    `set -e` inside `launch`, so a failed `mkdir`, `render` or `cp` does not stop the driver at
    that line (every case still fails closed downstream); harden `launch` with `… || return 1` on
    those commands before the drivers are reused. The committed drivers stay as they ran.
  - `Overlap.TAG_SYNONYMS` lacks `coeliac`, which R-347 maps to a tag, so requests containing it
    (corpus-v1 22; corpus-v2 16, 29 and 54) count toward neither word share (R-346); add it in any
    later corpus version's measure (none is planned, R-444), never to the frozen corpus-v2 shares.
- **Still open from M4.3**: the M4.3 follow-ups that spec §1.11 left out of scope stay listed
  above (the `identity` conversion keys, the writer error, `FreezeCheck` pathspecs and publish
  durability, the execution ordinal, the `campaign.json` mode, the competing-creator test and the
  remaining harness minors). Older platform and core follow-ups, JVM publication consumption, live
  browser evidence and release-configuration device performance stay deferred, not waived.

## Milestone 5 follow-ups (recorded 2026-12-03, from the M5 build)

- **`FreezeCheckTest.aMissingFreezeFileIsRefused` is flaky**: on `main` at `31d7aa9` it failed once
  in CI with `java.io.IOException at ForEachOps.java:184` (CI run 47168447215, attempt 1) and passed
  on the rerun of the same commit. The test builds its own repository under `@TempDir`, so the
  failure is a race in that directory walk, not a committed-file change; find the walk and make it
  tolerate a file removed mid-walk, or serialise the process that removes it.
- **The Swift probe build prints a Gradle deprecation warning** (M5 Task 2 review): pre-existing,
  making that build incompatible with Gradle 10; fix it before the Gradle 10 upgrade.
- **A Swift `ImageReader.read` that ignores cancellation delays its reader's `close()`** (M5 Task 16
  review M3): `ImageReaderBridge.close()` awaits the last read's task, unbounded; bound that wait
  or close after a grace period so a misbehaving reader cannot hold its file open indefinitely.
- **Kotlin/Native 2.4.10 miscompiles a nested `filterIsInstance`** (M5 Task 12): on macosArm64
  and iosSimulatorArm64, `filterIsInstance` nested in a `flatMap` lambda, after an early return out
  of `firstNotNullOfOrNull { … }?.let { return … }`, lets elements of the wrong type through (in
  `resolveContext` a `UserPart.Text` passed as an image and its `.ref` read returned a `String`).
  JVM, JS and Android are correct. Reduced to stdlib only; on macosArm64 the call below returns a
  garbage `Int` before the `1`, on JVM `[1]`:

  ```kotlin
  sealed interface P
  data class T(val text: String) : P
  data class I(val ref: Int) : P
  fun f(l: List<P>): String? = if (l.isEmpty()) "x" else null
  fun refs(lists: List<List<P>>): List<Int> {
    lists.firstNotNullOfOrNull { f(it) }?.let { return emptyList() }
    return lists.flatMap { l -> l.filterIsInstance<I>().map { it.ref } }
  }
  // refs(listOf(listOf(T("a"), I(1))))
  ```

  Report it upstream on YouTrack. `ImageResolution.kt` uses the flattened shape
  `flatMap { it.content }.filterIsInstance<UserPart.Image>()`; on the next Kotlin upgrade re-run the
  repro and the native image suites before restoring the nested form.
- **Send-time image reads are bounded only by host cancellation** (M5 Task 12, R-486): bound them
  (for example by a send-time read deadline), since a stalled `ImageSource` holds the session lock.

## Decisions taken for this roadmap

- **Scenario format is JSON, not YAML** (R-38): kotlinx.serialization is already a core dependency; adding a YAML parser buys nothing. The strategy's YAML example is illustrative and maps one-to-one.
- **First remote protocol is OpenAI-compatible chat completions** (R-39): it serves both hosted providers and locally served models (llama.cpp server, Ollama, vLLM), which Layer 3 needs for the small-model comparison. Anthropic and others are later adapters behind the same `ModelAdapter` contract.
- **Barrier fixtures live in `pizco-testing`** (R-40): `BarrierStore` and `BarrierTool` pause at the six named points (write starts, domain commits, tool returns, persistence begins, persistence commits, result event delivered) and release on demand; tests never use sleeps to create races.
- **Committed-operation ledger is domain code**, not runtime state (strategy): the dinner planner records every committed `save_plan` operation in its repository so tests can assert effects independently of runtime action records.
- **Process-death recovery is labelled separately** from session recreation; only milestone 3 can claim it. Milestone 2's JVM file repository is labelled "application restart on JVM" and claims no power-loss durability (R-48).
- **Transcript growth bounding (R-20/R-50) shipped as its own PR** between milestone 2 and milestone 2.1 (PR #5, R-57): a context-window policy deserved its own review rather than a footnote inside a two-module milestone.
- **Milestone 4 is cut into 4.1, 4.2 and 4.3** (R-258): generated operation sequences, the browser runner and consumer, and the held-out 100-task corpus share no code, so each gets its own branch and PR.
- **Model quality is not a Pizco gate** (R-444): Pizco is the runtime; choosing and validating a model is the host application's job. The brief's reporting gate is met by M4.3/M4.4, the provisional 90% completion target is withdrawn, and the next work is the runtime beta (release-configuration performance, published artifacts, the integration gate).

- **M2.2 live findings (2026-09-10/11):** separate volatile Ollama `size`/`size_vram` observations from stable comparison configuration; retain the original incompatible reports. **Done in this PR:** the two fields are recorded in `RunSet.servingObservation` and `compare` projects each set's stored `servingConfig` through the current stable-field set, so the committed run sets compare unchanged. The original `COMPARE.md` files are retained exactly as generated; both `compare --dimension variant` commands were run at `4427c9f` and exited 0; controlled outputs are committed in the September 11 report directories. These reports predate the unsupported-clause fix in `fbcfefd`; conservative false positives remain an interpretation limit. Do not relabel existing attempts. Any future classifier revision needs separate evidence and must preserve the held-out tuning boundary. See [experiment notes](../evaluation/reports/README.md).
