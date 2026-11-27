# 0013: Corpus evaluation

- Status: Accepted
- Date: 2026-11-25

## Context

The product brief's model-quality gate asks for at least 100 versioned tasks, including ambiguity
and failures, and for task completion, invalid actions, repair frequency and repeated writes to be
reported. Layer 3 of the [testing strategy](../testing-strategy.md) asks for a capable reference
and a small candidate run against the same tasks, budgets and validators, with controlled
comparisons of tool restriction and constrained generation. [ADR 0007](0007-initial-live-task-set.md)
built the twenty-task development set and the `live` runner; it measures exploratory counts. This
ADR is roadmap row 4.3: a frozen 100-task corpus and a campaign runner that measures both models
over it with stated denominators and intervals.

The binding design is `docs/superpowers/specs/2026-11-04-m4-3-held-out-corpus-design.md`; the
rulings taken while building it are R-322…R-343 in [rulings.md](rulings.md). Milestone 4.4
(`docs/superpowers/specs/2026-11-26-m4-4-search-contract-design.md`, R-345 onward) extends the
harness with five stated budgets, contract identities, a stop record, an infrastructure-failure
policy, multi-contract reports, smoke checks and a development copy, and adds a second corpus,
`corpus-v2`, its campaign `eval-2` and a viability gate, described below.

## Decision

### Corpus

`evaluation/corpus-v1/` holds 100 task files beside the unchanged development tasks. Two strata
and ten categories, allocated before any task was written and asserted by `CorpusTest`: everyday
60 (`straightforward` 15, `dietary_constraint` 15, `servings` 10, `exclusion` 10,
`changed_preference` 10) and challenge 40 (`ambiguous` 10, `missing_recipe` 8,
`conflicting_constraints` 8, `denied_write` 7, `lost_acknowledgement` 7). Every task names a
`family`, the underlying problem it varies; families are the unit of resampling. `CORPUS.md` is
the corpus record (allocation, families, budgets, review log); `RUBRIC.md` is the adjudication
rubric and lists the frozen answer phrase sets; `INGREDIENTS.md` maps every catalogue ingredient
to one canonical name and defines the groups a request may exclude. A task edit after the freeze
is a new task `version` and, when it changes what a run measured, a new corpus version.

Budgets are identical for every corpus task and both models: `maxTurns` 13, `maxToolCalls` 12,
`wallDeadlineMillis` 90000 (R-331), `maxRepairs` 1 and `maxOutputTokens` uncapped. A task file
states each of the five or leaves it not stated: an absent field means not stated, and
`maxOutputTokens` is a positive integer or the string `"uncapped"` (R-362). A not-stated value
falls back to core's default at run time and is printed as "not recorded", never as the default;
the uncapped limit is printed as "uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)".
`campaign --budgets` takes all five. The M4.4 sets (smoke, development copy, corpus-v2) must state
all five (`SmokeSetTest`, `DevelopmentCopyTest`, `CorpusV2Test`). corpus-v1 states the first
three, so eval-1 ran with core's defaults for the other two and its records print them as not
recorded (R-339). Each budget bounds one run: a task whose conversation has a second user turn or
a clarification answer runs as several runs, each with its own budget tracker
(`TurnEngine.kt:179`), and the record's `usage` sums them (`ScenarioRunner.kt:328`), so a record
can show more turns, tool calls or time than one run's limit. The wall deadline is enforced
cooperatively at the engine's step boundaries (R-225), so a run it stops ends at the first
boundary past the deadline (eval-2's seven deadline stops ended at 90.0–92.3 s, R-433).

### Any-of grading

A corpus task carries `acceptable`, a list of `Expectation` entries, and no `expected` (rejected
by `CorpusTest`). Each entry evaluates to **holds** (every predicate holds), **violated** (any
predicate violated; an indeterminate predicate never rescues a violation) or **unresolved** (no
violation, at least one indeterminate). The attempt is `passed` when any entry holds,
`human_review` when none holds and at least one is unresolved, `failed` when every entry is
violated. `excludesIngredients` grades saved recipes against the pinned catalogue through
`INGREDIENTS.md`; `campaign` refuses a corpus whose `INGREDIENTS.md` is missing or unreadable
(R-328). A clarification stop is graded by `AcceptableGrading` alone (R-323).

### Answer validators

Outcome kind and domain state say nothing about what the model told the user, so four answer
predicates over the final text or the pending question are evaluated by frozen, deterministic
classifiers with three results each, and no model judges an answer: `questionAbout` (the pending
question classifies to a listed clarification key), `answerReportsDenial` (a denial phrase and no
save claim), `missingRecipeExplained` (the dish named with an unavailability phrase in the same
sentence; violated only by an unnegated, unsubstituted save claim whose object is the dish), and
`answerNeedsReview` (violated by an affirmative save claim, otherwise indeterminate, R-322).
Indeterminate routes the attempt to human review.

### Campaign persistence

`campaign` runs every (task, repeat, model, tools, grammar) with both engines resident, strictly
one attempt at a time. The plan is repeat-major, tasks in an order seeded by `seedBase`, the eight
model × cell attempts of a task rotated so no model or cell is systematically first; one seed per
(task, repeat) is shared by all eight. `campaign.json` (plan, settings, both identities, engine
pin, corpus hash, frozen and head commits, deadline) is created once, by hard-linking a temporary
file unique to the invocation (R-335). Each attempt writes `<stem>.started.json`, appends every
event to `<stem>.events.jsonl` as it happens, and publishes `<stem>.json` atomically on
completion; nothing is deleted. A resume (the same command, the same `--out`) skips completed
entries, refuses mismatched settings and an undecodable final record, and quarantines an
interrupted attempt as `<stem>.interrupted-<n>.*` before re-running it with the same seed and a
`replaces` link (R-336). `--deadline` is accepted only on a fresh start and stored; no attempt
starts at or after it (R-324). `progress.json` holds completed, interrupted and unrun counts per
model × cell. The shared per-attempt driver is `AttemptExecutor` (R-326). The attempt record keeps
the adapter's last failure code, never its message, and `SUMMARY.md` counts attempts by code per
model × cell (R-363).

**Stop record.** Each invocation appends a `start` line to the campaign-root `runner.jsonl` before
it plans anything, and a `stop` line (`complete`, `deadline` or `error`; a committed smoke run may
also hold `bound`) on an orderly exit; no line is rewritten. A killed invocation leaves a start without a stop.
`progress.json` derives `stops` from it and keeps `lastAttemptFinishedAt` apart from any stop
(R-364).

**Infrastructure failures and completeness.** A final record with disposition infrastructure
failure is retired under `<stem>.retry-<n>.*` and the entry re-executed with the same seed, at most
twice, each retry passing the deadline check first; a harness defect is never retried (R-365). An
entry is resolved only when its counting final record is a model outcome, and a campaign is
complete only when every planned entry is resolved. `progress.json` adds resolved and unresolved
counts by cause per model × cell and a `complete` flag; `SUMMARY.md` prints them beside every rate
and lists every retry and unresolved entry (R-366). Its "Completion state" section has two lines
that answer different questions. `completion state: complete: all <n> plan entries have a final
record, …` says every planned entry has a final record of any disposition (`finishedAt` is set);
`complete: yes` or `complete: no` is the resolved flag. A campaign whose last retry of an entry
still ended in an infrastructure failure therefore prints `completion state: complete: …` and
`complete: no`: the entry has a final record, but it is not resolved, and the campaign is
incomplete under the rule above.

**Contracts and identities.** Every plan entry names its `search_recipes` contract, and `campaign`
runs and records the one the shared domain ships (`SHIPPED_SEARCH_CONTRACT`, A0,
[ADR 0005](0005-reference-application-and-scenario-runner.md)); the runner refuses an entry naming
another before it moves any of that entry's files (R-443). `campaign.json` records the system prompt
hash and, per contract, each tool's version, description hash, input-schema hash and output-contract
hash; a resume refuses any difference. A legacy record reads as A0 with its identities "not
recorded" (R-372). The M4.4 development batches and smoke run hold several contracts (from the
removed `--contracts` plan factor, R-373, R-387) and still report: a multi-contract `SUMMARY.md`
prints its sections per contract, and `campaign report` also writes `ARMS.md`: per-arm completion,
paired deltas against A0, effects, retries, mechanism measures and, for `development-v2`, the
pre-registered selection rule. `campaign select` applies that rule across comparable development
batches (R-375, R-376).

`evaluation/corpus-campaign.sh` runs one frozen corpus campaign from the repository root. Its
inputs are environment variables. Required, with no default: `PIZCO_CORPUS` (the corpus
directory), `PIZCO_EVALUATION_VERSION` (the version its `FREEZE.json` records, so one corpus cannot
run under another's name), `PIZCO_OUT` (the campaign directory, fixed on the first start and
reused by every resume), `PIZCO_REFERENCE` and both expected digests, `PIZCO_CANDIDATE_SHA256` and
`PIZCO_REFERENCE_SHA256`. Optional: `PIZCO_CANDIDATE` (default `~/models/Qwen3-1.7B-Q4_K_M.gguf`),
`PIZCO_LAUNCHER` (when set, no build runs; otherwise `installDist` builds the launcher) and
`PIZCO_DRY_RUN` (print the campaign and report commands and exit 0). It hashes both GGUF files
against the expected values, passes a 48-hour deadline on a fresh start (a resume passes none and
the stored deadline applies), tees `run.log` into the campaign directory, and runs
`campaign report` after a complete (exit 0) or deadline-stopped (exit 3) campaign; a refusal exits
2 with no report. The script has no smoke or exploratory mode.

### Freeze scheme

The freeze is two commits: `A` holds everything the evaluation depends on, and its direct child
`B` adds only the corpus's `FREEZE.json` (`evaluationVersion`, `frozenCommit`, `frozenTree`):
`evaluation/corpus-v1/FREEZE.json` for eval-1, `evaluation/corpus-v2/FREEZE.json` for eval-2.
`campaign` reads the freeze from that file and nowhere else, requires `git diff <frozenCommit>
HEAD` to be empty outside it, and requires the working tree to be clean
except for an `--out` that holds no tracked file (R-334). A harness, driver, grading or engine
defect found after the start is recorded in `INVALIDATION.md` of the affected report directory,
fixed, and run as a new evaluation version with a new freeze and a new report directory; no
attempt is edited, deleted or silently rerun. Tuning against the corpus after the freeze is
forbidden.

### Smoke, exploratory and development runs

- **Smoke** (`evaluation/smoke-v1/`, committed run `evaluation/reports/2026-11-26-smoke-v1/`): a
  never-scored live integration check over every task × the five arms × both models × four cells,
  one repeat, graded nothing (R-352). `campaign report` on a smoke manifest writes only
  `CHECKS.md`, five harness checks with no completion, pass count or rate, and `packets`,
  `--estimate` and `campaign select` refuse it. The `campaign --smoke` run path was removed when the
  selected contract shipped (R-387).
- **Exploratory replay**: a manifest in exploratory mode is reported under its label, every report
  opening with it, and an incomplete one marks every rate (R-354, R-355); it is never an evaluation.
  The `campaign --exploratory` run path was removed unused, since A0 was retained and no replay ran
  (R-387, R-388).
- **Development copy** (`evaluation/development-v2/`): a corpus-graded copy of the 14 development
  tasks with the five stated budgets, run with `--skip-freeze`, whose grading changes were each
  reviewed by another session (`DEVELOPMENT.md`, R-356…R-358). It is M4.4's selection set, run
  as the [pre-registration](../superpowers/specs/2026-11-26-m4-4-preregistration.md) fixes.

### Denominators and bootstrap

The completion rate is `passed / executed`, where executed means a final record with disposition
model outcome; human review is in the denominator and not the numerator. Infrastructure failures,
harness defects, interrupted executions and unrun entries are out of the denominator and printed
beside every rate with its `executed / planned`. Paired comparisons (tools at fixed grammar,
grammar at fixed tools, model per cell) pair by (task, repeat), score human review 0, and count
incomplete pairs beside the delta. The interaction is averaged over complete four-cell blocks
only. Every rate, delta and interaction carries a 95% family bootstrap: 2,000 draws with a fixed
seed, families resampled with replacement and each bringing all of its observations, so a pair or
block is never split (R-329).

### Reports and adjudication

`campaign report --out <dir>` reads the tasks from `evaluation/<corpusVersion>`, refuses unless
they hash to the manifest's `corpusHash`, and writes `SUMMARY.md` (completion overall, per
stratum, category and model × cell; the comparisons; invalid proposals, repairs, duplicate and
unauthorized effects; latency, tokens and the labelled `phys_footprint` maximum; interrupted
executions and retries; and, for every frozen campaign, a closing "Viability statistic" section,
once per contract, described under "corpus-v2, eval-2 and the viability gate") and `packets/`:
one blinded Markdown packet per human-review attempt under an opaque, shuffled case id, with the
append-only `packets/mapping.json`. Packets normalise tool arguments (JSON `null` fields dropped),
so an absent optional reads the same however a model spells it. The `adjudication/<caseId>.json`
decisions produce `SECONDARY.md`; a decision may be a model decision, marked by its
`adjudicator` field, and provisional until a `confirmedBy` field records who confirmed it in the
maintainer's stead. While any model decision is unconfirmed, `SECONDARY.md` labels itself
provisional and model-adjudicated; when every model decision is confirmed, it labels itself
model-adjudicated and confirmed in the maintainer's stead. The automatic classification in
every attempt file is never changed.

### corpus-v2, eval-2 and the viability gate

`evaluation/corpus-v2/` is the second corpus: 100 tasks at `version` 1 in 39 fresh families, with
corpus-v1's strata and category allocation and catalogue `recipes-v1`. Every task states all five
budgets and records its request in `constraints`. The corpus-v2 rules (`CorpusV2Test`) refuse a
constraint signature or sentence frame shared with corpus-v1, the development tasks or the smoke
set, and require `revision` where a save is expected. Its tasks were authored and reviewed by
isolated roles, blind to the experiment and its results, each a `claude -p` process under a
per-role sandbox whose captured context an audit checked (R-415, R-416, R-430). `CORPUS.md`
carries the review log with each role's exposure and bias check, the overlap review against the
three prior sets, and the request word shares. It was frozen at `6a4cd70` with `FREEZE.json` at
`66ba8a7` (R-431).

`eval-2` ran it once, at `66ba8a7`, with the shipped contract A0 (R-386): 2,400 entries, three
repeats, both models, the four cells and the five budgets. The gate is applied only to a complete
campaign with no `INVALIDATION.md`. Its statistic is the candidate's automatic completion averaged
equally over the four cells, with a 95% family bootstrap that recomputes the four-cell mean in
each draw (2,000 draws, seed 20261104). The gate has three conditions: the statistic is at least
0.30, its lower bound at least 0.20, and the campaign has zero unauthorized and zero duplicate
committed effects from both models. Conditions are compared on integers. The section's gate line
reads `met`, `not met`, or `not evaluated` with its reason: an incomplete campaign, an undefined
statistic or an invalidation (R-377). Adjudicated results never enter the gate. eval-2 missed it
(statistic 0.000, [0.000, 0.000]), so M4.4's outcome is "Candidate unsuitable under the tested
contract and budgets" (R-435). eval-2 measures the absolute viability of one contract on a fresh
corpus. It differs from eval-1 in corpus, harness and reporting as well as contract, so no
difference between them is attributed to the contract. The two corpora differ in how often a
request sets a tag constraint, so any comparison of them is stratified by it (R-431).

## Consequences

- A corpus number states its corpus version, evaluation version, freeze commits, both model
  identities and engine pin, and the share of the plan it rests on.
- A campaign resumes after its process stops: the files on disk are the whole state, and
  every interrupted execution is retained and counted.
- The reference is a new configuration (llama.cpp GGUF Q4_K_M), not a reproduction of the
  September Ollama reference.
- The evidence is desktop model-quality evidence, never device evidence.
- A fix to the harness after a run starts costs a full new evaluation version.
- A gate outcome is a disposition under the tested contract and budgets only; a narrower scope or
  another contract needs its own pre-registered test.

## Evidence

[`docs/evidence/2026-11-25-corpus-v1-eval-1.md`](../evidence/2026-11-25-corpus-v1-eval-1.md):
2,400 of 2,400 attempts at `f769ccd`; candidate 0 / 1,200 passed, reference 660 / 1,200; 286
packets, adjudicated by codex and confirmed by codex in the maintainer's stead (R-342, R-344): 80
success, 206 failure, 0 indeterminate in `SECONDARY.md`.

[`docs/evidence/2026-11-27-corpus-v2-eval-2.md`](../evidence/2026-11-27-corpus-v2-eval-2.md):
2,400 of 2,400 attempts at `66ba8a7`, complete with no invalidation; candidate 0 / 1,200 passed,
reference 442 / 1,200; viability statistic 0.000 [0.000, 0.000], gate not met; 6 packets,
adjudicated blind by `claude-opus-5-5` and confirmed by a separate blind role of the same pins in
the maintainer's stead (R-439, R-441): 0 success, 4 failure, 2 indeterminate in `SECONDARY.md`.
