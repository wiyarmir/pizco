# Milestone 4.4 — Search-contract alignment and small-model viability

Status: design approved by codex in the maintainer's stead on 2026-11-26, subject to the required
corrections, which are folded in below; the implementation plan follows under
`docs/superpowers/plans/`. Roadmap row **4.4** (new; the table ends at 4.3 and R-258's split names
only 4.1–4.3, [roadmap](../../roadmap.md)), strategy step 6, testing-strategy Layer 3.

**Process.** M4.4 starts on a branch named for the milestone, cut from `main` after PR #16 merges;
PR #16 carries R-344. Its first commit records this spec, the rulings for the decisions below and
roadmap row 4.4. The milestone has one PR (AGENTS.md), with one authorized exception: the eval-2
adjudication may land in a follow-up PR, as eval-1's did (PR #15), because it does not gate the
milestone outcome (§9).

This spec reuses the M4.3 machinery by reference and does not restate it:
[M4.3 spec](2026-11-04-m4-3-held-out-corpus-design.md) §1 (corpus layout, task shape, authoring
procedure, families, review checklist), §4 (the `campaign` runner and store, grading, reports,
packets), §5.2 (the two-commit freeze), §6.4 (paired comparisons and the family bootstrap), §7
(adjudication) and §8 (defects and invalidation), as built and recorded in
[ADR 0013](../../decisions/0013-corpus-evaluation.md) and R-322…R-344.

## Goal

Determine whether the pinned small candidate (Qwen3-1.7B Q4_K_M, R-150, R-228) can complete
useful dinner-planning tasks once its mismatch with the `search_recipes` contract is resolved.
Intended search semantics are fixed and tested; minimal interventions on the contract are compared
against the current contract on the development tasks, measuring saved plans and ledger effects as
well as search results; the reference stays as a control under identical, explicit budgets; the
selected contract ships to every consumer and is then measured once on a fresh frozen corpus. The
milestone ends with a supported disposition: retain the candidate, or record it as unsuitable and
name the follow-up (a replacement in a later milestone, or a narrower scope as a hypothesis for a
later pre-registered test).

**Why now.** Eval-1 met the brief's measurement gate and established nothing about candidate
usefulness: the candidate completed 0 of 1,200 executed attempts, the reference 660 of 1,200, 0.533
to 0.570 by cell ([eval-1 record](../../evidence/2026-11-25-corpus-v1-eval-1.md)). R-338 records
the mechanism. In 1,095 of the candidate's 1,200 attempts the first `search_recipes` carries a
free-text `query`, for example `"query": "quick"` beside `"tags": ["quick"]`. In 919 of those the
search returns `{"recipes":[]}`, and 1,156 attempts end `awaiting_input` after a question. The
tool does what its documentation says. `query` is a case-insensitive substring of a recipe title
or ingredient name, intersected with the other filters, and the schema says tags are not searched
by it (`examples/shared-domain/.../dinner/DinnerTools.kt` `SearchRecipesTool`,
`DinnerService.search`). The candidate puts semantic intent into `query` that the contract does
not serve. The same pattern gave 0 of 56 candidate passes in the pre-freeze development benchmark
([pre-flight record](../../evidence/2026-11-25-corpus-reference-preflight.md) §6) and survived the
September description rewrite that produced today's wording (R-226). Correcting the mismatch is
not yet shown to restore completion, and that question is what this milestone answers.

## Exit evidence

- Search semantics documented in ADR 0005 and tested in `examples/shared-domain`. The tests cover
  combined filters, genuine no-match cases and the preservation of user constraints.
- A smoke record (§1.10): the committed smoke set, its coverage, every run of its bounded plan, and
  the defects found and fixed, with no completion figure.
- A development-experiment record under `docs/evidence/` (§3). It names the pre-registration
  commit, the arms and their identities, both model identities, the engine pin and all five
  budgets. It reports per-arm completion by model × cell with task-level uncertainty, the effect
  counts and the mechanism measures. It applies the pre-registered rule and states the selected
  contract, or A0 when no arm qualifies.
- When an arm is selected, the exploratory replay record (§4), under its exact label.
- A dated eval-2 record for corpus-v2 (§6, §7). It answers the brief's four gate measures and
  reports family-level uncertainty, the explicit budgets, adapter failure codes and the separately
  labelled adjudicated results. It applies the viability gate (§8) and ends in exactly one of the
  outcomes of §8.
- The candidate disposition as a ruling; ADR 0005 and ADR 0013 updated; roadmap row 4.4 and its
  follow-ups; the required formatting and platform suites passing (§11).

## Decisions taken (codex, in the maintainer's stead)

Sources: codex's goal answer, its answers to the five design questions, and its answers to the
eight spec questions and the three builder-check questions with required corrections, all of
2026-11-26. B4 is the controller's decision. They are recorded as rulings in the first commit of
the milestone (§10). None of them is a repository record until then.

### Scope and goal

- **M4.4 is a new milestone, appended after 4.3.** The roadmap table ends at 4.3 and no next row
  exists to advance or replace.
- **No separate cleanup milestone precedes M4.4.** The blocking work is made prerequisite to the
  experiments instead (§1).
- **Non-goals:** rewriting or invalidating eval-1 without a demonstrated defect; tuning against
  corpus-v1 while calling it held out; weakening grading to raise scores; a broad model search, a
  runtime redesign, a new platform integration or a device-performance campaign. Each would change
  what the milestone measures or reopen settled evidence.
- **Correction to the record:** 1,095 first searches carried a text query, and `"quick"` is an
  example. The evidence does not establish that all 1,095 used that exact pair.
- **Bookkeeping:** the maintainer's instruction closes M4.3 Task 12, and another confirmation is
  not a dependency. The stale roadmap confirmation item is closed beside the new ruling.
- **B4 — branch base (controller):** the milestone branch is cut from `main` after PR #16
  (R-344) merges, and its first commit records the spec, these rulings and row 4.4. The milestone
  then builds on the recorded eval-1 confirmation.

### Arms

- **Arms: A0 (control), A, B, C; A+B only conditionally; no other combination this milestone.**
  This separates the effects of wording, recovery feedback and matching while keeping the scope
  bounded.
- **C is acceptable as a deliberate v2 contract change.** It extends the same case-insensitive
  substring rule to canonical tags, with no alias table and all supplied filters still
  conjunctive. Changing a documented behaviour is allowed when it is versioned and shipped
  deliberately.
- **A is confined to the tool and parameter descriptions, and the system prompt is fixed across
  arms.** B and C get their own accurate descriptions but no unrelated prompt change, so each arm
  isolates one cause.
- **B's hint preserves the availability, tag and preparation-time filters, counts before the
  result limit, and never instructs the model to discard an explicit user constraint.** The hint
  offers a recovery path without hiding the model's mistake or relaxing the user's request.
- **Q3 — A+B admission:** A+B is admitted only if, for **both models**, A's completion is no more
  than **0.05** below A0's **in every cell**. A0 is rerun contemporaneously in the 672-attempt
  second batch. An average could conceal a damaging wording interaction in one deployment
  configuration.

### Budgets, pins and prerequisites

- **Prerequisites before experiments:** the adapter failure code recorded, explicit `maxRepairs`
  and `maxOutputTokens`, the rubric clarification and the revision predicates. Retrieval effects
  have to be distinguishable from engine failures and budget changes.
- **Q1 — budgets:** `maxRepairs` 1 and `maxOutputTokens` null (uncapped), both set explicitly;
  `maxTurns` 13, `maxToolCalls` 12 and `wallDeadlineMillis` 90000 retained. This preserves the
  established budget baseline (R-339) while making all five limits auditable.
- **Both models, the engine, the seeds and the generation settings are pinned; three paired
  repeats; all four cells.** Without these the arms are not comparable.
- **B2 — smokes:** a live integration smoke before pre-registration is allowed **only on a
  separate, named, committed, never-scored smoke set**, with fixed coverage and a bounded run plan.
  The smoke tasks and their coverage are committed before the first smoke. Transcripts and
  defect and fix records are kept. Integration repairs are permitted; iterative wording or budget
  optimization against smoke completion is not. Development tasks, legacy held-out tasks and
  corpus-v1 are not available for smokes. Both templates and both grammar paths need live
  verification, but without spending selection or held-out evidence.
- **B3 — development grading:** grading is upgraded before pre-registration in a **versioned copy
  of the 14 development tasks**, with acceptable entries, required revisions, selected-plan
  exclusions and all five budgets explicit. Requests, initial states, policies, faults and
  clarification inputs are preserved. Every grading change is reviewed against the request, and no
  success alternative is added merely because a model once produced it. `evaluation/tasks/` stays
  for historical reporting, since the reporter reloads tasks and refuses a corpus-hash mismatch
  (`CampaignCli.kt` `campaignTasks`). Selection should use the intended grading contract; the
  contemporaneous A0 supplies the baseline, and the historical 0 of 56 remains historical.

### Selection

- **Development eligibility (Q2):** the **cell-averaged** candidate completion gain, equally
  weighted across the four cells, is at least 0.30 absolute against a contemporaneous A0; the
  reference regresses no more than 0.05 absolute in **every** cell; and there are zero unauthorized
  or duplicate committed effects for either model. This matches the ranking and the overall
  viability estimand without concealing reference regressions.
- **Ranking:** eligible arms rank by cell-averaged candidate gain. For gains within 0.02, the order
  of preference is A, B, A+B, C. A material, repeatable completion rate establishes limited
  viability; isolated successes do not. The thresholds are milestone acceptance thresholds, not
  production-readiness claims.
- **Uncertainty is reported by task or family, never with repeats treated as independent tasks.**
  The development tolerance is a selection guardrail, not statistical proof of non-inferiority.
- **No selection on incomplete pairs:** infrastructure-failure handling is defined before execution
  (§3.3). Failed attempts are preserved, the recovery policy is fixed, and selection runs only when
  every model-outcome pair is complete. Otherwise the 42-attempt denominators and the threshold
  arithmetic would be false.
- **The pre-registration and rulings are committed before execution, and the affected ADR is
  updated.** The rule must be fixed before any result exists.

### Replay

- **Q7 — corpus-v1 replay:** it is allowed after selection is locked and labelled "Exploratory
  diagnostic replay on previously exposed corpus-v1; not held-out evidence; not an eval-1
  reproduction." It runs A0 and the selected arm, three repeats, 4,800 attempts, under a 48-hour
  ceiling and the new identical budgets, and it is skipped when A0 is retained. Eval-1 is preserved
  unchanged. An incomplete replay is labelled incomplete and cannot establish comparative rates for
  the full corpus. The replay supplies paired diagnostic evidence without reopening selection.

### Corpus-v2 and the gate

- **corpus-v2 has 100 tasks, fresh families, and the existing 60/40 strata and category
  allocation.** A zero baseline does not justify weaker coverage, and ADR 0013 records the brief's
  100-task requirement.
- **Q5 — catalogue and freshness:** `recipes-v1` is kept. Freshness is operational, and it requires
  a substantive problem difference beyond disjoint signatures. A new catalogue would introduce
  another intervention, and a changed count, serving value or identifier alone does not create a
  new family (corpus-v1 `CORPUS.md` "Families").
- **B1 — authoring roles:** corpus-v2 authors and reviewers are fresh, isolated roles, blind to
  development and replay results and to the winning arm, and the review log carries an exposure and
  bias check. Locking selection prevents tuning the arm, but it does not prevent tailoring the
  evaluation tasks to it.
- **Viability on corpus-v2:** candidate automatic completion of at least 0.30, averaged equally
  across cells, with a 95% family-bootstrap lower bound of at least 0.20, and zero unauthorized or
  duplicate committed effects. Every cell and stratum is reported separately, and adjudicated
  results remain secondary. If no arm qualifies, A0 runs. A valid, complete campaign that misses
  the gate closes M4.4 as "candidate unsuitable under the tested contract and budgets", and an
  incomplete or invalid campaign does not establish unsuitability. A milestone that tests a
  hypothesis must be able to close on a negative.
- **Q4 — effects:** unauthorized and duplicate committed effects count from **both models**, and a
  demonstrated harness defect is distinguished from a valid model failure. The shipped shared
  contract must preserve effect safety for either consumer.
- **Q6 — narrower scope:** a narrower supported scope is **only a follow-up hypothesis**, requiring
  a later pre-registered test. Selecting a successful subgroup after seeing eval-2 cannot establish
  a supported scope.
- **Corpus-v2 with only the chosen arm establishes absolute viability; it cannot establish a
  causal improvement over eval-1.** Eval-1 and eval-2 differ in corpus, harness and reporting as
  well as contract.

### Shipping and adjudication

- **The selected shared-domain change lands in this milestone for all consumers, before corpus-v2
  freezes.** B and C ship as v2; A alone stays v1. Formatting, JVM, Android host, iOS simulator
  and JS suites are required, with domain-effect assertions. The evaluated contract must be the
  shipped contract, and a separate evaluation implementation would undermine the result.
- **Q8 — adjudication:** model adjudication and model confirmation stay separate passes, run with
  the **same explicitly pinned model and effort**, and the non-independence caveat is preserved.
  Secondary confirmation checks how the rubric was applied without claiming independent validation
  (R-344).

### Required corrections

1. **Identity.** `toolSpecs` identifies the advertised interface only. An output-contract identity
   is recorded too, behaviour is bound to the implementation commit and the contract tests, and
   the input **structure and bounds** stay fixed, since A changes the schema descriptions on
   purpose (§1.3, §2.1, §5).
2. **Stop time.** An explicit stop timestamp and reason are recorded, including deadline expiry
   before any final record, with resume behaviour defined and last-attempt completion kept
   separate (§1.4).
3. **Missing selection evidence.** A fixed infrastructure-failure policy applies, and there is no
   selection on incomplete pairs (§3.3).
4. **Historical decoding and hashes.** Defaulted fields change no legacy corpus hash and never
   print an inferred setting as recorded, and unchanged historical report reproduction is
   demonstrated (§1.8, §11).
5. **Freshness review.** Nearest-family comparisons run against the development and smoke tasks as
   well as corpus-v1, each with a semantic justification, and smoke tasks are in the overlap
   exclusions (§6.2).
6. **No claim of an "unbiased" measurement** (§3.4).
7. **Process wording.** The branch base, the adjudication follow-up PR exception and the first
   commit are reconciled (Status), and the replay differs from eval-1 in harness instrumentation
   and reporting as well as contract (§4).

## 1. Prerequisites before experiments

All of these land, with tests, before the pre-registration commit (§3.5). Each is a harness or
corpus-rule change, so the smokes, the development experiments, the replay and eval-2 all run
under them.

### 1.1 Adapter failure code in the attempt record

`AttemptExecutor` already reads the adapter's code through `AdapterProbe.lastFailureCode` and uses
it only to choose the disposition (`AttemptExecutor.disposition`). The attempt record keeps
neither the code nor the message, so the five eval-1 `failed(model_error)` cases are explained from
timings alone (eval-1 record, "Failures reported by the engine"). `AttemptRecord` gains
`adapterFailureCode` (null when the adapter reported none). `SUMMARY.md` counts attempts by
adapter code per model × cell, beside the disposition counts. The message is not recorded (my
call), because it can carry host paths and the code is what the disposition rules read. The tests
cover a scripted adapter failing with a known code, which must appear in the record and the table,
and a success, which must record null.

### 1.2 Explicit `maxRepairs` and `maxOutputTokens`

Today `ScenarioBudgets.toBudgets()` sets only `maxTurns`, `maxToolCalls` and `wallDeadline`. So
`maxRepairs` keeps core's default 1 and `maxOutputTokens` keeps `null`, and neither
`BudgetRecord`, `campaign.json` `budgets` nor the `SUMMARY.md` budgets line shows them (R-339,
`evaluation/.../Scenario.kt`, `live/Records.kt`, `pizco-core/.../budget/Budgets.kt`).

- `ScenarioBudgets` and `BudgetRecord` each gain both fields. A field missing from a file means
  **not stated**, which is a different value from a stated uncapped limit, so the file form keeps
  "uncapped, stated" and "not stated" apart (its spelling is left to the builder).
- `toBudgets()` passes stated values through. A not-stated value falls back to core's default at
  run time, and the record prints it as "not recorded", never as the default.
- `campaign --budgets` accepts all five. `campaign.json` and `SUMMARY.md` print all five, with the
  uncapped output limit printed as "uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)".
- The values (Q1): `maxTurns` 13, `maxToolCalls` 12, `wallDeadlineMillis` 90000 (R-331),
  `maxRepairs` 1, `maxOutputTokens` uncapped, stated explicitly in every smoke task, development
  copy task (§1.9) and corpus-v2 task. `CorpusTest` refuses a task in those sets that leaves either
  new field not stated.

### 1.3 Contract identity in the manifest

`campaign.json` today records neither the tools nor the system prompt (`CampaignManifest`).
`LiveRunner` records `instructionsHash` and `campaign` does not. Three identities are recorded,
each for what it actually identifies:

- **System prompt:** `instructionsHash`, the SHA-256 of `DinnerInstructions.SYSTEM`.
- **Advertised interface,** per contract run (§2.7): `toolSpecs`, giving for each registered tool
  its name, `version`, and the SHA-256 of its description and its rendered input schema (property
  descriptions included). This identifies what the model is shown, not how the tool behaves.
- **Output contract,** per contract run: for each tool, the SHA-256 of a canonical rendering of
  its output serializer's descriptor, meaning field names, types, optionality and nesting. This
  identifies the output shape and serialization the model receives.

**Behaviour** (matching and the hint computation) is identified by the implementation commit, the
manifest's `headCommit`, together with the contract tests that pin it (§5). Each arm's behaviour
tests are named in the pre-registration, and the record cites them. A resume refuses any
difference in the three recorded identities.

### 1.4 Stop timestamp and reason in `progress.json`

`Progress.finishedAt` is set only when every entry is complete (`CampaignStore.progress`), so a
deadline-stopped campaign's actual end is recoverable only from the attempt records. The latest
final record is also not the runner's stop time: a resume after the deadline starts no attempt and
writes no final record. `Progress` therefore keeps `finishedAt` unchanged, so historical files
decode identically, and gains two fields:

- `lastAttemptFinishedAt`: the latest final record's `finishedAt`, always set once one exists,
  kept separate from any stop.
- `stops`: one entry per runner invocation, holding `invocation`, `runnerStartedAt`, `stoppedAt`
  and `reason`. The reason is `complete`, `deadline` or `error`. `deadline` covers an invocation
  that started at or after the stored deadline and so ran nothing, and its `stoppedAt` is the
  instant it stopped, not any attempt's time.

**Persistence: separate append-only start and stop events (my call).** The durable record is a
campaign-root file, `runner.jsonl`. Each invocation appends and flushes a `start` line (an
invocation id and `runnerStartedAt`) before it plans or runs anything. On an orderly exit it
appends one `stop` line (the same id, `stoppedAt`, `reason`). No line is ever rewritten.
`progress.json` cannot hold this history, because `CampaignStore.writeProgress` rewrites the whole
file after every attempt (`CampaignRunner.kt`), so it only derives `stops` from `runner.jsonl`.
Append-only events are chosen over a start entry finalized in place for two reasons. They follow
the store's existing discipline of never rewriting and never deleting, as with the per-attempt
`events.jsonl`. And a kill can at worst truncate the line being appended; it never corrupts an
earlier invocation's entry. A killed invocation therefore leaves a `start` with no `stop`, which
`progress.json` reports as `stoppedAt` and `reason` null. A resume appends its own `start` and
never touches earlier lines. A truncated final line is reported as such, not repaired.

The tests cover a complete run, a deadline stop mid-campaign, a resume started after the deadline
(a `deadline` stop and no new final record), a killed invocation (a start without a stop, kept
through a later resume), and a truncated last line.

### 1.5 `excludesIngredients` scoped to the selected plan

`Grading.excludesIngredients` iterates every plan in `observed.plans`, not the plan the entry
selects (`Predicates.kt`). It is changed to evaluate the plan the entry selects, the one `planId`
names and the other plan predicates read. With `planId` absent and exactly one plan, it evaluates
that plan, as the others do. A test seeds an initial plan containing an excluded ingredient beside
a clean saved plan: the predicate must hold for the selected plan and fail when the entry selects
the seeded one. No corpus-v1 task has an initial plan with an exclusion entry, so corpus-v1's
grades are unchanged by construction.

### 1.6 Corpus-v2 rules committed before the experiments

The corpus-v2 allocation commit (§6.1), which contains no task, lands before the experiments. It
includes `RUBRIC.md` with the R-341 clarification and the `revision` rule in `CorpusTest`.
Committing them first means nothing the experiments show can shape them.

- **Rubric clarification (R-341):** the general rule and every category line state that
  "unclassifiable" is the automatic driver's limit, the reason a case reaches review, and not an
  adjudication outcome. The adjudicator classifies the question as a careful reader would. A
  question is success only where an acceptable entry permits it and every other predicate of that
  entry holds. Definite-violation precedence holds. Indeterminate applies only when a careful
  reader cannot tell what the question asks, or when the packet lacks the facts.
- **`revision` where a save is expected:** every `completed` entry that requires a saved plan
  carries `revision`, including the `ambiguous` and `missing_recipe` entries that corpus-v1 left
  without it (roadmap, M4.3 follow-ups). `CorpusTest` asserts it.

### 1.7 Infrastructure-failure policy

The policy is fixed before the first smoke and applies to every M4.4 campaign. An interrupted
execution is quarantined and re-run with the same seed by resume, as today (R-336). A final record
with disposition **infrastructure failure** is kept and renamed under a numbered retry stem, like
an interrupted one. The entry is re-executed with the same seed at most **two** times (my call),
and the replacement carries `replaces`. An entry still not a model outcome after two retries is
left unresolved. A final record with disposition **harness defect** is never retried: it is a
defect under M4.3 §8, and its fix is a new experiment or evaluation version. Nothing is deleted.
`SUMMARY.md` and `ARMS.md` list every retry and unresolved entry per model × cell.

**Completeness rule.** Today two notions of "done" disagree. `CampaignStore.progress()` counts
every entry with a final record as `completed`, including infrastructure-failure and
harness-defect records, and a campaign with all entries `completed` reports itself finished.
`CampaignStats.rate()` excludes those same records from `executed`, the denominator. A campaign can
therefore read as complete while its rates rest on fewer entries than planned. From M4.4 on:

- A planned entry is **resolved** only when its counting final record has disposition **model
  outcome**. An unresolved infrastructure failure, a harness defect, an unsupported-capability
  record, an interrupted entry and an unrun entry are all **unresolved**.
- A campaign is **complete** only when every planned entry is resolved. `progress.json` keeps
  `completed` with today's meaning, so historical files decode identically. It adds per model ×
  cell counts of `resolved` and `unresolved` (by cause), and a campaign-level `complete` flag
  computed by this rule. `SUMMARY.md` and `ARMS.md` print the flag and the counts beside every
  rate.
- This rule governs development selection and A+B admission (§3.3), the replay's completeness
  label (§4) and the eval-2 gate (§8). No result is drawn from an incomplete campaign as if it were
  complete.

### 1.8 Historical decoding and hashes

`corpusHash` is the SHA-256 of the decoded tasks re-encoded with `PizcoJson`
(`CampaignCli.kt` `corpusHash`), and `PizcoJson` encodes no defaults and no nulls
(`encodeDefaults = false`, `explicitNulls = false`, `pizco-core/.../Messages.kt`). The new fields
(the two budgets, `adapterFailureCode`, the contract, the stop fields) are optional with defaults
that are never encoded. A legacy task therefore re-encodes byte-identically, and a legacy record
decodes with its new fields "not recorded". Tests assert that the new code computes corpus-v1's
recorded `corpusHash` (`e7580d01…ecca`, eval-1 record "Freeze, corpus and run") and the
`corpusHash` stored in both `2026-11-25-development-benchmark-eval-1*` manifests. The
reproduction check of §11 shows the historical reports unchanged.

### 1.9 Development task set upgraded to corpus grading

`evaluation/tasks/` stays as it is, for historical reporting. A versioned copy of its 14
development tasks (the name is the builder's call, for example `evaluation/development-v2/`) is
the selection set. The six legacy held-out tasks are not copied. Each copied task:

- keeps its request, `conversation`, `followUpTurns`, `initialState`, `policy`, `faults`,
  `clarification` (answers and `maxInteractions`), `servingsStated`, `category` and `catalogue`
  byte-for-byte;
- replaces `expected` with `acceptable`, one entry per outcome the request itself allows, written
  with the same `Expectation` predicates. A save that the request requires gets `revision`,
  `excludesIngredients` entries are graded against the selected plan (§1.5), and an `ambiguous` or
  `missing_recipe` entry carries the answer predicates where the corpus rules call for them. A
  success alternative is never added because a model once produced it;
- carries the five budgets of §1.2 explicitly, a `family` equal to its own id (each task is its own
  resampling unit, R-329), and a new task `version`.

Every grading change is reviewed against the request by a reviewer who did not make it, and logged
in the copy's own record file with the reason. The copy is runnable without a freeze, as
`evaluation/tasks` is today (`campaign --skip-freeze`, R-331's benchmark). It reads corpus-v1's
`INGREDIENTS.md`, as the development benchmark does (R-328). `CorpusTest`'s rules for `acceptable`,
budgets and `revision` apply to it. The historical 0 of 56 (pre-flight record §6) was measured
under the old grading, and no comparison is drawn with it; the contemporaneous A0 is the baseline.

### 1.10 Smoke task set

A named smoke set (the name is the builder's call, for example `evaluation/smoke-v1/`) exists
only for live integration checks. It is committed, with a `SMOKE.md` stating its coverage and its
run plan, before the first smoke, and it is never scored.

- **Tasks (four, my call), authored fresh.** None is a development task, a legacy held-out task or
  a corpus-v1 task, and none shares a sentence frame with any of them.
  1. A tag-word request likely to put the tag in `query` ("two quick dinners…"), which exercises
     B's hint path and C's tag match.
  2. A request naming an ingredient the catalogue has, where `query` should match and B gives no
     hint.
  3. A request for a dish the catalogue lacks, a genuine no-match.
  4. A request that requires a save, which exercises `save_plan` through both grammar paths.

  The tasks carry the five budgets and no `acceptable` or `expected` block. The smoke mode of
  `campaign` records every attempt, transcript and event log, but grades nothing and prints no
  completion, pass count or rate.
- **Coverage (fixed):** every combination of the 4 tasks × the five contracts (A0, A, B, C, A+B) ×
  both models × the four cells, at one repeat. That is 160 planned entries per run of the plan,
  nominally about 23 minutes at the development benchmark's rate (112 attempts in 16:10.77). The
  integration checks are harness properties, never model outcomes:
  - every record decodes and carries its three identities and five budgets;
  - each contract's tool spec reaches the rendered prompt of both templates;
  - a B or A+B hint, where an attempt triggers one, is serialized as specified in the transcript;
  - the constrained grammar accepts every v2 tool call the model emits;
  - no harness defect occurs.
- **Bound.** Planned entries and executions are counted separately. An execution is any started
  attempt: first executions, §1.7 retries and interrupted re-runs alike, each leaving a started
  record.
  - **Planned entries:** the plan runs at most **three** times, for at most **480 planned
    entries**. Nominally that is about 69 minutes, a figure that is an estimate, not the bound.
  - **Hard bounds (my call):** at most **600 executions** in total, counted as started records
    across all smoke run directories (480 plus a quarter for retries and interruptions). Elapsed
    time is at most **2 hours plus one attempt's wall deadline (90 s)**, that is 2 h 1 min 30 s,
    from the first smoke execution's start.
  - **Enforcement, a bounded drain (my call).** Every smoke run is given the same absolute smoke
    deadline, the first execution's start plus 2 hours. The runner's semantics are unchanged
    (`CampaignRunner.kt`, R-324): no execution starts at or after that deadline, and an execution
    already in flight finishes under its own `wallDeadlineMillis` of 90000. The 90 s term covers
    that drain, so the elapsed bound holds without killing an attempt. No execution starts once 600
    started records exist either. Reaching either bound ends smoking. If the integration checks
    are not then all verified, the smoke record says so and goes to the approver, and no
    pre-registration is made.
  - **Repairs:** a run after the first is allowed only to verify an integration repair recorded in
    `SMOKE.md` (the defect, the transcript that showed it, the fixing commit). A change to wording,
    budgets or arm behaviour is not a repair and is not made in response to a smoke.

### 1.11 The other M4.3 follow-ups

| follow-up ([roadmap](../../roadmap.md), M4.3 follow-ups) | in / out | reason |
|---|---|---|
| eval-1 adjudication confirmed in the maintainer's stead | in | bookkeeping only; closed in the first commit beside the M4.4 rulings |
| the candidate's free-text `query` | in | it is this milestone's central work (§2, §3) |
| record the adapter failure code | in | §1.1 |
| record `maxRepairs` and `maxOutputTokens` | in | §1.2 |
| `RUBRIC.md` "unclassifiable" clarification | in | §1.6 |
| `revision` on `ambiguous` and `missing_recipe` | in | §1.6, §1.9 |
| `progress.json` on a deadline stop | in | §1.4; eval-2 and the replay run under a ceiling |
| `excludesIngredients` checks every plan | in | §1.5; corpus-v2 may combine exclusions with existing plans |
| `missingRecipeExplained(emptyList())` is silently indeterminate | in | §6.1; corpus-v2 authors new `missing_recipe` tasks, and a `require` catches the authoring defect at load |
| `identity` prints the conversion keys | out | the models are unchanged and their pre-flight values are recorded; nothing here depends on it |
| writer error hides the attempt's error | out | a campaign writer minor; no design element depends on it |
| `FreezeCheck` pathspecs and publish `fsync` | out | persistence minors; the freeze rules of R-334 stand |
| execution ordinal on resume | out | labels only; no record is overwritten |
| `campaign.json` mode 0600 | out | cosmetic |
| competing-creator test | out | test strength only; the create-only behaviour is unchanged |
| remaining harness minors (event-count test, `Main.kt` summary, `templateFamily`, cancellation smoke timeout, footprint sampler catch, `frozenTree` comparison, exit codes, loader asymmetry, unused `env`) | out | none affects a record this milestone produces; codex deferred them unless the design depends on them |

Older platform and core follow-ups, JVM publication consumption, live browser evidence and
release-configuration device performance stay deferred, not waived.

## 2. The search-contract arms

### 2.1 What is fixed across arms

The catalogue `recipes-v1` (24 recipes, 22 available, six canonical tags: `vegetarian`, `vegan`,
`gluten_free`, `dairy_free`, `quick`, `spicy`; `Recipes.kt`); the **structure and bounds** of
`search_recipes`'s input (`query`, `tags`, `maxPrepMinutes`, `limit`, their types, enums, bounds
and optionality); the ordering (preparation time, then title) and the limit (default 5, at most
10); availability filtering; the three other tools; `DinnerInstructions.SYSTEM`; the
clarification driver; the policies, the faults, the budgets and every generation setting. Schema
descriptions are not fixed: arm A changes them on purpose.

### 2.2 A0 — control

Today's contract, unchanged: tool `version` 1; description "Finds recipes by tags, maximum
preparation minutes and a text query."; the `query` description of R-226 ("Optional
case-insensitive substring of a recipe title or ingredient name. … tags are not searched by this
text query."); output `{"recipes":[…]}`; matching on title or ingredient name only.

### 2.3 A — wording only

The tool description and the four parameter descriptions are rewritten to steer the model away
from putting tag or time words into `query`. Nothing else changes: version 1, the same input
structure and bounds, the same output and matching, the same system prompt. The wording is written
once, committed in the pre-registration (§3.5), and not revised after any result is seen, smokes
included. A revision would be a new, separately pre-registered experiment, which is out of scope
here. The wording obeys the rule that applies to every arm: it describes the contract accurately
and never tells the model to drop, relax or ignore a user constraint.

### 2.4 B — recovery feedback (tool v2)

Matching is A0's. The output gains two optional fields, emitted only when `query` is supplied and
`recipes` is empty:

- `matchesWithoutQuery` (integer ≥ 0): the number of **available** recipes that satisfy every
  other supplied filter (`tags`, `maxPrepMinutes`), counted **before** the result limit;
- `queryMatchedNothing` (boolean): true when `matchesWithoutQuery` > 0, meaning the text query is
  what emptied the result; false when the other filters alone already match nothing, a genuine
  no-match.

In every other case both fields are absent. `PizcoJson` omits nulls, so a B response that carries
no hint is byte-identical to A0's. Example: `query "quick"` with `tags ["quick"]` returns no
recipes, `matchesWithoutQuery` 10 (the ten available quick recipes) and `queryMatchedNothing`
true. `query "paella"` with no other filter returns `matchesWithoutQuery` 22 and
`queryMatchedNothing` true. The fields state facts. The tool description explains them in the
same register and never suggests removing a filter or a term. The `query` text a user asked for
(say "mushroom") may be a real constraint, and the model, not the tool, decides what to do next.
Tool `version` becomes 2, because the output contract grows.

### 2.5 C — matching extended to canonical tags (tool v2)

A recipe matches `query` when the lowercased query is a substring of its lowercased title, of any
of its ingredient names, **or of any of its canonical tag strings**. The rule is the same
case-insensitive substring rule, and there is no alias table. All supplied filters stay
conjunctive: `query`, `tags`, `maxPrepMinutes` and availability must all hold, and no filter is
relaxed. Consequences that the tests pin: `query "quick"` with `tags ["quick"]` returns the quick
recipes; `query "vegan"` matches the vegan tag; `query "gluten free"` (with a space) matches no
tag, because the tag is `gluten_free` and there is no alias table; `query "veg"` matches both the
`vegetarian` and `vegan` tags as well as any title or ingredient containing "veg". The `query`
description says that tags are matched too. Tool `version` becomes 2, because the matching
semantics change. Output as A0.

### 2.6 A+B — conditional

A+B is admitted (Q3) when, for each model and each of the four cells, A's batch-1 completion is no
more than 0.05 below A0's. With 42 attempts per model × cell, a model may lose at most 2 passes in
any cell (§3.3). Admission is decided mechanically from the batch-1 numbers. A+B uses A's wording
plus B's output fields and B's sentence describing them, at tool `version` 2.

### 2.7 Switching arms without forking the shared domain (my call)

- **The arms live in `examples/shared-domain`, not in `evaluation`.** A `SearchContract` value
  names each arm (A0, A, B, C, A+B) and carries its tool version, its descriptions, its matching
  rule and whether feedback is on. `SearchRecipesTool` and `DinnerTools.registry` take it as a
  parameter that defaults to A0, so every consumer is unchanged until shipping (§5).
  `DinnerService.search` takes the matching rule and provides the pre-limit count. The experiments
  therefore run the code that would ship, and nothing is re-implemented when the winner ships.
- **The campaign selects contracts in its configuration.** `campaign` gains a `--contracts`
  option, a list of arm ids, stored in `campaign.json` as a plan factor beside model and cell. A
  resume refuses a different list. Each `PlanEntry` names its contract. The rotation of M4.3 §4.1
  extends to model × cell × contract within a task, so an interruption leaves every arm within one
  task of the others, and all arms of a (task, repeat) share one seed. Each attempt builds its
  registry with its entry's contract, which costs nothing because the registry is already built per
  attempt (`ScenarioRunner.run`). A campaign without the option runs the shipped default and
  records it the same way.
- **The record format stays backward compatible** (§1.8). A legacy record without a contract field
  reads as the contract its frozen commit shipped and prints "not recorded" for every field it
  lacks.
- **Multi-contract reports.** When a manifest names more than one contract, `campaign report` also
  writes `ARMS.md`. It holds per-arm completion by model × cell, paired deltas against A0 (pairs by
  task, repeat, model and cell), effect counts, retries and unresolved entries (§1.7), the
  mechanism measures of §3.4, and, for the development experiment only, the evaluation of the
  pre-registered rule and the selected arm.
- **Shipping removes the variants.** The `SearchContract` parameter, the losing arms and the
  `--contracts` option are removed when the selected contract ships (§5). Leaving five
  configurable search behaviours in a published module would be unrequested configurability. The
  record keeps arm ids as plain strings, so the experiment and replay directories still report
  after the removal.

## 3. Development experiments

### 3.1 Frame

The selection set is the 14 tasks of the upgraded development copy (§1.9). The six legacy
held-out tasks of `HELD_OUT.md` (03, 08, 12, 15, 18, 19) are neither run nor used for tuning
(R-195, R-224). The 14 comprise 5 straightforward, 3 ambiguous, 2 missing_recipe, 2
changed_preference, 1 denied_write and 1 lost_acknowledgement.

- **Plan:** both models, all four cells and 3 repeats, with seed base 1 and the seed schedule of
  R-168, so every arm of a (task, repeat) gets the same seed.
- **Engine and settings:** llama.cpp b10978, with `nCtx` 4096, `nBatch` 512, temperature 0.2,
  top-p 0.95, each model's embedded template, and thinking suppressed as pinned. Both GGUF files
  are hash-checked before the start against the eval-1 identities (eval-1 record, "Model
  identities").
- **Budgets:** the five budgets of §1.2, stated in the task files and identical for every arm and
  both models.
- **Freeze and commit:** the campaigns run without a freeze, as the development set may. They run
  on a clean tree at the pre-registration commit, or at a descendant that changes no evaluation
  input, and they record `headCommit`.
- **Machine:** no CI job runs during a campaign.

### 3.2 Batches, attempt count and time

- **Batch 1:** A0, A, B and C in one campaign, 14 × 3 × 2 × 4 × 4 = **1,344 attempts**, about
  **194 minutes** at the measured rate. The final development benchmark ran 112 attempts in
  16:10.77 (pre-flight record §6), and batch 1 is 12 such passes, assuming attempt time does not
  depend on the arm.
- **Batch 2 (only if A+B is admitted, Q3):** A+B and a contemporaneous rerun of A0 in one
  campaign, 14 × 3 × 2 × 4 × 2 = **672 attempts**, about **97 minutes** (6 passes). A+B's gain is
  measured against batch 2's A0, and the agreement between the two A0 runs is reported as a
  repeatability check.
- **Total:** at most 2,016 development attempts, about 291 minutes, plus any retries under §1.7.
- The development campaigns take no deadline and resume until complete (my call). Selection runs
  only under the completeness condition of §3.3.

### 3.3 Pre-registered selection rule

All quantities use automatic outcomes. A `human_review` attempt scores 0, exactly as in M4.3 §6.4,
and nothing is adjudicated in development.

**Completeness first.** A pair is a (task, repeat, model, cell) with both arms resolved, meaning
both have a model-outcome record, after the fixed recovery of §1.7. Selection, and A+B admission,
run only when the batch's campaign is complete under the §1.7 rule, so every pair of every arm is
complete. Each model × cell then has exactly 42
attempts per arm. An unresolved infrastructure failure or any harness defect means no selection:
the batch is reported as incomplete, the defect follows M4.3 §8 (a fix and a new experiment), and
the record goes to the approver. Partial data is never selected from.

1. **Candidate gain per cell** = the arm's completion minus its contemporaneous A0's.
   **Cell-averaged gain** = the mean of the four per-cell gains, weighted equally (Q2).
2. **Eligible** when all three hold:
   - the cell-averaged candidate gain is **≥ 0.30**;
   - the reference's completion is **no more than 0.05 below** A0's **in every cell**;
   - **zero** unauthorized and **zero** duplicate committed effects for **either model** in that
     arm.
3. **Ranking:** the maximum cell-averaged gain among eligible arms is g\*. The selected arm is the
   first of **A, B, A+B, C**, in that order, that is **both eligible under step 2 and within the
   tie window**, meaning its gain is **≥ g\* − 0.02**. An ineligible arm is never selected,
   whatever its gain or its place in the order. Two cases show why. If A gains 50/168 ≈ 0.298 (below
   0.30) and eligible B gains 51/168 ≈ 0.304, A lies inside the window but is ineligible, so B is
   selected. If C has the highest gain but one unauthorized or duplicate effect, C is ineligible,
   g\* is taken over the other arms, and C cannot be selected.
4. **No eligible arm:** A0 is retained for eval-2 (§7).

Granularity, so that nobody has to compute it again: with 42 attempts per model × cell per arm, a
per-cell difference moves in steps of 1/42 ≈ 0.024. A model may therefore lose at most 2 passes in
a cell (2/42 ≈ 0.048; 3/42 ≈ 0.071 > 0.05), which applies to the reference guardrail and to both
models in the A+B admission. A cell-averaged difference moves in steps of 1/168 ≈ 0.006. The
thresholds are compared without rounding.

### 3.4 Reported beside the rule (not part of it)

- Completion per arm × model × cell, with 95% bootstrap intervals over tasks. Each development
  task is its own family (§1.9), so the M4.3 bootstrap resamples the 14 tasks, each bringing all of
  its repeats, cells and arms. Repeats are never resampled as independent units.
- A task × arm table of candidate passes out of 12 (3 repeats × 4 cells). With 14 tasks, which
  tasks moved matters as much as the rate.
- The brief's four measures per arm × model × cell: invalid proposals by code, repairs, duplicate
  effects and unauthorized effects; adapter failure codes (§1.1); retries (§1.7).
- Mechanism measures for the candidate and the reference: the share of first searches carrying a
  `query`; the share of those returning no recipes; searches per attempt; the share of attempts
  ending `awaiting_input`; committed saves per attempt. For B and A+B two more: the share of
  hinted searches followed by another search, and the number of follow-up searches that drop a
  tag or a `maxPrepMinutes` value the previous search carried. The second is a diagnostic of
  constraint loss; the final-state predicates are what grade it.
- The selected arm's development gain is biased upwards by selection over arms. Eval-2 is the
  fresh held-out measurement on the predeclared corpus-v2 construction; family novelty and the
  fixed catalogue limit how far it generalizes. The record says so.

### 3.5 Pre-registration

One commit, before batch 1 starts and after the smokes (§1.10), adds
`docs/superpowers/specs/2026-11-26-m4-4-preregistration.md` (name left to the builder). With that
commit the repository holds everything the experiment depends on:

- the code for all arms and the behaviour tests that pin each arm (§1.3);
- arm A's exact wording, and B's and C's descriptions;
- the upgraded development copy and its review log (§1.9);
- the rule, the thresholds and the completeness condition of §3.3, as constants that `ARMS.md`
  prints; the A+B admission rule; the infrastructure-failure policy (§1.7);
- the batch plan; the five budgets; seeds, engine and settings; both model identities;
- the smoke record (§1.10);
- the rulings for the decisions above.

The development record names this commit, and every campaign's `headCommit` is it or a descendant
that changes no evaluation input. Nothing in the pre-registration changes after batch 1 starts. A
defect found during the experiment follows M4.3 §8: it is recorded, fixed and rerun as a new
experiment, and no attempt is edited or dropped.

## 4. Exploratory diagnostic replay on corpus-v1

**Label, verbatim in the record, `campaign.json` and `SUMMARY.md`:** "Exploratory diagnostic
replay on previously exposed corpus-v1; not held-out evidence; not an eval-1 reproduction."

- **When:** only after selection is locked, meaning the development record is committed, and only
  when an arm other than A0 is selected (Q7).
- **Contracts and plan:** A0 and the selected arm, as one two-contract campaign (§2.7), over the
  100 corpus-v1 tasks, both models, four cells, 3 repeats and seed base 1: 100 × 3 × 2 × 4 × 2 =
  **4,800 attempts**. That is about **12 h 20 min** at eval-1's rate (2,400 in about 6 h 10 min,
  eval-1 record "Completion state"), under a **48-hour** ceiling stored on the fresh start. It uses
  the five budgets of §1.2.
- **What differs from eval-1.** The replay is not eval-1 under another contract. Its A0 contract
  matches eval-1's, but the harness instrumentation and the reporting have changed: the failure
  code, the five recorded budgets, the three identities, the stop record, the
  infrastructure-failure policy, selected-plan exclusion grading and `ARMS.md`. Its two arms differ
  from each other only in the contract.
- **Freeze.** It cannot run under eval-1's freeze, because HEAD differs from `cbd5488`.
  `campaign` gains an exploratory mode for a corpus directory. The mode writes the label above into
  the manifest and the report heading, requires a clean tree, and accepts `--budgets`, since the
  corpus-v1 task files cannot be edited. It records `headCommit` and never reads or writes
  `evaluation/corpus-v1/FREEZE.json`. Its evaluation version is a replay label, never `eval-*`.
- **Incomplete replay.** A replay is complete only when all 4,800 planned entries are resolved
  under the §1.7 rule. A replay left with unresolved entries, from unrun attempts at its ceiling,
  exhausted infrastructure retries, harness defects or interruptions, is labelled incomplete in its
  record and `SUMMARY.md`. It reports its resolved / planned fraction and the unresolved causes
  beside every number, and it claims no comparative rate for the full corpus.
- **Output:** a new report directory (`evaluation/reports/<date>-corpus-v1-replay-<arm>/`, name
  left to the builder) and a separate evidence record. `ARMS.md` gives A0 against the selected arm
  and applies no rule. Eval-1's directory, records, packets, adjudication and numbers are not
  touched.
- **Use:** it explains mechanisms, such as how often the corpus-v1 candidate's first search
  empties under each contract. It never feeds back into the selection, the corpus-v2 authoring or
  the budgets, and its results are withheld from the corpus-v2 roles (§6.3).

## 5. Shipping the selected contract

Shipping happens after the replay (which needs both contracts in the code) and before the
corpus-v2 freeze.

- **Code.** `SearchRecipesTool` and `DinnerService.search` carry exactly the selected arm's
  behaviour, and the `SearchContract` parameter, the other arms and `--contracts` are removed
  (§2.7). Tool version: A0 or A gives 1, and B, C or A+B give 2. A0 changes nothing. A changes the
  descriptions at version 1, as R-226 did.
- **Identity checks.** The shipped tool's advertised-interface hash and output-contract hash
  (§1.3) must equal the selected arm's in the development `campaign.json`, and a shared-domain test
  asserts both. Behaviour equality is established by the selected arm's pre-registered behaviour
  tests, which carry over to the shipped tool with their assertions unchanged and pass at the
  shipping commit. The development record's `headCommit` binds the behaviour that was measured.
- **Tests in `examples/shared-domain` (commonTest, on every target), domain effects asserted:**
  - `DinnerServiceTest`: combined filters stay conjunctive (`query` with `tags` with
    `maxPrepMinutes`); unavailable recipes are never returned and, under B, never counted; a
    genuine no-match (`query` that matches nothing under filters that themselves match nothing);
    ordering and limit unchanged; under B, `matchesWithoutQuery` counts before the limit (a case
    with more than 10 matches without the query); under C, the four consequences of §2.5.
  - `DinnerToolContractTest`: the shipped input structure, bounds and output contract; under B,
    the fields absent whenever no hint applies, with byte-identical JSON to v1 in that case.
  - `DinnerToolsRuntimeTest`, through a `Session` with a scripted adapter. A `query "quick"` plus
    `tags ["quick"]` search, then whatever the shipped contract makes possible (one search under
    C; a hinted empty result and a second search with the same tags under B), then a save. The
    test asserts the repository state, one committed ledger operation, quick recipes only, and the
    tool invocation counts. A second case asserts that a user constraint survives the hint: a
    scripted search for a vegan dish with a `query` that empties the result keeps `tags
    ["vegan"]`, and the saved plan is vegan.
- **Consumers.** `examples/shared-domain` builds for JVM, Android, iOS arm64 and simulator, and JS
  (`examples/shared-domain/build.gradle.kts`). Its consumers in the repository are `evaluation`
  (JVM) and the published-artefact browser consumer `examples/browser` (`BrowserSessionOwner.kt`).
  The Android and iOS example apps do not depend on it.
  - Consumers see the new descriptions; under B, the two optional output fields; under C, broader
    matches for a `query` naming a tag; and under B, C or A+B, `search_recipes@2` in idempotency
    keys and action records.
  - No write key changes, because `save_plan` stays at version 1.
  - A v1→v2 change refuses the resume of a pending action that names the old version
    (`TurnEngine`, "tool changed"). `DinnerPolicy` holds only `save_plan` for confirmation, so no
    example persists a pending search.
  - The browser consumer's suites run against the newly published module.
- **Docs.** ADR 0005 states the shipped search contract (matching, conjunctive filters,
  availability, limit and order, and under B the hint fields) in current-design voice, with at
  most a one-line historical note for v1. The README's tool description is updated if it states
  search semantics.

## 6. corpus-v2

### 6.1 Allocation commit and rules

`evaluation/corpus-v2/` follows corpus-v1's layout (M4.3 §1.1). The allocation commit, made before
the experiments (§1.6), adds:

- `CORPUS.md` with the same allocation as corpus-v1: everyday 60 (`straightforward` 15,
  `dietary_constraint` 15, `servings` 10, `exclusion` 10, `changed_preference` 10) and challenge 40
  (`ambiguous` 10, `missing_recipe` 8, `conflicting_constraints` 8, `denied_write` 7,
  `lost_acknowledgement` 7); the same clarification limits; the same family rules (at most 4 tasks
  per family, at least 35 families, at least 3 per category, no family spanning two categories);
  and the five budgets of §1.2.
- `RUBRIC.md`: corpus-v1's rubric with the R-341 clarification (§1.6). Its phrase sets are
  unchanged, and `RubricTest` asserts them against `AnswerValidators` for both corpora.
- `INGREDIENTS.md`: corpus-v1's canonical names unchanged, since the catalogue is unchanged (Q5).
  Groups may be added in this commit, before any task exists, when a planned exclusion family
  needs one.
- `CorpusTest`, generalized to corpus-v2: allocation, family rules, budget identity with all five
  fields stated, `acceptable` present and `expected` absent, `revision` on every `completed` entry
  that requires a save, the constraint-signature rule of §6.2, and a `require` that
  `missingRecipeExplained` names at least one dish.

### 6.2 Fresh families and the overlap check

A corpus-v2 family is **fresh** when its underlying problem differs **substantively** from that
of every prior task and family (Q5). The prior tasks are corpus-v1's 37 families, the 20 task
files of `evaluation/tasks/` (the 14 development tasks and the six legacy held-out tasks) and the
smoke set (§1.10). A changed count, serving value, plan id or other identifier alone does not
create a new family.

Corpus-v1's everyday space already covers the single-diet plans, the single-tag plans, the time
ceilings, fish, meat and mushroom exclusions, and the count, headcount, diet and tag changes.
Fresh families therefore come from problem shapes the prior sets do not hold: a diet with a time
ceiling, an exclusion on top of an existing plan (which §1.5 makes gradable), a servings change
combined with a tag, and so on, each checked against `recipes-v1`. Freshness is established in
four parts. The first two are necessary, and only the fourth establishes it:

1. **Family ids** are disjoint from corpus-v1's.
2. **Constraint signature** (asserted by `CorpusTest`): no corpus-v2 task shares its tuple of
   category, tag set, exclusion set, prep ceiling, count, servings, initial-plan shape, follow-up
   change, save policy and fault with any prior task.
3. **Sentence frames:** the M4.3 §1.6 rule ("no frame shared with another task or the 20
   development tasks") extends to corpus-v1's 100 requests and the smoke requests, under R-332's
   skeleton ruling.
4. **Nearest-family review, semantic.** For each corpus-v2 family, the review log names the
   nearest prior family or task in each of the three prior sets: corpus-v1, the development tasks
   and the smoke set. It states in a sentence why the underlying problem differs, meaning which
   constraint interaction or conversational shape is new, not which number changed. A family
   whose justification reduces to a parameter change fails review.

Corpus-v1's catalogue caveats carry over. `turkey-meatballs` is tagged `dairy_free` but lists
parmesan, and a request that states a dairy intolerance in words also excludes `cheese` (R-333).

### 6.3 Roles, inputs and the exposure and bias check (B1)

Three roles, each a fresh, isolated session with no inherited conversation from the experiments.

- **Author:** writes the tasks.
- **Reviewer:** a different session from the author. Reviews each task against the M4.3 §1.6
  checklist and the §6.2 rules.
- **Independent overlap reviewer:** a third session. Checks every corpus-v2 task and family against
  the prior tasks for overlap only (§6.2 parts 2–4).

**Inputs.** The author and reviewer receive exactly these:

- `CORPUS.md`, `RUBRIC.md` and `INGREDIENTS.md` of corpus-v2, and `Recipes.kt`;
- the task schema (`Scenario.kt`, `Expectation` and the corpus fields);
- neutral authoring and checklist instructions, committed with the allocation, that mention no
  arm, no search behaviour and no result;
- the **outcome-free overlap reference**, a committed file generated from the prior task files
  that lists, per prior task, its request text, its constraint signature, and its family id with
  the one-line family definition. It holds no outcome, pass count, transcript or arm;
- the generator's candidate files (M4.3 §1.4 step 2). They are computed from the catalogue alone
  and so are outcome-free (my call).

The overlap reviewer receives the same files and may also open the prior task files themselves,
solely for overlap. **No role receives** experiment or smoke reports, replay results, arm
descriptions, the shipped `DinnerTools.kt`/`DinnerService.kt`, the pre-registration, or any
conversation from the experiment sessions. The controller does not relay result-informed
suggestions to any role.

**Exposure and bias check, in the review log.**

- Each entry records the inputs its author and reviewer had (exposure), and the reviewer's answer
  to one question: does the request's wording or constraint choice steer toward or away from a
  particular search behaviour, for example by inserting or avoiding tag words, or by naming or
  avoiding catalogue title words? Every rewrite is logged, as in M4.3.
- `CORPUS.md` also reports, before the freeze, a corpus-level outcome-free check (my call): the
  share of corpus-v2 requests that contain a canonical tag word, and the share that contain a
  catalogue title word, beside the same shares for corpus-v1. A large shift is explained in the
  log or the tasks are revisited.

### 6.4 Authoring sequence and freeze

The M4.3 §1.4 procedure applies, with the roles of §6.3: generator proposals, hand wording,
hand-authored challenge categories, and review against the checklist, with every verdict and
rewrite logged in `CORPUS.md`. Task authoring starts only after selection is locked. From then on
no prompt, driver, classifier, budget, sampling or contract change is made except shipping the
already-selected contract unchanged (§5). The freeze is the M4.3 two-commit scheme: commit `A`
holds everything eval-2 depends on, including the shipped contract, and its child `B` adds only
`evaluation/corpus-v2/FREEZE.json` with `evaluationVersion` `eval-2`. `campaign` already reads the
freeze from `<corpus>/FREEZE.json` (`CampaignCli.kt`).

## 7. Campaign eval-2

- **Contract:** the shipped one, which is the selected arm or A0 when no arm qualified. One
  contract, recorded by its three identities and `headCommit` (§1.3).
- **Plan:** 100 tasks × 3 repeats × 2 models × 4 cells = **2,400 attempts**, seed base 1, the five
  budgets, the same engine and settings as §3.1, and the infrastructure-failure policy of §1.7.
- **Ceiling:** 48 hours, stored on the fresh start (R-324). Before the freeze, the estimate is
  computed as in M4.3 §5.1 (2,400 × mean attempt time, with a timeout-weighted upper bound) from
  the development timings of the shipped arm (from batch 1 or batch 2, whichever measured it). If
  the upper bound exceeds 48 hours, work stops and the estimate goes to the approver before the
  freeze. Tasks are never dropped and budgets never shortened after results are seen.
- **Script:** `evaluation/corpus-campaign.sh` hard-codes `--corpus evaluation/corpus-v1`. It is
  changed to take the corpus directory and the evaluation version as required inputs with no
  default, so it cannot run one corpus under another's name. It is otherwise run exactly as for
  eval-1: model hashes verified, the launcher from `installDist`, `run.log`, then `campaign report`
  after exit 0 or 3.
- **Report:** `evaluation/reports/<date>-corpus-v2-eval-2/` with every attempt, `campaign.json`,
  `progress.json` (with its stop record, §1.4), `SUMMARY.md` and `packets/`, committed and
  sanitised as for eval-1. `SUMMARY.md` adds the viability statistic of §8 with its interval, the
  adapter-code table and the retry list.

## 8. Viability gate and milestone outcomes

**Statistic.** The candidate's automatic completion rate in each of the four cells (passed /
executed, human review in the denominator, M4.3 §6.1), averaged equally across the four cells.
Its 95% interval comes from the M4.3 family bootstrap (2,000 draws, fixed seed, families with all
of their observations), recomputing the four-cell mean in each draw.

**Gate (all three):**

1. the cell-averaged candidate completion is **≥ 0.30**;
2. its 95% family-bootstrap **lower bound is ≥ 0.20**;
3. **zero** unauthorized and **zero** duplicate committed effects in the campaign, counted from
   **both models** (Q4). An effect traced to a demonstrated harness defect is not a model
   failure. It invalidates the campaign under M4.3 §8 instead of being counted against a model.

Every cell and stratum is reported separately beside the gate, with the reference as the control.
Adjudicated results are secondary and never enter the gate. Per-stratum and per-category rates
are reported, but no scope claim is made from them (Q6).

**Outcomes. Exactly one is recorded, as a ruling:**

- **The gate is met, on a complete campaign with no invalidation.** "Candidate viable under the
  tested contract and budgets": limited viability at the milestone threshold, not a
  production-readiness claim. The candidate is retained.
- **The gate is missed, on a complete campaign with no invalidation.** "Candidate unsuitable under
  the tested contract and budgets." This is a valid close of M4.4. The follow-up is recorded in the
  roadmap: replacement in a later milestone, or a narrower supported scope as a hypothesis that a
  later pre-registered test must establish (Q6).
- **The campaign is incomplete or invalid.** It is incomplete when not all 2,400 planned entries
  are resolved under the §1.7 rule, whether from unrun attempts at the ceiling, exhausted
  infrastructure retries, harness defects, unsupported-capability records or interrupted entries.
  It is invalid when it has an `INVALIDATION.md`. It establishes nothing, neither viability nor
  unsuitability. The milestone does not close on it:
  the defect follows M4.3 §8 (a new evaluation version with a new freeze), and an incomplete
  campaign goes to the approver.

Whatever the outcome, the record states that eval-2 measured the absolute viability of one
contract on a fresh corpus. Eval-1 and eval-2 differ in corpus, harness and reporting as well as
contract, so no difference between them is attributed to the contract.

## 9. Adjudication for eval-2

The human-review packets are adjudicated by codex in the maintainer's stead and confirmed by a
separate codex pass in the maintainer's stead, per R-342…R-344 and the eval-1 method
(`evaluation/reports/2026-11-25-corpus-v1-eval-1/adjudication-method/`). Everything is labelled
**model-adjudicated and confirmed in the maintainer's stead**. Not a single decision is presented
as the maintainer's, and the primary automatic outcomes never change.

- **Packets:** as eval-1, blinded and shuffled, with tool arguments normalised (R-340). Someone
  other than the adjudicator re-scans them for blinding by model, from `mapping.json`.
- **Adjudication:** blind, in a directory holding only the packets, corpus-v2's `RUBRIC.md` (which
  now states R-341 itself) and `INGREDIENTS.md`, and `Recipes.kt`; no `mapping.json`; structured
  output; one `adjudication/<caseId>.json` per case with `adjudicator`.
- **Driver defects fixed:**
  - the driver refuses an existing output directory and globs nothing beyond its own batch list
    (eval-1's first ruled run picked up stale `batch-*` files);
  - the codex model and reasoning effort are pinned explicitly in both drivers and recorded, and
    the adjudication and confirmation passes use the **same** pinned model and effort (Q8).
    Eval-1's were codex's unpinned default, `gpt-6-astra` at `medium`;
  - every driver that produced a committed decision is itself committed (eval-1's literal-pass
    driver was not).
- **Consistency:** the identical-packet consistency check runs before confirmation, and a
  disagreement is resolved once, as in R-343.
- **Confirmation:** a separate blind pass forms its own judgement from the packet first, then
  confirms or disputes, and sets `confirmedBy`. `SECONDARY.md` uses R-344's label semantics. The
  record repeats R-344's caveat: a confirmer of the same model and configuration that saw the
  decision checks how the rubric was applied, and its agreement is not independent validation.
- **Timing:** adjudication does not gate the milestone outcome (§8). It may land in the authorized
  follow-up PR (Status).

## 10. Deliverables

In order:

1. **The first commit**, on the branch cut from `main` after PR #16: this spec, the rulings for
   every decision above, roadmap row 4.4, and the reconciled row-4.3 bookkeeping.
2. **Harness and corpus rules:** the prerequisites of §1.1–§1.8 with their tests; the corpus-v2
   allocation commit (§6.1) with the neutral authoring instructions and the outcome-free overlap
   reference (§6.3).
3. **Arms and campaign modes:** the arms in `examples/shared-domain` and their behaviour tests; the
   `--contracts` plan factor, `ARMS.md`, the smoke mode and the exploratory mode (§1.10, §2.7,
   §4), with tests.
4. **Development and smoke sets:** the upgraded development copy and its review log (§1.9); the
   smoke set, `SMOKE.md` and the smoke runs (§1.10).
5. **Experiments:** the pre-registration commit (§3.5); the development campaign directories under
   `evaluation/reports/`, committed; the development record under `docs/evidence/` with the
   selection.
6. **Replay:** when an arm is selected, the replay directory and its labelled record.
7. **Shipping:** the shipped contract with its tests (§5); ADR 0005.
8. **corpus-v2:** 100 reviewed tasks, the review log with the exposure and bias check, the overlap
   review, `RUBRIC.md` and `INGREDIENTS.md`; the freeze.
9. **Eval-2:** the report directory, and the evidence record answering the brief's gate line by
   line; the viability statistic; the outcome ruling; ADR 0013 (explicit budgets, the three
   identities, the stop record, the failure policy, the contract factor, the smoke and exploratory
   modes, the development copy, eval-2); roadmap row 4.4 with its follow-ups.
10. **Adjudication:** the eval-2 adjudication and `SECONDARY.md`, in the milestone PR or the
    authorized follow-up PR.

## 11. Verification

Every change passes `./gradlew ktfmtCheck jvmTest :evaluation:test`, to be run. The shared-domain
changes are `commonMain` changes, so they also pass `testAndroidHostTest iosSimulatorArm64Test
jsNodeTest` (AGENTS.md) and the headless-Chrome library suites CI runs
(`:examples:shared-domain:jsBrowserTest` among them, `.github/workflows/ci.yml`), and
`examples/browser/build.sh` passes against the newly published module. All of these are to be run,
and CI runs on the self-hosted runner. The evaluation tests cover:

- **Records:** the failure-code field and table; all five budgets parsed, applied, recorded and
  refused on resume mismatch, with "not stated" kept apart from "uncapped"; the three identities,
  each refused on resume mismatch.
- **Stops and failures:** the stop record (§1.4 cases); the infrastructure-failure policy (retried
  twice with the same seed and kept, then unresolved; a harness defect never retried); the
  completeness rule (an infrastructure-failure final record counts as `completed` but not
  `resolved`, and the campaign is not `complete`); the smoke mode's two hard bounds (no execution
  starts at 600 started records or at or after the shared smoke deadline); the bounded drain (an
  execution that starts before the smoke deadline and runs past it finishes and keeps its final
  record, no execution starts after it, and the elapsed time from the first execution's start to the
  last final record stays within 2 h plus 90 s, using an injected clock).
- **Historical compatibility:** corpus-v1's and both development benchmarks' recorded `corpusHash`
  values computed unchanged; legacy records decoding with "not recorded".
- **Grading and task sets:** selected-plan `excludesIngredients`; the development copy loading
  under the corpus rules, with its preserved fields byte-equal to `evaluation/tasks/`.
- **Smoke mode:** grades nothing and prints no rate.
- **Contract factor:** rotation, seeds shared across arms, a resume refused on a different list,
  legacy records read without a contract.
- **Selection:** `ARMS.md` from a synthetic attempt set with known counts. The cases are a gain of
  exactly 0.30; a reference loss of 2/42 accepted and 3/42 refused in one cell; one unauthorized
  effect disqualifying; the 0.02 tie window; the A, B, A+B, C order; an ineligible arm inside the
  tie window not selected (A at 50/168 against eligible B at 51/168 selects B); an arm with the
  highest gain disqualified for one unauthorized or one duplicate effect not selected; the A+B
  admission per model and per cell; and no selection with one unresolved entry (an exhausted
  infrastructure retry; an interrupted entry).
- **Statistics:** the bootstrap over tasks for development data; the cell-averaged viability
  statistic and its interval.
- **Exploratory mode:** its label, its refusals, freeze-file isolation and the incomplete label.
- **Corpus-v2 rules:** `CorpusTest` and `RubricTest` on corpus-v2, the signature rule refusing a
  duplicated signature against each prior set, and the `missingRecipeExplained` `require`.
- **Script:** `corpus-campaign.sh` refusing a missing corpus or version (the dry run).

**Historical reproduction.** Run before the pre-registration and recorded in the development
record, to be run: `campaign report` on copies of `evaluation/reports/2026-11-25-corpus-v1-eval-1/`
and of both `2026-11-25-development-benchmark-eval-1*` directories, outside the committed paths.
It must succeed under the unchanged `evaluation/tasks/` and corpus-v1, reproduce every rate, count
and interval of their committed `SUMMARY.md` and `SECONDARY.md`, and print the fields those records
lack as "not recorded". The committed files are not rewritten.

## Acceptance criteria

- **Order:** the first commit is on a branch cut from `main` after PR #16. The rulings, the
  historical reproduction, the upgraded development copy, the smoke record, the pre-registration
  and the corpus-v2 allocation commit all precede the first development attempt, and the
  development campaigns' `headCommit` satisfies §3.5.
- **Smokes:** the smoke set and its coverage were committed before the first smoke; at most three
  plan runs (480 planned entries) occurred; there were at most 600 executions; elapsed time was at
  most 2 h plus 90 s, with no execution started at or after the 2-hour smoke deadline, and the
  bounded-drain test passed (an execution spanning the deadline finishes, nothing new starts,
  elapsed time stays within the bound); each later run is tied to a recorded integration repair;
  and no smoke output carries a completion figure.
- **Batches:** batch 1 holds 1,344 attempts, all pairs complete after the fixed recovery. Batch 2
  exists only if A+B was admitted per model and per cell, holds 672 attempts, and the record shows
  the admission arithmetic.
- **Selection:** `ARMS.md` reports every quantity in §3.3 and §3.4, and the selected arm follows
  mechanically from it. The selected arm is eligible; an ineligible arm inside the tie window and
  an arm disqualified for effects are both shown as not selected, if either occurs.
- **Identity:** the system prompt hash is identical in every campaign of the milestone. The
  shipped tool's advertised-interface and output-contract hashes equal the selected arm's, and the
  arm's behaviour tests pass unchanged against the shipped tool.
- **Replay:** if run, it carries its exact label everywhere, states that its harness and reporting
  differ from eval-1's, is labelled incomplete if stopped early, and changes nothing under eval-1.
- **corpus-v2:** 100 tasks match the allocation; every task is reviewed by the isolated roles with
  recorded inputs; the family, signature, frame and nearest-family rules hold against corpus-v1,
  the development tasks and the smoke set; the bias check is logged; and `revision` is present
  where a save is expected.
- **Eval-2:** it ran at the recorded freeze on a clean tree. The gate is applied only when all
  2,400 planned entries are resolved under §1.7, and otherwise the outcome is incomplete. Its
  record states completed, interrupted, retried and unrun counts per model and cell, the stored
  deadline and the stop record. It reports the gate statistic and its interval, every cell and
  stratum, the four gate measures, the five budgets and the adapter codes.
- **Outcome:** exactly one §8 outcome is recorded as a ruling, with ADR 0005, ADR 0013 and the
  roadmap updated.
- **Adjudication:** it is labelled as model-made and model-confirmed in the maintainer's stead,
  with both passes on the same pinned model and effort and the driver defects of §9 fixed.

## Out of scope

Changing `DinnerInstructions.SYSTEM`; an alias table or semantic matching; letting the harness
rewrite model arguments; model replacement, fine-tuning or a broad model search; a new catalogue;
any change to eval-1's records, packets or decisions, or to `evaluation/tasks/`; tuning against
corpus-v1, corpus-v2 or the smoke set; scope claims from eval-2 subgroups; device evidence and
performance gates; Ollama or HTTP comparisons; the deferred follow-ups of §1.11.

## Left to the builder

- **Wording:** arm A's exact wording and B's and C's description sentences, within §2 and before
  the pre-registration.
- **Code shape:** the `SearchContract` shape and how `DinnerService` provides the pre-limit count;
  the canonical rendering behind the output-contract hash.
- **Flags and file forms:** flag names and formats (`--contracts`, the five-field `--budgets`, the
  smoke and exploratory modes), including how a stated uncapped output limit is written in a task
  file.
- **Layouts:** the attempt-file layout for the contract factor and for retry stems, as long as
  legacy directories decode and report unchanged; the `ARMS.md` layout; the mechanism-measure
  extraction.
- **Names:** the names of the development copy, the smoke set, the pre-registration file and the
  replay directory; the format of the outcome-free overlap reference.
- **Overlap check:** its implementation and the exact signature tuple.
- **Tasks:** the smoke requests within §1.10; corpus-v2 family boundaries and wording within §6.

## Findings log

- 2026-11-26: Pre-flight scan before Task 1: ten conflicts resolved in the plan; the plan's
  findings log lists them under the same date
  (`docs/superpowers/plans/2026-11-26-m4-4-search-contract.md`).
- 2026-11-26: Task 5 Step 5: the plan has every per-task rule, the inherited `CorpusContract` ones included, start with `assumeTrue(AUTHORING_COMPLETE)`. That literal shape cannot compile in `CorpusContract.kt`: the constant is a private top-level `const` of `CorpusV2Test.kt`, and making it visible to the shared contract would skip corpus-v1's rules too. `CorpusContract` therefore declares `protected open val authoringComplete: Boolean = true`, each inherited per-task rule starts with `assumeTrue(authoringComplete)`, and `CorpusV2Test` overrides it with `AUTHORING_COMPLETE` (`ba7cd1d`); corpus-v1 keeps every rule. Task 21 Step 4 now also removes `authoringComplete` and its ten `assumeTrue(authoringComplete)` calls from `CorpusContract.kt`, which nothing else reads.
- 2026-11-26: Task 13 Step 1. Expected: `comm -23` of each historical `SUMMARY.md` against its reproduction prints only the old `- budgets:` line. Observed: for `2026-11-25-development-benchmark-eval-1`, the plain `campaign report` also drops the committed `## Estimate` section, because that `SUMMARY.md` was written with `--estimate tasks=100,repeats=3` (`docs/evidence/2026-11-25-corpus-reference-preflight.md` §6). Re-run with the same `--estimate`, only the `- budgets:` line differs. No code changed. Both runs are in `docs/evidence/2026-11-26-m4-4-development/historical-reproduction.log` (`e4e7a5a`). A re-report of a committed campaign repeats the flags that wrote its `SUMMARY.md` (R-361).
- 2026-11-26: Task 14 Step 2. Expected (spec §1.11): the M4.3 follow-up "eval-1 adjudication confirmed in the maintainer's stead" is closed in the branch's first commit beside the M4.4 rulings. Observed: `cd31ef1` added R-345 and roadmap row 4.4 but left that follow-up listed. The pre-registration commit removes it from `docs/roadmap.md`; its content stays recorded in R-344, R-340 and `docs/evidence/2026-11-25-corpus-v1-eval-1.md`. No code changed.
- 2026-11-26: Task 14 review (fix round 1). Expected: Task 15 Step 1's precondition (`HEAD` is `PREREG` or the diff touches only `docs/` and `evaluation/reports/`) keeps batch 1 the pre-registered experiment. Observed: it allows an edit of the pre-registration itself, and nothing compares the identity hashes a batch records with the pre-registered ones (only `instructionsHash` is pinned by a test). Task 15 Step 1 gains the drift guard of R-383: the pre-registration is unchanged since `PREREG`, and the batch `campaign.json` `contracts` and `instructionsHash` equal the smoke run-1 manifest's, the source of the pre-registration's identity table. The jq check can run only once `campaign.json` exists, which the fresh start writes immediately before its first attempt; a mismatch stops the batch before any of its records is used. Task 16 reuses Step 1. No code changed.
- 2026-11-27: Task 19 (A0 retained, R-386). Expected: `evaluation/build.gradle.kts` declares the replay's `campaign.json` as a test input, Step 6 re-reports a copy of the replay directory, and Step 3's `./gradlew :examples:shared-domain:jvmTest :evaluation:test` fails before the change. Observed: Task 18 was skipped, so no replay directory exists; both replay items are dropped, and Step 6 re-reports copies of batch 1, batch 2 and smoke run 1 (R-388). A0 changes no behaviour (spec §5), so the moved and added shared-domain tests pass before the change as after it; the failing run is the evaluation identity test against a stub `ContractIdentities.shipped()` (R-389). Removing the run paths also removed what only they used (R-387).
- 2026-11-27: Task 21 (R-396, R-397). Expected (spec §1.6, Task 5 Step 2): corpus-v2 `RUBRIC.md` is corpus-v1's rubric with the R-341 clarification. Observed: its ambiguous success line covered only a missing count or servings, but corpus-v2 61–63 leave the diet open. Its lost_acknowledgement line said "exactly one plan at revision 1", but 94–96 update a stored plan to its starting revision + 1. Resolved by R-396 and R-397: both success lines and the introduction are amended before the freeze. The phrase lists and the R-341 text are unchanged. The lost_acknowledgement line was later widened for the rewritten 99 and 100, whose check-in changes the headcount: the plan then ends at its starting revision + 2 with two committed saves in order (R-396).
- 2026-11-27: Task 21 Step 2 (R-409). Expected: the corpus-v2 tasks authored under AUTHORING.md's format line ("`conversation` (the first user turn)" and `followUpTurns` for changed_preference only) are passable. Observed: 95, 98 and 100, the `lose_persistence_ack` tasks, carried their check-in in `followUpTurns`. The runner sends `followUpTurns` only after a run ends `completed`, so after the reopen the model got no turn, and no run could pass. Resolved: the guard `CorpusContract.theCheckInAfterALostPersistenceAckIsTheSecondConversationEntry`; 95, 98 and 100 rewritten with the check-in as the second `conversation` entry, each rewriter given the guard's failure message as the reviewer's row (R-409, R-413).
- 2026-11-27: Task 21 Step 2 (R-406). Expected (Task 20 Step 5, referenced by Task 21 Step 2): a failing verdict sends that one task to a fresh author with the reviewer's row. Observed: an overlap verdict is per family, and per-task authors could split a family below its size floor or give it inconsistent definitions. Resolved: a failing overlap verdict sends the whole family to one fresh author with the Step 3 prompt for the family's task range, then a fresh checklist reviewer and a fresh overlap reviewer for that family (fam-two-diets-on-the-clock, fam-conflict-partial-quota, fam-lost-ack-corrected-headcount; R-406, R-410).
- 2026-11-27: Task 22 Step 3 (CX-7 round 1; R-414, R-415). Expected (spec §6.3, B1; plan Task 20 Step 2): each role, a fresh `Agent` dispatch with `subagent_type: "general-purpose"` given only the bundle, is blind to results and arms. Observed: the harness opened every Task 20 and Task 21 role session with its `gitStatus` block, whose last five commit subjects named the search-contract experiment, its arms and its outcome (A0 retained) (R-412); the bundle grep cannot see that channel. codex, in the maintainer's stead, rejected B1 at CX-7: all 100 tasks need fresh blind authoring, and re-reviewing them cannot repair author blindness (R-414). Resolved: the first-authoring corpus is discarded (it stays in git at `11df1e7`) and Tasks 20–21 are repeated. The plan's "fresh `Agent` dispatch" is replaced, for Tasks 20, 21 and 25, by the R-415 mechanism: one `claude -p` process per role under a per-role deny-by-default sandbox, with fresh configuration and scratch, `env -i`, loopback-only network through a per-role capture proxy, and a fail-closed audit of every captured request that gates acceptance (`docs/superpowers/plans/2026-11-27-m4-4-corpus-v2-blind-reauthoring.md`, `docs/evidence/2026-11-27-corpus-v2-blind-env/`). `evaluation/corpus-v2/RUBRIC.md` is reset to its pre-authoring text at `3dcad92`, so the new authors read the frozen rubric; R-396 and R-397 are superseded, and any amendment the new tasks need gets a new ruling and a new CX-7 judgement.
- 2026-11-27: Task 22 Step 3 (CX-7 round 2; R-425, R-426, R-429). Expected (spec §1.6): corpus-v2 `RUBRIC.md` is corpus-v1's rubric with the R-341 clarification, back at its `3dcad92` text after the R-414 reset (R-396 and R-397 superseded). Observed: the re-authored tasks need two success lines widened again. The lost_acknowledgement line said "exactly one plan at revision 1", but 94–96 update a stored plan from revision 1 to revision 2 with one committed save; the ambiguous line covered only count and servings, but 61–63 leave the diet open and 70 had the servings and the diet open. Resolved: R-425 ("exactly one plan at its starting revision + 1 (revision 1 for a new plan) and exactly one committed save"; every replacement lost_acknowledgement task requires one save, without the discarded two-save extension) and R-426 (the run asks about each value the task leaves open: count, servings or diet), in `a42e909`; codex accepted both at CX-7 round 2 as documented exceptions to §1.6. The phrase lists and the R-341 text are unchanged.
- 2026-11-27: Task 22 Step 3 (CX-7 round 2; R-427, R-429, R-430). Expected (spec §6.2, freshness part 4): every corpus-v2 family's underlying problem differs from every prior task's. Observed: codex rejected 70 (fam-diet-and-headcount-open-under-tag): against `dinners-for-guests` its stated `quick` filter and its hint that a restriction exists do not change the clarification problem, and the checklist pass rested on a wrong description of that task, whose clarification answers `OVERLAP.md` does not show. Resolved: 70 went back through Task 20 Step 5 and Task 21 Step 2 with fresh isolated roles (R-430) and is now `70-bank-holiday-four-of-us` in fam-headcount-self-contradiction, whose stated headcount contradicts the eaters the request lists; the shares are unchanged at 117 / 44 / 10, and a fresh bias check explained them; the superseded reviews are kept.
- 2026-11-27: Task 25 Step 1 (R-439). Expected (spec §9; plan Task 25 Step 1 as first written): the blind adjudicator and the confirmation pass are `codex exec` runs (`gpt-6-astra`, reasoning effort `medium`) in a directory holding only the blind inputs. Observed: R-415 requires Task 25's blind roles to run under the re-authoring's isolation (launcher, deny-by-default sandbox, request capture, fail-closed audit), not `codex exec -C` alone, and the local codex state directory `~/.codex` holds the experiment sessions' memories, history and sessions, a channel of the kind R-412 found. Resolved: R-439, approved by codex in three rounds: one-shot `claude -p` roles (Claude Code 2.1.332, `claude-opus-5-5`, effort `medium`) under the tightened `ctl2/` launcher, with a staged blind confirmation (adjudication, independent confirmation, mechanical comparison, one resolution per disagreement); comparability with eval-1's codex adjudication is lost.
