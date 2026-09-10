# Roadmap

Status: living document · started 2026-09-06. Binds the [testing strategy](testing-strategy.md)'s implementation order to milestones. Each milestone gets a detailed task plan under `docs/superpowers/plans/` when it starts; this page records scope and the decisions already taken (see `decisions/rulings.md`).

| Milestone | Strategy step | Scope | Exit evidence |
|---|---|---|---|
| **1.2** — done (PR #1, 540a87e) | 1 — core regressions as sequence tests | Explicit `Step` results; pure transition module; operation identity and replay barriers; decision identity; deadlines during suspension; barrier fixtures in `pizco-testing`; the twelve Layer-1 sequence rows | `SequenceTest` covers every Layer-1 row with barrier-controlled ordering; PR #1 findings closed |
| **1.3** — done (PR #1, 540a87e) | 1 — core regressions as sequence tests | Durable `ActionKey` scoping approvals/recovery/reconciliation across runs and provider call-id reuse; unresolved-write barrier independent of `deduplicateWrites`; live budget usage threaded into recovery checkpoints | PR #1 follow-up review findings G1–G4 closed with the reviewer's named regression tests |
| **2** — done (PR #2, 0618e3a) | 2 — reference application and scenario runner | `examples/shared-domain` (recipe catalogue, four tools, in-memory and persistent repositories, committed-operation ledger); `evaluation/` scenario runner over JSON scenario files with Kotlin predicates; JVM runner | A wrong final plan fails even when the model claims success; the initial scenario set runs with the scripted adapter on every PR. `./gradlew :evaluation:test` and `./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"` (eleven scenarios, exit 0) |
| **2.1** — done pending merge of PR #6 | 3 — one real model adapter, protocol replay, and a minimal Swift spike | `pizco-model-http`: OpenAI-compatible chat completions with streaming SSE and tool calls, injected Ktor client; fixture recorder/replayer below `ModelEvent`; local HTTP fault server; credential-gated live smoke; a minimal Swift export/consumption spike (R-45) alongside the HTTP adapter, to challenge Kotlin-only signatures before the API expands further | `pizco-model-http` builds and runs its protocol tests on JVM, Android host, iOS, macOS and JS; the fault server (JVM, real sockets) produces the specified `ModelFailure` codes; every committed fixture replays offline through the real decoder under four chunkings and an altered outbound context fails with a diff; the live smoke is reported as skipped without credentials, never as passed; the Swift executable probe asserts a deterministic scripted result and `direct-probe.log` records the direct-export limitations ([ADR 0006](decisions/0006-http-adapter-and-swift-probe.md)). `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosArm64MainKlibrary iosSimulatorArm64Test macosArm64Test jsNodeTest`, `spikes/swift-probe/run.sh`, and `./gradlew :evaluation:run --args="--scenarios evaluation/scenarios --adapter http"` (exit 2, unconfigured). **Not yet evidenced:** no live-provider round trip has been run and no real captured interaction exists. Every committed fixture is synthetic (authored by the real encoder, `synthetic: true`), and the live smoke's evidence in this PR is its skip path. A maintainer-run configured live smoke — `PIZCO_HTTP_BASE_URL`, `PIZCO_HTTP_MODEL`, `PIZCO_HTTP_API_KEY` with `PIZCO_HTTP_RECORD_DIR` — is what closes both, and the recording it writes is reviewed and committed as a separate manual step |
| **2.2** | 4 — initial live task set | ~20 reviewed tasks; reference model vs. locally served small model; controlled comparisons; per-task and aggregate reports with the strategy's measures | Published report with attempts, variability, and resource measurements; inference mode labelled |
| **3** | 5 — Swift and Android consumption | `pizco-interop-apple` XCFramework + Swift facade; Android example with caller-owned scope; host-authored tool, cancellation, restart; then embedded inference on named devices | Packaged-artifact consumers pass the consumer subset; device measurements recorded |
| **4** | 6 — broaden evidence | Generated operation sequences with an independent reference model; browser runner and consumer; held-out 100-task corpus | Brief's release gates have evidence |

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

## Decisions taken for this roadmap

- **Scenario format is JSON, not YAML** (R-38): kotlinx.serialization is already a core dependency; adding a YAML parser buys nothing. The strategy's YAML example is illustrative and maps one-to-one.
- **First remote protocol is OpenAI-compatible chat completions** (R-39): it serves both hosted providers and locally served models (llama.cpp server, Ollama, vLLM), which Layer 3 needs for the small-model comparison. Anthropic and others are later adapters behind the same `ModelAdapter` contract.
- **Barrier fixtures live in `pizco-testing`** (R-40): `BarrierStore` and `BarrierTool` pause at the six named points (write starts, domain commits, tool returns, persistence begins, persistence commits, result event delivered) and release on demand; tests never use sleeps to create races.
- **Committed-operation ledger is domain code**, not runtime state (strategy): the dinner planner records every committed `save_plan` operation in its repository so tests can assert effects independently of runtime action records.
- **Process-death recovery is labelled separately** from session recreation; only milestone 3 can claim it. Milestone 2's JVM file repository is labelled "application restart on JVM" and claims no power-loss durability (R-48).
- **Transcript growth bounding (R-20/R-50) shipped as its own PR** between milestone 2 and milestone 2.1 (PR #5, R-57): a context-window policy deserved its own review rather than a footnote inside a two-module milestone.
