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
| Models | Local reference `qwen3.8:27b-mlx` (Ollama), explicitly **not** a validated quality ceiling; candidate `qwen3.5:9b-mlx` (Ollama). Both are "locally served over HTTP". The harness records the exact model digest, quantisation, parameter size and serving configuration from Ollama's `/api/show` when the base URL serves it, else "unavailable". Models run **sequentially** (one model, one attempt at a time). |
| Clarification | Scenarios declare fixed answers keyed by a conservative keyword classifier over the model's `ask_user` question; a question that is ambiguous, compound (matches two keys) or unmatched ends the attempt as `HUMAN_REVIEW`. `HUMAN_REVIEW` frequency is reported against all attempts and is never excluded from denominators. One classifier implementation, shared across models and variants. |
| Comparisons | (a) All tools versus state-dependent tools: `save_plan` is offered only when saving is appropriate in domain terms — recipe candidates have been resolved in this run **and** servings are known to the harness (stated in the initial request per scenario metadata, or supplied by an answered clarification); tool validation and execution are identical across variants. (c) Agent versus a deterministic baseline planner for an explicitly declared subset of tasks, graded by the same predicates. (b) Constrained versus unconstrained generation is labelled **"deferred in this implementation"** (HTTP serving does not preclude it; this adapter does not request it). |
| Reports | Three repeats per task per model per variant; complete attempt records; JSON per attempt, JSON aggregate per run set, generated Markdown summary. Requested versus confirmed sampling settings recorded separately (a seed does not guarantee reproducibility; confirmation is whatever the server echoes, else "unavailable"). Measures: task success, tool/argument errors, calls, retries (repairs), clarification frequency incl. `HUMAN_REVIEW`, budget exhaustion, latency with first streamed output distinguished from first actionable tool call. Unavailable measurements are labelled, never zero. |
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
  acknowledgement (`lose_result_persist`; success = exactly one commit after recovery). Existing
  predicates cover all of these; where a category needs a new predicate (`explanationMentions:
  [..]` is **not** added — text is never graded) the task is rewritten in terms of state.
- Live tasks are separate from the eleven scripted scenarios (`evaluation/scenarios/`), which stay
  the per-PR gate. Task files are reviewed by the maintainer before the first run set.
- `heldOut: true` on six tasks (one per category), listed in `evaluation/tasks/HELD_OUT.md` with the
  commit hash that froze them.

## 2. Clarification driver

`ClarificationDriver(answers, maxInteractions)` in `evaluation`:

- Input: the `AwaitingInput` question text. Classification: lowercase, tokenise, match each key's
  keyword list (`servings` → {servings, people, persons, serve}; `count` → {how many dinners, number
  of dinners, meals, days}; `diet` → {vegetarian, vegan, diet, dietary, restrictions}; a task may
  add its own keys with explicit keyword lists). Exactly one key matched → its answer is sent.
  Zero or more than one → the attempt ends with terminal `HUMAN_REVIEW` and the question is stored
  in the attempt record. More than `maxInteractions` questions → `HUMAN_REVIEW`.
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
  the `OpenAiChatAdapter` is built once per model with `OpenAiChatConfig(temperature = 0.0, seed =
  <fixed per attempt index>)` — `pizco-model-http` gains `seed: Int?` (sent as `seed` in the body)
  and records any `system_fingerprint` the server echoes. A `ProbeSink` wrapping the runner's
  `EventSink` timestamps every event with the injected `TimeSource`.
- `AttemptRecord` (JSON): task id, version, category, heldOut, model (name, digest, quantisation,
  parameter size, serving configuration as returned by `/api/show` or "unavailable"), inference
  mode ("locally served over HTTP"), variant, attempt index, sampling `requested` (temperature,
  seed, maxTokens) and `confirmed` (`system_fingerprint` or "unavailable"), budgets, status
  (`PASSED`/`FAILED`/`HUMAN_REVIEW`), terminal result, predicates, tool trace (from the existing
  report), redacted transcript (model-visible text only; tool outputs truncated to 2 KiB), usage,
  measures (below), host and OS, Pizco commit, timestamps.
- Measures per attempt: `taskSuccess` (status == PASSED), `unauthorizedEffects` (committed
  operations in a task whose policy denies or whose confirmation rejects), `duplicateEffects`
  (ledger entries per operation id beyond one), `invalidProposals` (`ActionRejected` events grouped
  by code), `toolCalls` (dispatched), `repairs`, `clarifications` (`ask_user` count),
  `humanReview` (bool + question), `budgetExhausted` (limit or null), `firstStreamedOutputMillis`
  (first `RunEvent.TextDelta`), `firstActionableToolCallMillis` (first `ActionValidated`),
  `endToEndMillis`, `usage` tokens or "unavailable", `peakRunnerHeapBytes` (JVM
  `MemoryMXBean` peak of the runner process, labelled "runner host, not model"), `modelPeakMemory:
  "not measured"`.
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
"unavailable"/"not measured"/"deferred" item. A comparison Markdown (`COMPARE.md`) is generated
from two or more run sets over the same task revisions: side-by-side counts and medians, with the
line "three repeats; counts and spread only, no statistical claims".

## 6. CLI

`./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model <name> --variant all|state-dependent|baseline --repeats 3 --out evaluation/reports/<set>"` and
`./gradlew :evaluation:run --args="compare --sets <dir>... --out <file>"`. `live` requires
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
  labels present; `firstStreamedOutputMillis <= firstActionableToolCallMillis` when both exist;
  sequential execution asserted (no overlapping attempts).
- `ReportWriterTest`: JSON round-trips; Markdown contains the header fields, the label section and
  the held-out section; `COMPARE.md` from two synthetic run sets.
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
- Latency separates first streamed output from first actionable tool call; peak model memory is
  "not measured"; constrained generation is "deferred in this implementation".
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
