# M2.2 — Initial Live Task Set Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver the twenty-task live corpus, the clarification driver with `HUMAN_REVIEW`, evidence predicates that defeat vacuous completions, the state-dependent and baseline variants, a sequential `LiveRunner` with complete attempt records and dispositions, manifest-checked comparisons, JSON + Markdown reports, and the CLI — all in `evaluation`, with `seed` and response-metadata capture added to `pizco-model-http`. The maintainer then runs the report sets locally and commits them.

**Architecture:** `evaluation` gains a `live` package layered on the existing `ScenarioRunner`/`ScenarioAdapters`/`Grading`: `ClarificationDriver` (frozen shapes), `EvidencePredicates` (trace + ledger), `StateDependentDinnerPolicy` + `SaveGate` (host-owned observer), `DeterministicPlanner`, `LiveRunner` (per-attempt adapter, timestamps, disposition, sampled heap), `Manifest`/`RunSet`/`AttemptRecord` models, `ReportWriter` (JSON, `SUMMARY.md`, `COMPARE.md`). Core untouched.

**Tech Stack:** as the repo; JVM-only `evaluation` module; kotlinx.serialization; existing Ktor adapter.

**Spec:** `docs/superpowers/specs/2026-09-10-m2-2-live-task-set-design.md` (binding, review corrections applied). Working agreements: `AGENTS.md`.

## Global Constraints

- Only `evaluation` and `pizco-model-http` change (`pizco-model-http`: `OpenAiChatConfig.seed`, request body `seed`, and exposure of the response's `system_fingerprint` through a generic hook — nothing dinner-specific). `pizco-core`, `pizco-testing`, `examples/` unchanged.
- Text is never graded. Evidence predicates operate on the event trace and ledger only.
- `HUMAN_REVIEW` is a third status; never folded into pass/fail; denominators always include it.
- Dispositions are orthogonal to status; infrastructure failures and harness defects are never model failures.
- Sequential execution: one attempt at a time; models never interleave.
- Every unavailable measurement is a labelled string, never a zero.
- CI runs only scripted tests and the deterministic baseline over the corpus; no live calls.
- ktfmt, conventional commits, no AI attribution trailers, every documented command was run.
- Verification per task: `./gradlew ktfmtCheck :evaluation:test :pizco-model-http:jvmTest`; after Task 1 also the module matrix for `pizco-model-http` (`testAndroidHostTest iosSimulatorArm64Test macosArm64Test jsNodeTest` for that module) since its commonMain changes.

---

## File structure

```
pizco-model-http/src/commonMain/.../OpenAiChatConfig.kt   + seed: Int?
                                     RequestEncoder.kt     + "seed"
                                     OpenAiChatAdapter.kt  + ResponseMetadataSink? (fingerprint)  [generic]
evaluation/tasks/*.json (20) + HELD_OUT.md
evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/
  TaskMetadata.kt        Scenario extensions: category, heldOut, servingsStated, clarification, baseline (+ Expectation evidence fields)
  ClarificationDriver.kt shapes, version, HUMAN_REVIEW decision
  EvidencePredicates.kt  clarificationBeforeMutation, committedSequence (wired into Grading via Observed extensions)
  Variants.kt            Variant, SaveGate, StateDependentDinnerPolicy, DeterministicPlanner
  Records.kt             AttemptRecord, Disposition, Sampling, ModelRecord, Hardware, Manifest, RunSet
  ModelInfo.kt           Ollama /api/tags + /api/ps probe (optional), hardware probe, heap sampler
  LiveRunner.kt          per-attempt orchestration, timestamps, disposition, warm-up
  ReportWriter.kt        JSON, SUMMARY.md, COMPARE.md + manifest compatibility check
  LiveCli.kt             `live` and `compare` subcommands (Main.kt dispatches)
evaluation/src/test/.../live/*Test.kt  (per spec §8)
docs/decisions/0007-initial-live-task-set.md, rulings.md (R-64…), README.md, roadmap.md
```

---

### Task 1: Adapter sampling fields and response metadata (pizco-model-http)

**Files:** `OpenAiChatConfig.kt` (+ `seed: Int? = null`), `RequestEncoder.kt` (+ `"seed"` when set), `OpenAiChatAdapter.kt` (+ `public fun interface ResponseMetadataSink { fun onMetadata(metadata: ResponseMetadata) }`, `public data class ResponseMetadata(val systemFingerprint: String?, val model: String?)`, optional constructor parameter `metadataSink: ResponseMetadataSink? = null`, invoked once per response from the first chunk carrying `system_fingerprint`/`model`); `Wire.kt` (`ChatChunk.systemFingerprint` via `@SerialName("system_fingerprint")`, `model`).
**Tests:** `RequestEncoderTest.seedSentWhenSet` / `seedAbsentWhenNull`; `OpenAiChatAdapterTest.metadataSinkReceivesFingerprintOnce` (MockEngine chunk with `system_fingerprint: "fp_test"`) and `metadataSinkAbsentFingerprintIsNull`.
**Verify:** module matrix.
- [ ] Commit: `feat(http): seed sampling field and response metadata sink`

### Task 2: Task metadata, evidence predicates, wrong drivers

**Files:** `live/TaskMetadata.kt` — extend `Scenario` (in `Scenario.kt`, additive optional fields): `category: TaskCategory?`, `heldOut: Boolean = false`, `servingsStated: Boolean = true`, `clarification: ClarificationSpec?` (`answers: Map<String, String>`, `maxInteractions: Int = 2`), `baseline: BaselineSpec?` (`planId, tags, maxPrepMinutes, count, servings`); extend `Expectation`: `clarificationBeforeMutation: Boolean?`, `committedSequence: List<Checkpoint>?` (`revision: Int?, servings: Int?, tags: List<String>?, recipeCount: Int?`). `live/EvidencePredicates.kt`: extend `Observed` with `trace: List<TraceEntry>` and `awaitingInputIndices` (positions of `AwaitingInput` results relative to trace entries — record the event ordinal of each `AwaitingInput` and of each dispatched `save_plan`) so `clarificationBeforeMutation` = first ask precedes first dispatched save; `committedSequence` matches the ledger in order, checking only given fields; failure details name the violated checkpoint.
**Tests:** `EvidencePredicateTest` per spec §8 plus the three wrong drivers (`silent-stop`, `guessed-servings`, `skipped-first-plan`) run over hand-built sample tasks of each category through `ScenarioRunner` and asserted to fail the right predicates.
- [ ] Commit: `feat(evaluation): task metadata and evidence predicates that reject vacuous completion`

### Task 3: Clarification driver (frozen shapes)

**Files:** `live/ClarificationDriver.kt`: `class ClarificationDriver(answers: Map<String, String>, maxInteractions: Int) { val version = "shapes-v1"; fun decide(question: String): Decision }` with `Decision.Answer(key, text)` / `Decision.HumanReview(reason: compound|alternation|yesno|unmatched|maxInteractions, question)`. Shapes and rejection rules exactly as spec §2. Integrate with the runner in Task 5 (the runner sends the answer or ends the attempt).
**Tests:** `ClarificationDriverTest`: positive shapes, the five negative cases from the spec, compound (two shapes), max interactions, a golden table (`shapes-v1`) of ≥20 questions → decisions that must not change.
- [ ] Commit: `feat(evaluation): frozen clarification shapes with HUMAN_REVIEW`

### Task 4: Variants — state-dependent policy and deterministic baseline

**Files:** `live/Variants.kt`: `enum Variant { ALL_TOOLS, STATE_DEPENDENT_TOOLS, BASELINE }`; `class SaveGate(servingsStated: Boolean) : EventSink` (`candidatesResolved` on `ActionCompleted` for `search_recipes` with ≥1 recipe in the output or `get_recipe` success; `servingsKnown` set by the runner when a `servings` clarification is answered; `saveAppropriate()`; `evidence(): Map<String, Any>`); `class StateDependentDinnerPolicy(delegate: DinnerPolicy, gate: SaveGate) : ExecutionPolicy` (removes `save_plan` from `allowedTools` until appropriate; `decide` delegates); `object DeterministicPlanner { fun adapterFor(task: Scenario): ModelAdapter? }` building the scripted search→save→text sequence from `baseline` (ids taken from the search result at run time via `Dynamic`, first `count` distinct).
**Tests:** `StateDependentPolicyTest` and `DeterministicPlannerTest` per spec §8 (the baseline is exercised over the sample tasks; the corpus check lands in Task 8).
- [ ] Commit: `feat(evaluation): state-dependent tool gate and deterministic baseline planner`

### Task 5: Records, model/hardware probes, LiveRunner

**Files:** `live/Records.kt` (`AttemptRecord`, `Disposition`, `Sampling(requested, confirmed: Map<String,String>)`, `ResponseMetadataRecord`, `ModelRecord(name, digest, quantization, parameterSize, servingConfig)`, `Hardware(arch, cpu, cores, physicalMemoryBytes, osName, osVersion)`, `Manifest`, `RunSet`), `live/ModelInfo.kt` (`OllamaInfoProbe(baseUrl)` → GET `<host>/api/tags` and `/api/ps` with a 3 s timeout, else "unavailable"; `HardwareProbe`; `HeapSampler` sampling every 100 ms in a coroutine), `live/LiveRunner.kt`: per attempt — fresh adapter (`OpenAiChatConfig(temperature = 0.0, seed = seedBase + attemptIndex)`), `ProbeSink` timestamps, run via `ScenarioRunner` with a `ScenarioAdapters` returning the per-attempt adapter and a hook for the clarification driver (the runner's existing conversation loop is extended: on `AwaitingInput` with a `clarification` spec, consult the driver; `Answer` → `send`, `HumanReview` → stop with status `HUMAN_REVIEW`), variant wiring (policy/gate/baseline), disposition mapping per spec §4, measures, warm-up call per model, sequential loops. Extend `ScenarioRunner` minimally (constructor hooks: `policyFactory`, `eventSinkFactory`, `clarification`) without changing its scripted behaviour (all existing tests unchanged).
**Tests:** `LiveRunnerTest` (scripted adapter): three complete records; `HUMAN_REVIEW` counted; measures populated with labels; sequential execution (attempt spans do not overlap); `SamplingRecordTest` (recorded seed == outbound seed via `FixtureRecorder`); `DispositionTest` (transport failure → `INFRASTRUCTURE_FAILURE`; throwing predicate → `HARNESS_DEFECT`).
- [ ] Commit: `feat(evaluation): sequential live runner with complete attempt records and dispositions`

### Task 6: Reports and comparison manifest

**Files:** `live/ReportWriter.kt`: writes `attempt-<task>-<n>.json`, `runset.json`, `SUMMARY.md` (sections per spec §5 incl. "Measurement labels" and held-out); `compare(sets, dimension, allowIncompatible)` → `COMPARE.md` or refusal with differing fields; medians as `min / median / max`.
**Tests:** `ReportWriterTest`, `ManifestCompareTest` per spec §8.
- [ ] Commit: `feat(evaluation): run-set reports, summary markdown and manifest-checked comparisons`

### Task 7: CLI

**Files:** `Main.kt` dispatch to `live/LiveCli.kt`: `live --tasks --model --variant --repeats --out [--seed-base]` (env-gated; `--model` must equal `PIZCO_HTTP_MODEL`; baseline needs no model), `compare --dimension --sets... --out [--allow-incompatible]`; existing `--scenarios` mode unchanged.
**Tests:** `MainTest` additions: arg parsing for both subcommands; unconfigured `live` → exit 2; `baseline` variant runs without env over a temp task dir with one baseline task and writes the files.
- [ ] Commit: `feat(evaluation): live and compare CLI subcommands`

### Task 8: Corpus, held-out freeze, docs

**Files:** `evaluation/tasks/*.json` (20 per spec §1 distribution, each with `expected` incl. evidence predicates by category; `baseline` blocks on the straightforward tasks and any other task where a deterministic plan is well defined), `evaluation/tasks/HELD_OUT.md`; `TaskCorpusTest` (decodes, distribution, held-out list matches, baseline blocks consistent with predicates, every task passes under the deterministic baseline where applicable and fails under the matching wrong driver); ADR 0007; rulings R-64…; README; roadmap. The commit that adds `HELD_OUT.md` is the freezing commit named in the ADR.
- [ ] Commit: `feat(evaluation): twenty-task live corpus with held-out freeze; ADR 0007`
- [ ] Final: full matrix + `:evaluation:test` green; PR #7 body refreshed; `gh pr ready 7`. The maintainer then runs the report sets (`live` for both models × both variants, `baseline`, `compare`) and commits them under `evaluation/reports/`; 2.2 is done only then.

## Findings log (fill during execution)

| Task | Observation | Decision |
|---|---|---|
| 5 | `TurnEngine` collapses every adapter failure to `RunFailure(model_error)`, so terminal codes cannot drive dispositions | `LiveRunner` wraps the attempt's adapter in `AdapterProbe`, retaining the last `ModelFailure` code (the run stops on the first adapter failure, so it is the terminating one) and classifies from it, only for a `model_error` terminal; core untouched |
| 5 | The eleven scripted scenarios answer a follow-up only on `AwaitingInput`, but a live changed-preference task needs a *new* user turn after the first plan is committed | `Scenario.followUpTurns` (new, defaulted empty) is sent as a new turn after a run ends `Completed`, and only in live mode (`ScenarioRunner(liveTurns = true)`); `conversation` keeps its scripted meaning, so no scripted scenario changes |
| 5 | Under `runTest`, `SamplingRecordTest` recorded zero HTTP interactions and `ModelInfoTest` read every field as "unavailable" | Both the HTTP adapter and the Ollama probe bound their requests with `withTimeoutOrNull`, which virtual time trips before a mock engine can answer; those two tests use `runBlocking`, the scripted ones stay on `runTest` |
| 6 | The manifest's comparison gate listed its fields by hand, so a field added to `Manifest` would silently stop being compared | The gate enumerates `Manifest.serializer().descriptor.elementNames`, exhaustive by construction; `model`/`adapterIdentity` are exempted only for a baseline set (R-72) |
| 7 | `LiveRunner` and `ReportWriter` throw on data errors — a corpus whose tasks disagree about budgets, two task ids that sanitise to one attempt file name — and a stack trace is not an exit contract | One Arrow `catch` boundary in `LiveCli` maps them to one line on stderr and exit 2, distinct from the exit 1 of a refused comparison (R-73) |
| 8 | The deterministic baseline drives the `lose_result_persist` recovery path unchanged: its search → save → text script is the shape the scripted `lost-result-persist` scenario already uses, and the reconciled tool result feeds its third step | The two lost-acknowledgement tasks declare a `baseline` block, so the baseline subset is eight tasks, not six; `TaskCorpusTest` proves both pass through the real `ScenarioRunner` |
| 8 | Ambiguous, changed-preference, missing-recipe and denied-write tasks have no well-defined deterministic plan (the planner never clarifies, revises, or saves under a deny policy) | They declare no `baseline` block; their baseline attempts are recorded `UNSUPPORTED_CAPABILITY` / "not applicable", asserted over the real corpus through the `live --variant baseline` CLI path |
| 8 (review) | Tasks 19 and 20 pinned `saveInvocations: 1`, but a model that correctly re-calls `save_plan` after a lost acknowledgement invokes twice and commits once, so the corpus would have failed the right behaviour | The two lost-acknowledgement tasks grade commits only (`committedSaveOperations` + `planCount` + `revision`); `TaskCorpusTest` asserts `saveInvocations` is absent from them (R-75) |
| 8 (review) | `Expectation.outcome` is non-nullable, so a missing-recipe task cannot encode the spec's "explanation **or** clarification" alternative | The tasks pin `completed`, which is the terminal a live attempt reaches once the clarification driver answers; an unanswerable question ends as `HUMAN_REVIEW`, a status rather than an outcome mismatch (R-74) |
| 8 (review 2) | `ClarificationDriver` matched the whole question as one token bag, so "how many people are adults and how many people are children?" matched `servings` once and was answered — two questions, one answer | The question is split into clauses (`and`, `also`, `plus`, `,`, `;`, `?`) and each is classified alone; more than one match, or more than one question mark, is `compound`. Version bumped to `shapes-v2` (no report set had been published, so v1 pinned nothing) (R-76) |
| 8 (review 2) | The per-attempt adapter, gate and runner were built *outside* the attempt's Arrow `catch`, so a throwing adapter factory escaped `run()` and lost the whole report set | The one boundary now opens before construction; a construction failure is one `HARNESS_DEFECT` record (`unavailable` identity, empty usage) and the run continues. The record's own instruments (`ProbeSink`, `TranscriptSink`, `HeapSampler`) stay outside it: the record needs them regardless and they run no caller code (R-77) |
| 8 (review 2) | `servingConfig` stored the raw `/api/ps` entry including `expires_at`, so two runs of one configuration differed in the manifest and `compare` refused a legitimate variant comparison; and the probe ran before the warm-up, so a just-unloaded model read `unavailable` | `servingConfig` is the key-sorted stable fields only; `expires_at` and the probe time move to `RunSet.servingObservation`, outside `Manifest` and so outside the compare gate; the warm-up runs first for every served variant (R-78) |
| 8 (review 2) | `clarificationBeforeMutation` asked only for *some* `AwaitingInput` before the first save, so a model that asked about servings and guessed three dinners passed task 10, which declares `servings` **and** `count` | The runner records `Observed.answeredKeyOrdinals` (first answered ordinal per key) and the predicate requires every declared key before the first save; the grader passes `task.clarification?.answers?.keys`. New wrong driver `partialClarification` is that model and now fails task 10 on that predicate alone (R-79) |
| 8 (review 2) | Clause splitting alone made "how many people and meals?" a single `servings` answer: the clause after `and` carries the noun but not the interrogative | A clause with no interrogative of its own inherits the preceding clause's, so both nouns match and the question is `compound`; a clause with no noun either ("if any") still matches nothing (R-76) |
| 8 (review 2) | Clause splitting still answered two unsafe shapes: "how many people and, if any, meals?" (the nounless "if any" clause reset the inherited interrogative) and "how many people are you cooking for, and do you have dietary restrictions?" (the second clause carried a noun but no resolvable interrogative and was dropped) | A clause carrying a shape noun is one *requested item* whatever it resolves to; a clause with no shape noun is not a request and changes nothing, inherited state included. More than one request is `compound`, one resolved request is answered, a lone unresolved one is `unmatched` (R-76) |
| 8 (review 2) | `partialClarification` hard-coded task 10, so task 09 (`servings` + `diet`) went uncovered | The driver reads the task's declared answers and `expected` block, so it is the same wrong model on any ambiguous task; `TaskCorpusTest` runs it over both two-key tasks and asserts the unasked key is named |
| 8 (review 3) | A nounless clause was dropped whatever it said, so "how many people and what time should I cook?" was answered `servings`: the unsupported second question vanished | A nounless clause carrying a question marker of its own (a question word, "number of", or a leading auxiliary) is an unresolved request, so the question is `compound`; only a clause with neither a noun nor a marker ("if any", "please", "adults and children included") is ignored, and `any` is not a marker (R-76) |
| 8 (follow-up) | The M2.2 report sets refused both within-model variant comparisons: `size` and `size_vram` were in `STABLE_FIELDS`, but the same weights report a different resident allocation from one load to the next (29224193752 against 34689506964) | Both fields move to `RunSet.servingObservation` beside `expires_at` and the probe time, and `compare` projects each set's stored `servingConfig` through the current stable-field set before diffing, so the committed sets compare without being rewritten (R-78) |

### Live experiment observation (2026-09-10/11)

Executed the five sets at `51d6273` before the later classifier fix landed. All 300 records and
six generated comparisons are in [evaluation/reports](../../../evaluation/reports/README.md).
`/api/ps` resident allocation fields change even after expiry normalization, so both within-model
variant comparisons are explicitly incompatible. Preserve these reports and distinguish observed
allocation from stable configuration in a follow-up. No prompts, tasks or classifier were tuned
during the experiment.
