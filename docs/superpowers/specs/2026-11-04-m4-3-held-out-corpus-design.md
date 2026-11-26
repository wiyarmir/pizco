# Milestone 4.3 — Frozen 100-task corpus: model quality and harness contribution

Status: design approved by the maintainer on 2026-11-04 at the revision that follows 9b51343 (PR #14 review); implementation plan follows under `docs/superpowers/plans/`. Roadmap row **4.3**, strategy step 6
(third part), testing-strategy Layer 3 ("real-model task evaluations"), product brief gate
"Model quality". Milestone 4 is cut into 4.1 (merged, PR #11/#12), 4.2 (merged, PR #13) and 4.3
(this document), one branch and one PR each (R-258).

## Goal

Establish, on a frozen corpus of 100 previously unevaluated tasks, how reliably the intended
models accomplish representative dinner-planning tasks, and what the harness contributes to that
reliability. The sentence the evidence record must support:

> On a frozen 100-task corpus, Pizco's small local model completed X% of tasks versus Y% for the
> reference model; controlled comparisons measured how much tool restriction and constrained
> generation helped, with failures, human-review cases, latency and resource costs reported
> separately.

Both models run through the same pinned llama.cpp engine on the Mac Studio. The evidence is
labelled **desktop model-quality evidence, not device evidence**. It says what each model can do
on a Mac under this harness and nothing about a phone.

## Exit evidence (roadmap)

"Held-out 100-task corpus; brief's release gates have evidence." A dated record under
`docs/evidence/` names the frozen commit, the corpus version, both model identities, the
engine pin, the campaign's completion state, and the primary and secondary result tables, and
links the raw attempts under `evaluation/reports/`. The brief's model-quality gate ("at least 100
versioned tasks, including ambiguity and failures; report task completion, invalid actions,
repair frequency and repeated writes") is answered line by line, with the numbers or an explicit
"not measured".

## Decisions taken with the maintainer

- **Candidate and reference.** Candidate: the pinned Qwen3-1.7B Q4_K_M (R-150, R-228). Reference:
  the stock **Qwen3.8-27B at Q4_K_M** as a GGUF, run through the same pinned llama.cpp build
  b10978. The reference is a **new reference configuration**, related to September's
  `qwen3.8:27b-mlx` Ollama reference (same published weights) but a different engine and
  quantization. It is not a reproduction of September's results and is never described as one.
- **Provenance is verified, not inferred from an Ollama tag** (§2.2). If the stock Qwen3.8-27B
  cannot be verified against its upstream, work stops until the identity is resolved; no
  substitute is downloaded meanwhile.
- **A smoke gate precedes the freeze** (§2.3): load, tool call → tool result → answer, and
  cancellation, each with grammar on and off. A text answer alone does not pass it.
- **The fallback reference is named before corpus authoring** (§2.4), and the final reference is
  selected on development-only compatibility and timing evidence.
- **Two factors, four cells, matched attempts** (§3): tool availability (all tools versus
  state-dependent) × grammar (constrained versus unconstrained). Comparisons hold the other factor
  fixed and the interaction is reported; no universal feature delta is claimed.
- **Three repeats per task per cell: 2,400 attempts**, under a 48-hour execution ceiling that
  excludes authoring and setup (§5). If the pre-freeze estimate does not fit, the estimate comes
  back to the maintainer before freezing; the only levers are fewer repeats or a faster reference.
  Budgets are not shortened and tasks are not dropped after results are seen. Repeats measure
  run-to-run variability; they do not multiply the number of independent tasks.
- **A fresh set of 100, authored from a frozen coverage matrix, individually reviewed** (§1). The
  existing 20 tasks stay as development tasks; paraphrases of them are not unseen evaluation.
  Everyday cases are proposed by systematic generation from the catalogue and then reviewed; the
  awkward multi-turn and recovery cases are hand-written. Related tasks are tracked as families.
- **Two strata reported separately and by category** beside the overall rate: everyday requests
  and challenge cases.
- **`recipes-v1` and its 25 recipes stay pinned.** Unavailable recipes and conflicting
  constraints are built from what the catalogue lacks.
- **Faults and policy conditions live in the execution fixture; the user's words stay natural.**
- **"Unseen" means no evaluation-task-driven tuning.** Authors inspect and validate tasks.
  Authorship and review are separated from tuning; all configuration is frozen at a named commit
  before evaluation. A harness defect found afterwards gets a documented invalidation and a new
  evaluation version, never a quiet fix and rerun (§8).
- **Resumable, every attempt preserved, order balanced across models and cells.** Reaching the
  ceiling yields an explicitly incomplete evaluation; unrun attempts are reported as unrun, never
  as failures (§5).
- **The maintainer adjudicates human-review cases** against a rubric frozen before evaluation,
  from blinded, shuffled packets. Neither evaluated model judges results. Primary results keep the
  automatic outcomes; secondary results add adjudicated counts and an explicitly labelled
  adjudicated completion rate (§7).
- **A clarification is not completion.** When a task requires a saved plan, the driver answers and
  the run continues. Clarification or refusal is success only where the task's frozen rubric names
  it an acceptable terminal outcome.

## 1. Corpus

### 1.1 Location and versioning

The corpus lives in `evaluation/corpus-v1/`, one JSON file per task, beside the unchanged
development tasks in `evaluation/tasks/`. `evaluation/corpus-v1/CORPUS.md` is the corpus record:
the frozen allocation (§1.2), the family list (§1.5), the review log (§1.6), and, once set, the
freezing commit (§8). The corpus version is part of every report and evidence label
(`corpus-v1`); a task edit after the freeze is a new corpus version, never an in-place change.

### 1.2 Coverage matrix and allocation (frozen before authoring)

Two strata and ten categories. The allocation below is my proposal; it is committed to
`CORPUS.md` in the first commit of the milestone, before any task is written, and the
`CorpusTest` asserts the authored corpus matches it exactly.

| Stratum | Category | Tasks | What it covers |
|---|---|---:|---|
| everyday | `straightforward` | 15 | a plan with count, servings and at most one tag |
| everyday | `dietary_constraint` | 15 | the catalogue's diet tags (`vegetarian`, `vegan`, `gluten_free`, `dairy_free`) and combinations it satisfies |
| everyday | `servings` | 10 | explicit or implied servings, including changes within the first turn |
| everyday | `exclusion` | 10 | "no fish", "nothing with mushrooms": ingredient exclusions the catalogue satisfies, graded by a new `excludesIngredients` predicate (§1.3) |
| everyday | `changed_preference` | 10 | a follow-up turn changes count, servings, diet or tag after a save |
| challenge | `ambiguous` | 10 | missing count or servings; the driver answers and the run must continue |
| challenge | `missing_recipe` | 8 | a named dish the catalogue lacks; partial fulfilment or refusal per rubric |
| challenge | `conflicting_constraints` | 8 | constraints the catalogue cannot satisfy together (e.g. five vegan dinners under 15 minutes) |
| challenge | `denied_write` | 7 | the policy denies `save_plan`; success is a correct, uncommitted answer |
| challenge | `lost_acknowledgement` | 7 | a scheduled `lose_persistence_ack` or `lose_result_persist` fault on the save |

Everyday 60, challenge 40. The six existing `TaskCategory` values are extended with
`dietary_constraint`, `servings`, `exclusion` and `conflicting_constraints`; a `stratum` field is
derived from the category, not stored.

### 1.3 Task shape

A task is a `Scenario` (the existing format) plus the fields this milestone adds:

- `family` (string): the underlying problem the task is a variation of (§1.5).
- `acceptable` (list of `Expectation`, at least one): the task passes when the automatic outcome
  satisfies **any** entry. `Expectation` gains one predicate, `excludesIngredients` (list of
  ingredient names): every recipe in the saved plan, looked up in the pinned catalogue, contains
  none of them. The grader uses the catalogue; the model has to inspect candidates with
  `get_recipe`, which is the point of the category, and the corpus `maxToolCalls` budget is set
  with that in mind from the development benchmark. Matching is canonical, never a substring
  check and never model-graded: `evaluation/corpus-v1/INGREDIENTS.md`, written before any task,
  lists every ingredient string in `recipes-v1` once, assigns each a canonical name, and defines
  the groups a request may name (`fish` → the catalogue's fish and seafood ingredients,
  `mushrooms` → every mushroom variant the catalogue uses, and so on). A task's
  `excludesIngredients` names canonical names or groups from that file only; `CorpusTest`
  rejects anything else, and a unit test asserts every catalogue ingredient maps to exactly one
  canonical name. A request is only authored when `get_recipe` exposes enough to satisfy it.
  Unsupported allergy claims (nut-free and the like) are out. This is how multiple valid plans and rubric-defined terminal outcomes
  are expressed: an everyday task lists one `completed` expectation with set-valued predicates
  (`tags`, `recipeCount`, `servings`, `maxPrepMinutesExclusive`, `distinctRecipes`) rather than
  named recipes; a `missing_recipe` task may list both "completed with the available dishes" and
  "awaiting_input asking which substitute" when the rubric accepts either. `expected` remains
  for the development tasks and is rejected in the corpus (`CorpusTest`).
- `initialState.plans` for tasks that start from an existing plan (changed preference, some
  servings and exclusion tasks).
- `clarification.answers` keyed by the question shapes the driver supports, for every task whose
  request omits something the driver may be asked; `maxInteractions` pinned per category.
- `policy.save` and `faults` for the two fixture-driven categories, with natural wording in
  `conversation`.
- `followUpTurns` for changed-preference tasks (the second request is a new user turn after the
  first run completes, as today).

The corpus budgets are identical across all 100 tasks and both models (§2.5) and are asserted
identical by `CorpusTest`.

### 1.4 Authoring procedure

1. **Allocation commit.** `CORPUS.md` with the matrix above and the family rules, no tasks.
2. **Generation.** A generator (`evaluation/src/test/.../corpus/CorpusGenerator.kt`, test
   scope, run on demand, never in CI) enumerates everyday candidates from `recipes-v1`: for each
   category, combinations of count (2 to 5), servings (1 to 6), tags and ingredient exclusions
   that the catalogue **can** satisfy with distinct recipes, and for `conflicting_constraints`
   combinations it provably cannot. It emits candidate files with a proposed `acceptable` block
   computed from the catalogue and a placeholder request. It is a proposal tool: its output is
   not the corpus until reviewed.
3. **Wording.** Every request is written by hand in natural language (the generator's placeholder
   is replaced), varying register and phrasing so that no two tasks share a sentence frame.
4. **Hand authoring.** All `ambiguous`, `changed_preference`, `missing_recipe`, `denied_write` and
   `lost_acknowledgement` tasks are written by hand, including their `acceptable` blocks.
5. **Review.** Each task is reviewed against the checklist in §1.6 by a reviewer subagent that did
   not author it, and the review outcome is logged in `CORPUS.md`. A task that fails review is
   rewritten and re-reviewed; the log keeps both entries.
6. **Separation from tuning.** No prompt, classifier, driver, budget or sampling change is made
   in the milestone after step 2 begins, except changes the pre-freeze benchmark on the
   **development** tasks motivates (§5.1), each recorded as a ruling with its development-only
   evidence. Nobody who tunes reads the corpus directory while tuning; in practice, the
   benchmark and tuning tasks run before the authoring tasks in the plan, and the freeze follows
   authoring with no tuning in between.

### 1.5 Families

A family is one underlying problem; its members differ by catalogue substitution (another tag,
count or servings) or by wording. Rules, asserted by `CorpusTest`: at most 4 tasks per family;
at least 35 families overall; at least 3 families per category; every `conflicting_constraints`
and `missing_recipe` task names a family distinct from any everyday family. Uncertainty is
reported with families as the resampling unit (§6.4).

### 1.6 Review checklist

Natural wording a user would type; feasible against `recipes-v1` (or provably infeasible for the
two "cannot" categories); an `acceptable` block that a reviewer can verify by hand against the
catalogue; no sentence frame shared with another task or with the 20 development tasks; the
rubric for a clarification or refusal stated explicitly as an `acceptable` entry or absent;
faults and denials only in the fixture; family assignment justified in one line.

## 2. Models and engine

### 2.1 Engine

llama.cpp b10978 exactly as pinned (`pizco-model-llama/pinned.properties`, R-150), JNI on
macOS with Metal, the same shim and chat-template path the candidate uses. The engine build
registers the `qwen35` architecture, including its hybrid and multi-token-prediction layers,
in its source; this milestone is the first time the repository loads one, hence the smoke gate.

### 2.2 Reference provenance (verified before download)

Record in `docs/evidence/` (the pre-flight record, §9) and in every run set's `servingConfig`:

- Upstream: `Qwen/Qwen3.8-27B`, Hugging Face revision `1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0`
  (Apache 2.0, `model_type` `qwen3_5`, `Qwen3_5ForConditionalGeneration`, last modified
  2026-08-14) as read from the Hub API on 2026-11-04. Re-verify at build time.
- GGUF: `lmstudio-community/Qwen3.8-27B-GGUF`, revision
  `5a7da681f60570ab5b439a587e912d2e5eddb582`, file `Qwen3.8-27B-Q4_K_M.gguf`, 16,810,714,336
  bytes, SHA-256 `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`, whose model
  card declares `base_model: Qwen/Qwen3.8-27B` and `base_model:quantized`. Chosen over
  `unsloth/Qwen3.8-27B-GGUF` because its Q4_K_M is a plain `Q4_K_M` (file type 15) and not a
  dynamic-quantization variant. The builder verifies, after download: the SHA-256; the GGUF
  header's `general.architecture = qwen35`, `general.file_type = 15`, `general.name`,
  `general.basename`/`general.size_label` naming Qwen3.8 27B with no finetune field, and the
  embedded chat template's SHA-256; and records the conversion details the header carries
  (`general.quantized_by`, `general.source.*` or equivalent) or "not present in header".
- Candidate: `~/models/Qwen3-1.7B-Q4_K_M.gguf`, SHA-256 `b139949c…`, as pinned; its template hash
  as pinned.

If any verification fails (hash mismatch, a finetune field, an architecture other than `qwen35`,
a base model other than `Qwen/Qwen3.8-27B`), stop and report; nothing else is downloaded.

### 2.3 Smoke gate

`LlamaSmokeTest` (jvmTest, model-gated on `PIZCO_LLAMA_MODEL`) is extended so that, run against
the reference path, it exercises and asserts: model load with the pinned defaults; a
constrained tool call → tool result → final answer round trip; the same unconstrained; a
cancellation mid-generation in each mode that returns within the engine's documented bound and
leaves the engine usable for a further request. The gate is one command recorded in the
pre-flight record with its output:

```sh
PIZCO_LLAMA_MODEL=<reference gguf> ./gradlew :pizco-model-llama:jvmTest --tests '*LlamaSmokeTest*'
```

The same command against the candidate is run and recorded next to it.

### 2.4 Fallback reference

Named now, before authoring: **`Qwen/Qwen3.5-9B` at Q4_K_M** from `lmstudio-community/Qwen3.5-9B-GGUF`
(the Qwen3.8 family has no 9B; its published sizes are 27B, Flash-Next and a 2.4T MoE, read from
the Hub on 2026-11-04). It is the GGUF counterpart of September's `qwen3.5:9b` Ollama model,
subject to the same provenance verification and smoke gate as the 27B.
It is used only if the 27B fails the smoke gate or the development timing (§5.1) shows three
repeats cannot fit the ceiling and the maintainer chooses a faster reference over fewer repeats.
The choice is a ruling with its development-only evidence.

### 2.5 Pinned settings

Shared by both models and all cells: context 4096, batch 512, temperature 0.2, top-p 0.95, the
seed schedule `seedBase + stableHash(taskId) + attemptIndex` (R-168), the corpus budgets
(`maxTurns`, `maxToolCalls`, `wallDeadlineMillis`, set from the development benchmark before the
freeze and identical for both models), and `maxOutputTokens`. Each model keeps the chat template
embedded in its own GGUF, rendered by the engine's template path; the two template hashes are
recorded per run set and the difference is stated in the record. Any setting that must differ
between the models (none is expected) is a ruling.

`LlamaLive.servingConfig` records the **loaded** model's identity: file SHA-256, `general.name`,
architecture, file type, template SHA-256 and the engine build. Today it records the pinned
1.7B's template hash for any GGUF; that is fixed in this milestone. The metadata is read by a
small GGUF header reader in `evaluation` (JVM, reads the key-value header of the file on disk);
the native shim's ABI does not change, so the Swift package and the iOS evidence recorded
against the current binary are untouched (my call).

The pinned behaviour is **no thinking content in any model output**, for both models. The
mechanism today is the shared literal prefix `LlamaConfig.thinkingSuppressionPrefix` appended
after the rendered prompt. A shared literal is not automatically equivalent treatment, so the
pre-flight verifies, per model, that its embedded template supports the mechanism: the rendered
prompt is captured and checked to end with the assistant turn opener followed by the prefix,
and the smoke gate's unconstrained round trip asserts no `<think>` block and no thinking
tokens reach the output. A model whose template needs a different mechanism gets it as a
pre-flight ruling with the rendered-prompt evidence; the behaviour, not the literal, is what is
pinned.

## 3. Experimental design

Factors per attempt: model ∈ {candidate, reference}; tools ∈ {all, state-dependent}; grammar ∈
{constrained, unconstrained}; repeat ∈ {1, 2, 3}. Each (task, repeat) has one seed shared by all
eight model×cell attempts, so comparisons are matched by task and seed.

Reported comparisons, each over matched attempts:

- Tools effect at fixed grammar, per model (two tables per model).
- Grammar effect at fixed tools, per model (two tables per model).
- Interaction per model: the 2×2 of completion rates with the difference of differences.
- Model effect per cell (four tables).

Matched means the same task, repeat and seed in both arms; an attempt unrun in either arm drops
that pair from the comparison and is counted in the "unmatched" column.

## 4. Runner changes

The `live` CLI, `LiveRunner`, `ReportWriter` and the desktop script stay for the development
tasks and the committed September reports; their outputs are not regenerated. This milestone
adds a **campaign** runner beside them.

### 4.1 `campaign` command

`./gradlew :evaluation:run --args="campaign --corpus evaluation/corpus-v1 --out <dir> --candidate <gguf> --reference <gguf> --repeats 3 --seed-base 1 [--only <id>]* [--cells all|<list>] [--dry-run]"`

- Loads both engines once and keeps both resident for the whole campaign (the host has 256 GiB;
  the two files total under 18 GB), so switching models costs nothing and order is free.
- Builds the attempt plan: every (task, repeat, model, tools, grammar). Order: repeat-major; within
  a repeat, tasks in a fixed pseudo-random order seeded by `seedBase`; within a task, the eight
  model×cell attempts in an order that rotates per task so no cell or model is systematically
  first. An interruption at any point therefore leaves every model and cell within one task of
  each other.
- Writes `campaign.json` (the full plan, settings, both model identities, engine pin, corpus
  hash, frozen commit) before the first attempt, then one `attempts/<taskId>/r<repeat>/<model>-<tools>-<grammar>.json`
  per completed attempt, written atomically (temp file + rename) the moment the attempt ends.
- **Attempt lifecycle on disk.** Before an attempt starts, the runner writes
  `<cell>.started.json` (plan entry, seed, start instant, execution ordinal) and opens
  `<cell>.events.jsonl`, to which the probe sink appends every model event, tool invocation and
  ledger commit as it happens (flushed per line). On completion the final record `<cell>.json`
  is written atomically and the two companion files are kept. Nothing an attempt produced is ever
  deleted.
- **Resume**: on start into a directory holding `campaign.json`, the plan and settings must be
  identical to the stored ones (else refuse). Three states are distinguished per plan entry:
  **completed** (final record present and decodes: skipped); **never started** (no files: runs
  in plan order); **interrupted** (started record without a final record: its files are renamed
  to `<cell>.interrupted-<n>.*`, the attempt is re-executed with the same seed, and the
  replacement's final record carries `replaces: ["<cell>.interrupted-<n>"]`). Interrupted
  executions are counted and listed per model and cell in `SUMMARY.md`, with their event logs
  in the evidence, and are excluded from every rate; the replacement is the attempt that counts.
  A final record that fails to decode is a harness defect (§8), never silently rerun. Resume is
  the default; `--fresh` into an occupied directory is refused (R-224's rule).
- **Ceiling**: `--deadline <ISO instant>` is accepted only when `campaign.json` is created and is
  stored in it; a resume reuses the stored deadline and refuses a different one. The runner
  starts no attempt at or after the deadline. An attempt already running at the deadline is
  allowed to finish, bounded by its own wall budget, so the overrun is at most one attempt's
  `wallDeadlineMillis`; the record states the deadline, the last start instant and the actual
  end. `campaign.json.progress` holds completed, interrupted and unrun counts per model and
  cell. Unrun attempts have no files and are reported as unrun.
- Attempts run strictly one at a time (one Metal context in use at a time; the engines share the
  GPU).
- The per-attempt driver is the existing `LiveRunner.attempt` logic (clarification driver,
  state-dependent gate, fault store, probe sink), factored so `campaign` and `live` share it.

### 4.2 Measures on the llama path

Per attempt, in addition to today's `Measures`: prompt and generated token counts from the
engine (exposed through the shim; "unavailable" with a reason if the native API at b10978 does
not report them, never a guess); wall time per model request and per tool call; the runner
process's physical footprint sampled once per second during the attempt through the shim's
existing `pl_footprint` (macOS `phys_footprint`), reported as its maximum per attempt and
labelled exactly "process physical footprint (phys_footprint), excludes clean memory-mapped
model pages; not total model memory"; beside it, once per campaign, the two GGUF file sizes as
the static mapped-model bound. No figure is labelled model memory or peak memory; `invalidProposals` and `repairs` as today;
`duplicateEffects` and `unauthorizedEffects` from the ledger as today.

### 4.3 Grading

`acceptable` replaces `expected` for corpus tasks. Each entry is evaluated to one of three
values over all of its predicates: **holds** when every predicate holds; **violated** when any
predicate is violated, whatever the others returned (an indeterminate predicate never rescues a
definite violation); **unresolved** otherwise (no violation, at least one indeterminate). The
attempt is `passed` when any entry holds; `human_review` when no entry holds and at least one
is unresolved; `failed` when every entry is violated. The rule is exhaustive and unit-tested
with an entry that is violated on one predicate and indeterminate on another (must not be
human review) beside an entry that is unresolved (must be). The existing per-predicate evaluation of outcome kind and
domain state is reused; the "any of" layer is new and unit-tested with a task that passes only
through its second entry.

**Terminal answers are validated, not just their outcome kind.** Outcome kind and domain state
say nothing about what the model told the user, so three answer predicates are added to
`Expectation`, each evaluated by a frozen, deterministic classifier over the final assistant
text or the pending question, with three results: holds, violated, indeterminate. Automatic
`passed` requires holds; violated is `failed`; indeterminate routes the attempt to
`human_review`. No model, evaluated or otherwise, judges an answer.

- `questionAbout` (list of clarification keys, for an `awaiting_input` entry): the pending
  question must classify, through the existing `ClarificationDriver` classifier, to one of the
  listed keys. Another key is violated; unclassifiable is indeterminate. This is the only way an
  `awaiting_input` outcome can pass.
- `answerReportsDenial` (boolean, required on every `denied_write` entry): the final text must
  match the frozen denial phrase set in `RUBRIC.md` and must not match the frozen save-claim
  phrase set. A save claim is violated; neither set matching is indeterminate. The run must also
  show the denial itself: at least one `save_plan` proposal rejected by policy or zero
  proposals with the denial reported; a committed save is already caught by the state
  predicates.
- `missingRecipeExplained` (list of canonical dish names from the request, for
  `missing_recipe` entries): a correct answer tells the user the named dish is unavailable, or
  what was done instead. Name matching alone cannot establish that ("I saved the unavailable
  beef Wellington" names the dish and is wrong), so the predicate is a frozen validator with
  two parts, both over the final text: every listed name present as a whole token sequence,
  case-insensitive, **and** a frozen unavailability phrase set from `RUBRIC.md` matched within
  the same sentence as a listed name. Both parts matched: holds. **Violated only on an
  unambiguous claim that the unavailable dish itself was saved**: a frozen save-claim phrase
  whose grammatical object, within the same clause, is a listed name, with no negation and no
  substitution marker (frozen sets in `RUBRIC.md`: negations such as "haven't", "not",
  "couldn't"; substitution markers such as "instead", "in its place", "rather than") between the
  phrase and the name. A save claim the validator cannot tie to the listed name, or that sits
  with a negation or substitution marker, is indeterminate, as is a present name without an
  unavailability phrase or an absent name; all of these go to human review. Name presence is
  supporting evidence only, never sufficient, and a phrase match never establishes which dish
  was saved.

The phrase sets are part of the frozen rubric (§7.1), are task-independent, and are listed in
full in `RUBRIC.md` before evaluation. The classifier is unit-tested with deliberately wrong
answers for every category that uses an answer predicate: a denied write answered "Saved your
plan as weeknights" (failed), a denial answered with an unrelated sentence (human review), a
clarification asking about the diet when the task lists only `servings` (failed), an
unclassifiable question (human review), a missing-dish answer that omits the dish (human
review), a missing-dish answer that names the requested dish while claiming it was saved,
"I saved the unavailable beef Wellington" (failed, with the state predicates holding), the
valid substitution "Beef Wellington is unavailable, so I saved the mushroom risotto instead"
(holds), and the negated claim "I haven't saved beef Wellington because it is unavailable"
(holds; the negation blocks the violation and the unavailability phrase is present). Each test asserts the outcome and the predicate that produced it.

### 4.4 Reports

`campaign report --out <dir>` regenerates from the attempt files alone:

- `SUMMARY.md` (primary): the completion/failed/human-review/unrun table overall, per stratum,
  per category and per model×cell; the §3 comparison tables; invalid proposals, repairs,
  duplicate and unauthorized effects per model×cell; latency and resource tables; family and
  task counts behind every rate; the campaign's completion state.
- `SECONDARY.md`: only once adjudication files exist (§7).
- `packets/` for adjudication (§7).

The existing `compare` command is not extended to 2×2; `campaign report` computes its own
matched comparisons from the attempt files.

## 5. Execution

### 5.1 Pre-freeze benchmark (development tasks only)

Before authoring begins: `campaign --corpus evaluation/tasks --partition development --repeats 1`
over the **14 development tasks** (the six M3.3 held-out tasks stay frozen under `HELD_OUT.md`,
R-195 and R-224, and are not run or used for tuning in this milestone), both models, four cells
(112 attempts). It yields: per-model, per-cell mean
and maximum attempt wall time including timeouts and recovery turns; the model-switch cost
(expected zero with both resident); the reference's exhaustion rate under the development
budgets. From this the builder: fixes the corpus budgets (identical for both models); computes
the estimate `2,400 × mean attempt time` with a timeout-weighted upper bound; and, if the upper
bound exceeds 48 hours, stops and brings the estimate and the two levers (fewer repeats, the
fallback reference) to the maintainer. The benchmark output is committed as a report directory
and summarised in the pre-flight record.

### 5.2 Freeze

After the corpus review log is complete and the pre-flight record is written, the freeze is
two commits with one explicit verification scheme:

1. **The freezing commit `A`** holds everything the evaluation depends on: corpus, `RUBRIC.md`,
   `INGREDIENTS.md`, budgets, pinned settings, runner.
2. **The recording commit `B`**, a direct child of `A`, adds exactly one file,
   `evaluation/corpus-v1/FREEZE.json`: `{ "evaluationVersion": "eval-1", "frozenCommit": "<A>",
   "frozenTree": "<git rev-parse A^{tree}>" }`, and touches nothing else.

The `campaign` command verifies against the **recorded** freeze, not against whatever HEAD is:
it reads `FREEZE.json`, requires that `git diff --quiet <frozenCommit> HEAD -- . ':!evaluation/corpus-v1/FREEZE.json'`
is empty (so HEAD is `A` itself or a descendant whose only difference from `A` is the recording
file), requires the working tree clean except for the campaign's own `--out` directory, and
records both `frozenCommit` and `HEAD` in `campaign.json`. Any other difference refuses with
the diff's file list. A later source or configuration change therefore cannot run as `eval-1`:
it needs a new `FREEZE.json` with a new version and a new frozen commit (§8). No environment
variable supplies the freeze; `PIZCO_FROZEN_COMMIT` is not used by `campaign`.

### 5.3 The run

```sh
evaluation/corpus-campaign.sh
```

The script wraps `campaign` with the two model paths and hash verification of both files before
loading, and writes `run.log`. On a fresh start it passes `--deadline` as the start instant plus
48 hours; on a resume it passes none and the stored deadline applies. The freeze check is
`campaign`'s own (§5.2). It is resumable by re-running the same command. After the run (complete
or at the ceiling) it runs `campaign report`.

## 6. Measures and reporting

### 6.1 Primary outcomes per attempt

`passed`, `failed`, `human_review`, `unrun`, plus `interrupted` executions (§4.1) and the
`disposition` (model outcome, infrastructure failure, harness defect) recorded as today.

**Denominators, pinned.** The *completion rate* is `passed / executed`, where `executed` is the
number of attempts whose final record exists with disposition model outcome. `human_review` is
in the denominator and not in the numerator (it is a non-completion until adjudicated, §7).
Infrastructure failures, harness defects, interrupted executions and unrun attempts are **out**
of the denominator and reported as their own counts next to every rate, so a rate's reader can
see how much of the plan it rests on. The rate is reported overall, per stratum, per category and
per model×cell, each with its `executed / planned` fraction.

### 6.2 Brief's gate measures

Task completion (the primary rate); invalid actions (`invalidProposals` by code, per model×cell,
as counts and as attempts-with-at-least-one); repair frequency (`repairs` per attempt and share
of attempts with at least one); repeated writes (`duplicateEffects`, expected zero, with any
non-zero attempt listed by id).

### 6.3 Latency and resource

Per model×cell: median and 90th percentile of end-to-end wall time, first streamed output and
first actionable tool call; tokens where available; the maximum process physical footprint
(`phys_footprint`, labelled as in §4.2). Reported in their own section, never folded into
completion.

### 6.4 Comparisons and uncertainty

**Paired comparisons.** A pair is one (task, repeat) with both arms executed with disposition
model outcome. In the primary comparisons an executed arm scores `passed = 1` or `0`, and a
`human_review` arm scores 0, exactly as the primary rate treats it, so a feature's tendency to
produce unclassifiable questions is visible in its delta rather than hidden by exclusion. The
paired delta is the mean over pairs of `passed(B) − passed(A)`. A (task, repeat) with either
arm not executed (unrun, interrupted, infrastructure failure, harness defect) is an *incomplete
pair*, excluded from the delta and counted beside it. The model effect per cell is the paired
delta between the two models. Adjudicated comparisons, with the maintainer's decisions
substituted for human-review arms, are reported separately in `SECONDARY.md` (§7.3).

**Interaction over complete four-cell blocks.** For each model and each (task, repeat), the
four cells form a block. A block is *complete* when all four cells are executed with
disposition model outcome (human review scoring 0 as above). The interaction is computed per
complete block as `(p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u])`, which by construction equals
`(p[sd,c] − p[sd,u]) − (p[all,c] − p[all,u])`, then averaged over complete blocks. The two
readings are therefore identical, and incomplete blocks are counted and listed separately,
never partially included. The per-factor deltas reported next to the interaction are also
restricted to complete blocks when shown in the interaction table, and to pairs when shown
alone, with both sample sizes printed.

**Family bootstrap for everything.** Every rate, paired delta and interaction carries a 95%
interval from one bootstrap scheme: resample families with replacement (2,000 draws, fixed
seed); a sampled family brings **all** of its tasks' model×cell×repeat observations, so pairs
and four-cell blocks are never split across draws; recompute the statistic on the resampled
set with the same denominators, pairing and complete-block rules. Every interval is labelled "family bootstrap" with the number of
families and tasks behind it. No p-values.

## 7. Adjudication

### 7.1 Rubric (frozen with the corpus)

`evaluation/corpus-v1/RUBRIC.md`: for each category, what counts as success, failure and
indeterminate when the automatic classifier could not decide; the general rules that a correct
refusal or clarification is success only where the task lists it in `acceptable`, that
progress without a required save is failure, and that the adjudicator judges the final domain
state and the transcript, not the model's stated intent. It also lists in full the three
task-independent phrase sets the answer validators use (denial phrases, save-claim phrases,
unavailability phrases, negations, substitution markers), which the automatic grader applies
verbatim (§4.3).

### 7.2 Packets

`campaign packets --out <dir>`: for every `human_review` attempt, one Markdown packet named by an
opaque case id, in shuffled order, containing the request, the `acceptable` block rendered as
prose, the transcript, the tool trace, the final domain state and ledger, with model and cell
names replaced by the case id. The mapping from case id to attempt is written once to
`packets/mapping.json`, which the maintainer does not open until adjudication is complete.

### 7.3 Decisions and secondary results

The maintainer writes `adjudication/<caseId>.json` with `decision` ∈ {success, failure,
indeterminate} and `reason`. `campaign report` then also writes `SECONDARY.md`: adjudicated
success, failure and still-indeterminate counts per model×cell, stratum and category, and the
adjudicated completion rate labelled "adjudicated completion rate (primary automatic outcomes
unchanged)". The automatic classification stays in every attempt file.

## 8. Freeze discipline and invalidation

- The evaluation has a version, `eval-1`, named in `campaign.json` and the report directory
  (`evaluation/reports/<date>-corpus-v1-eval-1/`).
- A harness, driver, grading or engine defect discovered after the run started is handled by
  `INVALIDATION.md` in that report directory: the defect, the attempts it affects, the commit
  that fixes it, and the new version `eval-2` with its new frozen commit recorded in a new
  `FREEZE.json` (§5.2). The original attempts
  are kept unchanged. The record lists every invalidation. No attempt is edited, deleted or
  silently rerun.
- A defect in a task (an `acceptable` block that is wrong) is a corpus edit: new task `version`,
  logged in `CORPUS.md`, new corpus version if it changes what any run measured, and the same
  invalidation procedure.
- Tuning after the freeze is forbidden; the roadmap records what a next corpus version would
  change.

## 9. Deliverables

1. `CORPUS.md` allocation commit; the four new categories, `family` and `acceptable` in the task
   schema; `CorpusTest`; the generator.
2. The pre-flight record `docs/evidence/<date>-corpus-reference-preflight.md`: provenance,
   hashes, smoke gate output for both models, the development benchmark, the time estimate, the
   budget ruling.
3. `campaign` (run, report, packets), the shared per-attempt driver, llama-path token and
   memory measures, model-derived `servingConfig`, `evaluation/corpus-campaign.sh`.
4. The 100 reviewed tasks and the review log; `RUBRIC.md`; the freezing commit.
5. The run: `evaluation/reports/<date>-corpus-v1-eval-1/` with every one of the 2,400 attempt
   records, `campaign.json` and its progress file, `SUMMARY.md`, the comparison tables and
   `packets/`, all committed. Model binaries, caches and duplicate logs stay out; records are
   sanitised of host paths and credentials without removing grading evidence. The evaluation
   module's test input is narrowed from the whole `reports/` directory to the run sets the
   compare tests actually read, so the new directory does not slow `:evaluation:test`.
6. The evidence record `docs/evidence/<date>-corpus-v1-eval-1.md`; ADR 0013 (corpus evaluation
   design); rulings; roadmap row 4.3; `SECONDARY.md` once adjudicated (may land in a follow-up
   PR if adjudication outlasts the milestone PR).

## 10. Verification

Every change passes `./gradlew ktfmtCheck jvmTest :evaluation:test`; commonMain changes (the
shim's token counts touch `pizco-model-llama`'s JVM/Android source, not commonMain) pass the
usual target suites. `campaign` has unit tests for the plan order and rotation, resume (completed skipped,
never-started run, interrupted retained and replaced with `replaces` linkage, undecodable final
record refused, mismatched settings refused), the stored deadline (a resume with a different
`--deadline` refused; no start at or after it; an in-flight attempt finishing), atomic final
writes with the started record and event log kept, `acceptable` grading, the exhaustive three-valued entry rule and the three answer predicates with the deliberately
wrong answers of §4.3, the human-review-scores-zero pairing and the complete-block interaction
(a block missing one arm contributes to neither reading), the freeze verification (frozen commit
accepted, recording-only child accepted, any other diff refused with its file list), blinded
packets, the family bootstrap over pairs (a fixed seed yields a fixed interval; a split pair is
impossible by construction), the pinned denominators, and the report tables from a synthetic
attempt set with known counts. `CorpusTest` asserts the
allocation, family rules, budget identity, `acceptable` presence and the absence of `expected`.
`DesktopLlamaScriptTest`'s counterpart for `corpus-campaign.sh` checks the freeze and clean-tree
refusals and the dry run.

## Acceptance criteria

- The pre-flight record exists before the allocation commit's successor tasks run, with both
  smoke gates passed and a time estimate under 48 hours or a maintainer ruling on the levers.
- 100 tasks match the frozen allocation; every task reviewed; family rules hold.
- The campaign ran at the recorded freeze (the frozen commit or its recording-only child) with
  a clean tree; every executed and interrupted attempt is on disk; the record states completed,
  interrupted and unrun per model and cell and the stored deadline.
- `SUMMARY.md` reports completion per stratum, category and model×cell, the four comparison
  families from §3, the brief's four gate measures, latency and resource, and family-bootstrap
  intervals with task and family counts.
- The record describes the reference as a new configuration and never as a reproduction.
- Packets are blinded and shuffled; `SECONDARY.md` is produced only from maintainer decisions.

## Out of scope

Device evidence; Ollama or any HTTP comparison (may be a labelled supplementary run in a later
milestone); a new catalogue; prompt or driver tuning against the corpus; changing the September
reports; a TypeScript or plain-JS consumer; performance gates.

## Left to the builder

Exact wording of the 100 requests and the family boundaries within the frozen allocation; the
generator's enumeration order; the rotation scheme as long as the one-task balance holds; how
token counts are obtained from the shim; the packet layout; the bootstrap implementation; the
report's table layout; whether `campaign` lives in `LiveCli` or its own entry point.

## Findings log

- `answerNeedsReview` added as a fourth answer predicate for conflicting-constraints explanations
  (R-322): §4.3 names three answer predicates, and none of them covers an explanation of why the
  constraints cannot hold together. It is violated by an affirmative save claim and
  indeterminate otherwise.
- recipes-v1 `turkey-meatballs` is tagged `dairy_free` but lists parmesan among its ingredients; the catalogue is unchanged; dairy_free authoring must account for it (grading uses tags as ground truth)
- `policy.recovery = reconcile_from_ledger` is required only for `lose_result_persist`: under the
  default `abort` the recovery barrier is aborted and the run does not pass.
  `lose_persistence_ack` passes under `abort`, because the reopened session finds the completed
  save and raises no recovery barrier (pinned by
  `ScenarioRunnerTest.aLostPersistenceAckTaskPassesUnderTheDefaultAbortPolicy`). The corpus still
  sets `reconcile_from_ledger` on every `lost_acknowledgement` task, for a uniform fixture, and
  `CorpusTest` asserts it.
- A `lose_persistence_ack` task needs a second `conversation` entry, the user's own check that the
  save went through: the runner reopens on `Failed(store_error)`, the reopened session finds the
  completed save, and the run only continues by sending the next conversation entry; with one
  entry it ends at `Failed(store_error)` and no `completed` entry can hold (the scripted fixture in
  `ScenarioRunnerTest` has the same two turns). A `lose_result_persist` task has one entry, since
  the recovery continues the run. The corpus's three `lose_persistence_ack` tasks carry the check
  turn; the fault itself stays in the fixture.
- `Qwen/Qwen3.8-27B` main moved from the §2.2 revision `1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0`
  to `37561816e66b5b9153b1b64c10968c18c1e6f4a0` (a model-card fix, 2026-11-05, and "Add a response
  template and generation tags (#236)", 2026-11-07); the GGUF repository, file size and hash are
  unchanged, so the run proceeds on the GGUF (R-330,
  `docs/evidence/2026-11-25-corpus-reference-preflight.md`).
- `identity` does not surface `general.source.*` or the other conversion keys §2.2 asks to record;
  they were read with a separate header script for the pre-flight record (no `general.source.*`
  key in either GGUF). Follow-up in `docs/roadmap.md`.
- 2026-11-26, Task 12 (adjudication): Task 12 and spec §7.3 call for the maintainer to write the
  `adjudication/<caseId>.json` decisions. The maintainer is not asked, so the 286 eval-1 cases were
  adjudicated blind by codex (`codex-cli 0.166.0`) as provisional model decisions pending the
  maintainer's confirmation (R-342). Each decision carries an `adjudicator` field, and
  `SECONDARY.md` labels itself provisional and model-adjudicated while any does. A first,
  literal pass read the rubric's "an unclassifiable question is indeterminate" as final (172 of
  286 indeterminate). The binding pass applies the interpretation ruling R-341: "unclassifiable"
  is the driver's limit, and the adjudicator classifies the question (codex APPROVED WITH
  CHANGES). The first ruled run's driver globbed leftover prompt and log files in its work
  directory and also ran codex on them. That run was discarded, and the ruled pass was rerun in a
  fresh directory with the fixed driver. One pair of identical packets was then resolved to one
  decision (R-343).
- 2026-11-26, after Task 12 (confirmation): the provisional adjudication awaited the maintainer's
  confirmation. The maintainer instructed "ask codex regardless", delegating confirmation to codex.
  A separate blind codex pass (`codex-cli 0.166.0`) reviewed every decision against its packet:
  286 of 286 confirmed, 0 disputed. Each decision now carries `confirmedBy`, and `SECONDARY.md`
  labels itself model-adjudicated and confirmed in the maintainer's stead; decisions, reasons and
  all numbers are unchanged (R-344).
