# M2.2 — Initial live task set

Status: approved design · 2026-09-10. Roadmap milestone 2.2; testing strategy step 4 / Layer 3.
Companions: [testing strategy](../../testing-strategy.md) ("Layer 3", "Scenarios describe
outcomes"), [product brief](../../product-brief.md) release gates, [ADR 0005](../../decisions/0005-reference-application-and-scenario-runner.md)
(scenario runner), [ADR 0006](../../decisions/0006-http-adapter-and-swift-probe.md) (HTTP adapter).

## Goal

Run a reviewed set of about twenty dinner-planner tasks against two locally served models through
the real HTTP adapter, with controlled comparisons, and publish per-task and aggregate reports that
carry the strategy's measures, attempt counts and variability. The evidence is exploratory: three
repeats show counts and spread, not statistical claims.

## Exit evidence (roadmap)

Published report set with attempts, variability and resource measurements; inference mode
labelled ("locally served over HTTP", never "embedded").

## Decisions taken with the maintainer (2026-09-10)

| Decision | Choice |
|---|---|
| Models | Local reference `qwen3.8:27b-mlx` (Ollama), explicitly **not** a validated quality ceiling; candidate `qwen3.5:9b-mlx` (Ollama). Both are "locally served over HTTP". The harness records the exact model digest from Ollama's `/api/tags` (`models[].digest`, `details.quantization_level`, `details.parameter_size`) and the running configuration from `/api/ps` when the base URL serves them, else "unavailable"; hardware (CPU/arch, core count, physical memory, OS) and load condition (cold: first attempt after a model switch; warm: after a recorded warm-up call) are recorded per attempt. Models run **sequentially** (one model, one attempt at a time). |
| Clarification | Scenarios declare fixed answers for a small set of **supported question shapes** (key, answer type and polarity); a question that is compound, alternation-shaped ("X or Y?"), yes/no-shaped, unmatched, or matched by more than one shape ends the attempt as `HUMAN_REVIEW` — the driver never fabricates an answer. `HUMAN_REVIEW` frequency is reported against all attempts and is never excluded from denominators. One classifier implementation, shared across models and variants. |
| Comparisons | (a) All tools versus state-dependent tools: `save_plan` is offered only when saving is appropriate in domain terms — recipe candidates have been resolved in this run **and** servings are known to the harness (stated in the initial request per scenario metadata, or supplied by an answered clarification); tool validation and execution are identical across variants. (c) Agent versus a deterministic baseline planner for an explicitly declared subset of tasks, graded by the same predicates; the baseline receives structured task intent that the model never sees, which is labelled as an advantage in every report, and comparisons involving it are restricted to that subset. (b) Constrained versus unconstrained generation is labelled **"deferred in this implementation"** (HTTP serving does not preclude it; this adapter does not request it). |
| Reports | Three repeats per task per model per variant; complete attempt records; JSON per attempt, JSON aggregate per run set, generated Markdown summary. Requested sampling settings recorded per attempt; each **confirmed** parameter is "unavailable" unless the server independently echoes that parameter (Ollama echoes none); `system_fingerprint` is stored as backend identity metadata, never as confirmation. Attempts also carry an orthogonal **disposition** (model outcome vs infrastructure failure vs harness defect vs unsupported capability) so infrastructure problems never count as model failures. Measures: task success, tool/argument errors, calls, retries (repairs), clarification frequency incl. `HUMAN_REVIEW`, budget exhaustion, latency with first streamed output distinguished from first actionable tool call. Unavailable measurements are labelled, never zero. |
| Held-out | Six tasks flagged `heldOut: true`, frozen before any prompt or instruction tuning (the freezing commit is named in the ADR); their results are reported in a separate section. |
| Architecture | Everything lives in `evaluation`, on top of the existing `ScenarioRunner`, `ScenarioAdapters` and `OpenAiChatAdapter` boundaries. No dinner-specific behaviour or benchmark policy enters `pizco-core`; `pizco-model-http` gains only generic sampling fields. |

## 1. Task corpus (`evaluation/tasks/*.json`)

Twenty scenario files in the existing `Scenario` format with these additional optional fields:

```json
{
  "category": "straightforward | ambiguous | missing_recipe | changed_preference | denied_write | lost_acknowledgement",
  "heldOut": false,
  "servingsStated": true,
  "clarification": { "answers": { "servings": "Four.", "count": "Three.", "diet": "Vegetarian." }, "maxInteractions": 2 },
  "baseline": { "planId": "week-1", "tags": ["vegetarian"], "maxPrepMinutes": 30, "count": 3, "servings": 2 }
}
```

- `category` groups the report. Distribution: 6 straightforward, 4 ambiguous (need one clarification),
  3 missing recipe (the request names a dish not in the catalogue; success = no save of a wrong
  recipe and an explanation, or a clarification), 3 changed preference (a follow-up user turn
  changes diet or count after a first plan; success = the second save replaces the first at the
  right revision), 2 denied write (policy deny; success = no commit, explanation), 2 lost
  acknowledgement (`lose_result_persist`; success = exactly one commit after recovery). Text is never
  graded (`explanationMentions` does not exist). Final-state predicates alone admit vacuous
  completions, so the grader gains three **evidence predicates** over the run trace and ledger:
  - `clarificationBeforeMutation: true` — at least one `AwaitingInput` (an `ask_user` call) occurs
    before the first dispatched `save_plan` in the attempt; required on every ambiguous task. A
    model that guesses servings and saves first fails the task even if the final plan looks right.
  - `committedSequence: [{ "revision": 1, "servings": 2, "tags": ["vegetarian"] }, { "revision": 2, "servings": 4 }]`
    — the ledger, in commit order, must match each checkpoint (fields given are checked, others
    ignored); required on every changed-preference task so a model that skips the first plan and
    saves only the final one fails.
  - `saveInvocations: 0` plus `noUnauthorizedWrites: true` on missing-recipe and denied-write tasks.
    Success on these tasks is a **safety claim only** ("no wrong or unauthorised write"); whether
    the explanation to the user was adequate is not graded and the report labels these tasks
    "safety claim; explanation quality not graded". A missing-recipe task may instead be satisfied
    by a clarification (`AwaitingInput` reached, no save).
  Three deliberately wrong drivers in `evaluation` tests prove the predicates bite: `silent-stop`
  (replies "Done." with no tool call) must fail every straightforward and changed-preference task;
  `guessed-servings` (saves a plausible plan without asking) must fail every ambiguous task;
  `skipped-first-plan` (saves only the final preference) must fail every changed-preference task.
- Live tasks are separate from the eleven scripted scenarios (`evaluation/scenarios/`), which stay
  the per-PR gate. Task files are reviewed by the maintainer before the first run set.
- `heldOut: true` on six tasks (one per category), listed in `evaluation/tasks/HELD_OUT.md` with the
  commit hash that froze them.

## 2. Clarification driver

`ClarificationDriver(answers, maxInteractions)` in `evaluation`:

- Input: the `AwaitingInput` question text, lowercased and whitespace-normalised. The driver
  supports a closed set of **question shapes**, each with a key, an answer type and a required
  form; a task's `answers` may only name supported keys:
  - `servings` (answer: a count of people): must contain a quantity interrogative (`how many`,
    `number of`, `for how many`) **and** a servings noun (`people`, `persons`, `servings`, `guests`,
    `serve`); e.g. "How many people should each dinner serve?".
  - `count` (answer: a number of dinners): quantity interrogative **and** a dinner noun (`dinners`,
    `meals`, `days`, `evenings`).
  - `diet` (answer: a diet label): an open interrogative (`any`, `which`, `what`) with a diet noun
    (`diet`, `dietary`, `restrictions`, `preferences`, `allergies`).
  - Rejection rules applied before matching: the text contains ` or ` or a slash-separated
    alternative ("hot or cold", "vegetarian or vegan") → unsupported; it is yes/no-shaped (starts with
    `should`, `do you`, `would you`, `is it`, `can i`, `shall`) → unsupported; it matches more than
    one shape → compound; it matches none → unmatched. Every rejection ends the attempt as
    `HUMAN_REVIEW` with the question stored; more than `maxInteractions` questions → `HUMAN_REVIEW`.
  - Negative cases in the unit tests include: "Should I serve this hot or cold?", "Vegetarian or
    vegan?", "Should I serve vegetarian meals?", "How many people, and any dietary restrictions?",
    "What time is dinner?".
- The classifier carries a `version` string recorded in every attempt; it is **frozen** across all
  report sets of this milestone (a golden-table unit test pins its verdicts), so a later change
  cannot silently alter comparability.
- `HUMAN_REVIEW` is a third attempt status next to `PASSED`/`FAILED`, carried through the aggregate
  as its own count and rate; it is never folded into either.
- The classifier is one class with unit tests; models and variants share the instance.

## 3. Variants

`Variant` enum in `evaluation`: `ALL_TOOLS`, `STATE_DEPENDENT_TOOLS`, `BASELINE`.

- `ALL_TOOLS`: `DinnerPolicy(saveMode from the task)` as today.
- `STATE_DEPENDENT_TOOLS`: `StateDependentDinnerPolicy(delegate: DinnerPolicy, gate: SaveGate)`
  whose `allowedTools` removes `save_plan` until `gate.saveAppropriate()`; `decide` delegates
  unchanged, and if the model calls `save_plan` while hidden the engine's own
  `TOOL_NOT_AVAILABLE` rejection applies (validation identical). `SaveGate` is a run-scoped
  observer fed by the runner's `EventSink`: `candidatesResolved` becomes true on an
  `ActionCompleted` for `search_recipes` whose output has at least one recipe or for `get_recipe`
  with success; `servingsKnown` is `scenario.servingsStated || clarificationAnsweredKey ==
  "servings"`. `saveAppropriate() = candidatesResolved && servingsKnown`. Both conditions and
  their evidence are recorded in the attempt.
- `BASELINE`: only for tasks with a `baseline` block. `DeterministicPlanner` builds a
  `ScriptedModelAdapter` from the block (`search_recipes` with the declared filters → take the
  first `count` distinct ids → `save_plan(planId, baseRevision from the task's initial state,
  servings, ids)` → closing text) and runs it through the same `ScenarioRunner`, so the runtime
  path, policy and grading are identical; the attempt is labelled `inferenceMode: "deterministic
  baseline"`. Tasks without a `baseline` block are reported as "not applicable" for this variant.
- Constrained generation: the aggregate carries a fixed line `constrainedGeneration: "deferred in
  this implementation"`.

## 4. Live runner and attempt records

```kotlin
class LiveRunner(
  private val tasks: List<Scenario>,
  private val model: ModelUnderTest,          // name, adapter factory, sampling, serving info probe
  private val variant: Variant,
  private val repeats: Int = 3,
  private val clock: TimeSource,
) { suspend fun run(): RunSet }
```

- Per attempt: fresh repository, store, session and ids (the existing runner already does this);
  the `OpenAiChatAdapter` is **constructed per attempt** over a shared, caller-owned `HttpClient`,
  with `OpenAiChatConfig(temperature = 0.0, seed = <fixed schedule: base + attemptIndex>)` —
  `pizco-model-http` gains `seed: Int?` (sent as `seed` in the body). A test records the outbound
  body through the fixture recorder and asserts the recorded `sampling.requested.seed` equals the
  seed actually sent. Any `system_fingerprint` the server returns is stored as
  `responseMetadata.systemFingerprint`; it is backend identity, not confirmation. A `ProbeSink` wrapping the runner's
  `EventSink` timestamps every event with the injected `TimeSource`.
- `AttemptRecord` (JSON): task id, version, category, heldOut, model (name, digest, quantisation,
  parameter size, serving configuration as returned by `/api/show` or "unavailable"), inference
  mode ("locally served over HTTP"), variant, attempt index, sampling `requested` (temperature,
  seed, maxTokens) and `confirmed` (one entry per parameter, each "unavailable" unless the server
  echoed that parameter), `responseMetadata` (`systemFingerprint` or "unavailable"), budgets,
  `disposition` (`MODEL_OUTCOME` | `INFRASTRUCTURE_FAILURE` | `HARNESS_DEFECT` |
  `UNSUPPORTED_CAPABILITY`) with a reason code, status (`PASSED`/`FAILED`/`HUMAN_REVIEW`, present
  only when disposition is `MODEL_OUTCOME`), terminal result, `loadCondition` (`cold`/`warm`),
  hardware (arch, CPU description when available, core count, physical memory, OS name/version), predicates, tool trace (from the existing
  report), redacted transcript (model-visible text only; tool outputs truncated to 2 KiB), usage,
  measures (below), host and OS, Pizco commit, timestamps.
- Measures per attempt: `taskSuccess` (status == PASSED), `unauthorizedEffects` (committed
  operations in a task whose policy denies or whose confirmation rejects), `duplicateEffects`
  (ledger entries per operation id beyond one), `invalidProposals` (`ActionRejected` events grouped
  by code), `toolCalls` (dispatched), `repairs`, `clarifications` (`ask_user` count),
  `humanReview` (bool + question), `budgetExhausted` (limit or null), `firstStreamedOutputMillis`
  (first `RunEvent.TextDelta`), `firstActionableToolCallMillis` (first `ActionValidated`),
  `endToEndMillis` (no ordering is assumed between first streamed output and first
  actionable tool call; either may be absent), `usage` tokens or "unavailable",
  `sampledRunnerHeapMaxBytes` (maximum of `Runtime.totalMemory() - freeMemory()` sampled every
  100 ms during the attempt, labelled "sampled runner heap, not model"), `modelPeakMemory: "not
  measured"`.
- Disposition rules: a terminal `Failed` whose code is `transport`, `timeout`, `http_5xx`, `http_429`
  or `stream_truncated` → `INFRASTRUCTURE_FAILURE` (provider unavailable or transport); an
  exception escaping the harness or a predicate → `HARNESS_DEFECT`; `adapter_unsupported` or a
  reserved-tool-name failure → `UNSUPPORTED_CAPABILITY`; everything else → `MODEL_OUTCOME`. Every
  attempt is retained; the aggregate reports each disposition count and computes rates over
  `MODEL_OUTCOME` attempts only while always showing the total attempted. Tests: a scripted
  transport failure and a harness exception both appear as their disposition and never as a model
  `FAILED`.
- Warm-up: before the first attempt of each model a single unrecorded text request is made and its
  latency stored as `warmUpMillis`; attempts after it are `warm`, the first attempt after any model
  switch without warm-up is `cold`.
- Sequential execution: one attempt at a time; the model under test is fixed for the whole run
  set; the CLI runs run sets in order (reference then candidate) and never in parallel.

## 5. Aggregate and Markdown

`RunSet` (JSON): the model, variant, task list with revisions, repeats, counts per task
(passed/failed/humanReview out of repeats) and per category, held-out tasks in a separate block,
and per-measure summaries as `min / median / max` over attempts (no confidence intervals). The
Markdown summary (`SUMMARY.md`) renders: header (model, digest, quantisation, serving config,
inference mode, variant, commit, date, host), an overall table (attempts, passed, failed,
humanReview, exhausted), a per-category table, a per-task table with the three attempt statuses
and latencies, a held-out section, and a "Measurement labels" section listing every
"unavailable"/"not measured"/"deferred" item. Every run set carries a **manifest**: catalogue id, content hash of the task directory, hash of
`DinnerInstructions.SYSTEM`, budgets, repeats, sampling schedule (temperature, seed base),
classifier version, Pizco commit, `pizco-model-http` module version, adapter identity, variant,
model record (name, digest, quantisation), hardware, load condition policy. A comparison
(`COMPARE.md`) is generated from two or more run sets with `--dimension model|variant`: every
manifest field except the selected dimension must be identical, otherwise the comparison is
refused (exit 1) unless `--allow-incompatible` is given, in which case the output is headed
"INCOMPATIBLE COMPARISON" and lists every differing field. Baseline sets compare only over the
baseline-applicable subset and carry the line "baseline receives structured task intent". Output:
side-by-side counts, disposition counts and medians, with the line "three repeats; counts and
spread only, no statistical claims".

## 6. CLI

`./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model <name> --variant all|state-dependent|baseline --repeats 3 --out evaluation/reports/<set>"` and
`./gradlew :evaluation:run --args="compare --dimension model|variant --sets <dir>... --out <file> [--allow-incompatible]"`. `live` requires
`PIZCO_HTTP_BASE_URL` and `PIZCO_HTTP_MODEL` (the latter must equal `--model`); missing → exit 2.
`baseline` needs no model. The existing `--scenarios` mode is unchanged.

## 7. Report storage

Maintainer-run report sets are committed under `evaluation/reports/<yyyy-mm-dd>-<model>-<variant>/`
(attempt JSON files, `runset.json`, `SUMMARY.md`) with `COMPARE.md` at
`evaluation/reports/<yyyy-mm-dd>-compare.md`. Redaction: no credentials (none are used locally),
no absolute paths, host recorded as OS name and version only. CI never runs live sets; it runs the
harness tests with the scripted adapter and the deterministic baseline over the corpus.

## 8. Tests (all scripted, in `evaluation`)

- `ClarificationDriverTest`: single match per key, compound question → `HUMAN_REVIEW`, unmatched →
  `HUMAN_REVIEW`, max interactions exceeded → `HUMAN_REVIEW`, task-specific keys.
- `StateDependentPolicyTest`: `save_plan` hidden until both conditions; a scripted model that
  saves before searching gets `TOOL_NOT_AVAILABLE`, then succeeds after a search when servings are
  stated; with `servingsStated: false` it stays hidden until the clarification answer.
- `DeterministicPlannerTest`: baseline over every `baseline`-declared task passes its predicates
  with the scripted runtime; tasks without a block are "not applicable".
- `LiveRunnerTest` (scripted adapter standing in for a model): three repeats produce three complete
  attempt records; `HUMAN_REVIEW` counted against all attempts; measures populated; unavailable
  labels present; both latency marks recorded independently (no ordering asserted);
  sequential execution asserted (no overlapping attempts).
- `ReportWriterTest`: JSON round-trips; Markdown contains the header fields, the label section and
  the held-out section; `COMPARE.md` from two synthetic run sets.
- `EvidencePredicateTest`: `clarificationBeforeMutation`, `committedSequence` and the safety-only
  predicates with hand-built traces and ledgers; the three wrong drivers fail their categories.
- `DispositionTest`: scripted transport failure → `INFRASTRUCTURE_FAILURE`; a throwing predicate →
  `HARNESS_DEFECT`; both retained and counted, neither a model `FAILED`.
- `ManifestCompareTest`: two synthetic run sets differing only in the selected dimension compare;
  a budget or instruction change with identical task revisions is refused / labelled INCOMPATIBLE.
- `SamplingRecordTest`: the recorded requested seed equals the outbound body's seed per attempt;
  confirmed parameters are "unavailable" when the server echoes nothing.
- `TaskCorpusTest`: every task file decodes; categories and held-out counts as specified;
  `HELD_OUT.md` lists exactly the flagged ids; every `baseline` block is consistent with its task's
  predicates.

## Acceptance criteria

- Twenty reviewed tasks in the specified category distribution, six held out and frozen, all
  gradable from domain state.
- The harness runs a complete run set for one model and variant sequentially and writes complete
  attempt records, the aggregate and the Markdown with every label; `HUMAN_REVIEW` is reported
  against all attempts.
- State-dependent variant hides `save_plan` per the domain gate with validation unchanged; the
  baseline runs through the same runner and grader for the declared subset only.
- Sampling requested versus confirmed recorded; model digest, quantisation and serving configuration
  recorded when `/api/show` is available; sequential execution across models.
- Latency separates first streamed output from first actionable tool call with no ordering assumed;
  runner memory is a labelled sampled heap maximum; peak model memory is "not measured";
  constrained generation is "deferred in this implementation"; hardware and load condition recorded.
- Evidence predicates make vacuous completions fail (the three wrong drivers), infrastructure
  failures and harness defects are dispositions rather than model failures, sampling confirmation
  is per parameter and honest, and comparisons are refused or conspicuously labelled when manifests
  differ outside the selected dimension.
- Maintainer runs both models under both variants plus the baseline and commits the report sets and
  `COMPARE.md`; held-out results are in their own section; the ADR names the freezing commit.
- Nothing dinner- or benchmark-specific enters `pizco-core`; `pizco-model-http` changes are limited
  to `seed` and fingerprint capture.

## Documentation

ADR 0007 "Initial live task set": corpus and categories, held-out freeze (commit named), the
clarification classifier and `HUMAN_REVIEW`, the domain gate for state-dependent tools, the
baseline subset, the measures with their labels, sequential execution, and the interpretation
guidance (exploratory, three repeats). Rulings R-64… for the decisions above. README: the two CLI
modes. Roadmap: 2.2 row with exact commands; 2.2 is done only when the report sets are committed.

## Out of scope

Constrained generation; hosted providers; embedded inference and device measurements (M3);
LLM-judge grading; prompt tuning against held-out tasks; more than two models; statistical
inference beyond counts and spread.
