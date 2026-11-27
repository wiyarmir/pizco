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
policy, multi-contract reports, smoke checks and a development copy, described below.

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
recorded (R-339).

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
and lists every retry and unresolved entry (R-366).

**Contracts and identities.** Every plan entry names its `search_recipes` contract, and `campaign`
runs and records the one the shared domain ships (`SHIPPED_SEARCH_CONTRACT`, A0,
[ADR 0005](0005-reference-application-and-scenario-runner.md)); the runner refuses an entry naming
another. `campaign.json` records the system prompt hash and, per contract, each tool's version,
description hash, input-schema hash and output-contract hash; a resume refuses any difference. A
legacy record reads as A0 with its identities "not recorded" (R-372). The M4.4 development batches
and smoke run hold several contracts (from the removed `--contracts` plan factor, R-373, R-387) and
still report: a multi-contract `SUMMARY.md` prints its sections per contract, and `campaign report`
also writes `ARMS.md`: per-arm completion, paired deltas against A0, effects, retries, mechanism
measures and, for `development-v2`, the pre-registered selection rule. `campaign select` applies
that rule across comparable development batches (R-375, R-376).

`evaluation/corpus-campaign.sh` takes the corpus directory and the evaluation version its
`FREEZE.json` records (`PIZCO_CORPUS`, `PIZCO_EVALUATION_VERSION`, no defaults), hashes both GGUF
files against the expected SHA-256 values, builds the launcher with `installDist`, passes a
48-hour deadline on a fresh start, tees `run.log` into the campaign directory, and runs
`campaign report` after a complete (exit 0) or deadline-stopped (exit 3) campaign.

### Freeze scheme

The freeze is two commits: `A` holds everything the evaluation depends on, and its direct child
`B` adds only `evaluation/corpus-v1/FREEZE.json` (`evaluationVersion`, `frozenCommit`,
`frozenTree`). `campaign` reads the freeze from that file and nowhere else, requires
`git diff <frozenCommit> HEAD` to be empty outside it, and requires the working tree to be clean
except for an `--out` that holds no tracked file (R-334). A harness, driver, grading or engine
defect found after the start is recorded in `INVALIDATION.md` of the affected report directory,
fixed, and run as a new evaluation version with a new freeze and a new report directory; no
attempt is edited, deleted or silently rerun. Tuning against the corpus after the freeze is
forbidden.

### Smoke, exploratory and development runs

- **Smoke** (`evaluation/smoke-v1/`, committed run `evaluation/reports/2026-11-26-smoke-v1/`): a
  never-scored live integration check over every task × the five arms × both models × four cells,
  one repeat, graded nothing (R-352, R-379). `campaign report` on a smoke manifest writes only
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
unauthorized effects; latency, tokens and the labelled `phys_footprint` maximum) and `packets/`:
one blinded Markdown packet per human-review attempt under an opaque, shuffled case id, with the
append-only `packets/mapping.json`. Packets normalise tool arguments (JSON `null` fields dropped),
so an absent optional reads the same however a model spells it. The `adjudication/<caseId>.json`
decisions produce `SECONDARY.md`; a decision may be a model decision, marked by its
`adjudicator` field, and provisional until a `confirmedBy` field records who confirmed it in the
maintainer's stead. While any model decision is unconfirmed, `SECONDARY.md` labels itself
provisional and model-adjudicated; when every model decision is confirmed, it labels itself
model-adjudicated and confirmed in the maintainer's stead. The automatic classification in
every attempt file is never changed.

## Consequences

- A corpus number states its corpus version, evaluation version, freeze commits, both model
  identities and engine pin, and the share of the plan it rests on.
- A campaign resumes after its process stops: the files on disk are the whole state, and
  every interrupted execution is retained and counted.
- The reference is a new configuration (llama.cpp GGUF Q4_K_M), not a reproduction of the
  September Ollama reference.
- The evidence is desktop model-quality evidence, never device evidence.
- A fix to the harness after a run starts costs a full new evaluation version.

## Evidence

[`docs/evidence/2026-11-25-corpus-v1-eval-1.md`](../evidence/2026-11-25-corpus-v1-eval-1.md):
2,400 of 2,400 attempts at `f769ccd`; candidate 0 / 1,200 passed, reference 660 / 1,200; 286
packets, adjudicated by codex and confirmed by codex in the maintainer's stead (R-342, R-344): 80
success, 206 failure, 0 indeterminate in `SECONDARY.md`.
