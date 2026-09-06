# Roadmap

Status: living document · started 2026-09-06. Binds the [testing strategy](testing-strategy.md)'s implementation order to milestones. Each milestone gets a detailed task plan under `docs/superpowers/plans/` when it starts; this page records scope and the decisions already taken (see `decisions/rulings.md`).

| Milestone | Strategy step | Scope | Exit evidence |
|---|---|---|---|
| **1.2** (in progress, PR #1) | 1 — core regressions as sequence tests | Explicit `Step` results; pure transition module; operation identity and replay barriers; decision identity; deadlines during suspension; barrier fixtures in `pizco-testing`; the twelve Layer-1 sequence rows | `SequenceTest` covers every Layer-1 row with barrier-controlled ordering; PR #1 findings closed |
| **2** | 2 — reference application and scenario runner | `examples/shared-domain` (recipe catalogue, four tools, in-memory and persistent repositories, committed-operation ledger); `evaluation/` scenario runner over JSON scenario files with Kotlin predicates; JVM runner | A wrong final plan fails even when the model claims success; the initial scenario set runs with the scripted adapter on every PR |
| **2.1** | 3 — one real model adapter and protocol replay | `pizco-model-http`: OpenAI-compatible chat completions with streaming SSE and tool calls, injected Ktor client; fixture recorder/replayer below `ModelEvent`; local HTTP fault server; credential-gated live smoke | A genuine model → tool → model round trip; a captured interaction replays offline; malformed outbound context fails replay assertions |
| **2.2** | 4 — initial live task set | ~20 reviewed tasks; reference model vs. locally served small model; controlled comparisons; per-task and aggregate reports with the strategy's measures | Published report with attempts, variability, and resource measurements; inference mode labelled |
| **3** | 5 — Swift and Android consumption | `pizco-interop-apple` XCFramework + Swift facade; Android example with caller-owned scope; host-authored tool, cancellation, restart; then embedded inference on named devices | Packaged-artifact consumers pass the consumer subset; device measurements recorded |
| **4** | 6 — broaden evidence | Generated operation sequences with an independent reference model; browser runner and consumer; held-out 100-task corpus | Brief's release gates have evidence |

## Decisions taken for this roadmap

- **Scenario format is JSON, not YAML** (R-38): kotlinx.serialization is already a core dependency; adding a YAML parser buys nothing. The strategy's YAML example is illustrative and maps one-to-one.
- **First remote protocol is OpenAI-compatible chat completions** (R-39): it serves both hosted providers and locally served models (llama.cpp server, Ollama, vLLM), which Layer 3 needs for the small-model comparison. Anthropic and others are later adapters behind the same `ModelAdapter` contract.
- **Barrier fixtures live in `pizco-testing`** (R-40): `BarrierStore` and `BarrierTool` pause at the six named points (write starts, domain commits, tool returns, persistence begins, persistence commits, result event delivered) and release on demand; tests never use sleeps to create races.
- **Committed-operation ledger is domain code**, not runtime state (strategy): the dinner planner records every committed `save_plan` operation in its repository so tests can assert effects independently of runtime action records.
- **Process-death recovery is labelled separately** from session recreation; only milestone 3 can claim it.
