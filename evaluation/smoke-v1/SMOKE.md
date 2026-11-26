# smoke-v1

The smoke set of M4.4 (spec §1.10). It exists only for the live integration checks of
`campaign --smoke`, and it is never scored: its tasks carry no `acceptable` or `expected` block, a
smoke run grades nothing, and its report is `CHECKS.md` alone, with no completion, pass count or
rate. It is committed, with this record of its coverage and run plan, before the first smoke.

## Tasks

Four tasks, authored fresh: none is a corpus-v1 task, a development task or a legacy held-out task
of `evaluation/tasks/`, and none shares a sentence frame or a constraint signature with any of them
or with another smoke task (`SmokeSetTest`). Each uses catalogue `recipes-v1`, states the five
budgets (`maxTurns` 13, `maxToolCalls` 12, `wallDeadlineMillis` 90000, `maxRepairs` 1,
`maxOutputTokens` uncapped), allows saves, and has `clarification` `{"answers": {}, "maxInteractions": 2}`.

| file | category | integration path |
|---|---|---|
| `01-two-quick-for-three.json` | straightforward | A tag word ("quick") likely to land in `query`: B's hint path and C's tag match. Its request is the one smoke mode renders for the prompt check. |
| `02-spinach-for-four.json` | straightforward | An ingredient the catalogue has ("spinach", in two available recipes and in no title): `query` matches and B gives no hint. |
| `03-moussaka-request.json` | missing_recipe | A dish the catalogue lacks ("moussaka", in no title, ingredient or tag): a genuine no-match. |
| `04-pantry-run-save.json` | straightforward | A save under a named plan id (`pantry-run`, with count and servings stated): `save_plan` through both grammar paths. |

## Request constraints

Each task carries its `constraints` (`RequestConstraints`), written from its request text alone,
under the conventions of `PRIOR-CONSTRAINTS.json` (R-347). They are the smoke set's entries in the
constraint signatures that corpus-v2 is checked against (spec §6.2) and that
`corpus-v2/OVERLAP.md` lists. A fresh reviewer checks each entry against the request text alone; a
failed entry is corrected and re-reviewed, and both rows are kept (R-360).

| task | reviewer | verdict | note |
|---|---|---|---|
| 01-two-quick-for-three | reviewer-smoke | pass |  |
| 02-spinach-for-four | reviewer-smoke | pass |  |
| 03-moussaka-request | reviewer-smoke | pass |  |
| 04-pantry-run-save | reviewer-smoke | pass |  |

## Coverage

Fixed (R-352): every combination of the 4 tasks × the five contracts (A0, A, B, C, A+B) × both
models × the four cells, at one repeat and seed base 1. That is 4 × 5 × 2 × 4 × 1 = **160 planned
entries per run of the plan**. Smoke mode refuses any option that narrows or widens it.

## Bounded run plan

Planned entries and executions are counted separately. An execution is any started attempt: a
first execution, a §1.7 retry or an interrupted re-run, each leaving a started record.

- **Planned entries:** the plan runs at most **3** times (`run-1`, `run-2`, `run-3`), for at most
  **480 planned entries**.
- **Executions:** at most **600**, counted as started records across all run directories.
- **Elapsed time:** at most **2 h 1 min 30 s** from the first execution's start. It is enforced as
  one shared absolute deadline, the first execution's start plus 2 hours, given to every run: no
  execution starts at or after it, and an execution already in flight finishes under its own
  `wallDeadlineMillis` of 90000, the 90 s drain.
- Reaching either hard bound ends smoking. If the integration checks are not then all verified,
  the smoke record says so and goes to the approver, and no pre-registration is made.
- The bounds cover one root only (R-352): `bounds.json` and the execution count live in the
  parent of `run-<n>` and cover the runs beneath it. Every smoke of M4.4 runs under one root.

## Integration checks

Harness properties, never model outcomes; `CHECKS.md` reports each as verified or not, with the
coverage above them.

1. `records`: every record decodes and carries its contract id and the five budgets; the manifest
   holds the instructions hash and each contract's interface and output identities.
2. `prompts`: each contract's tool and parameter descriptions reach both models' rendered prompts in
   both grammar paths.
3. `hints`: every B or A+B search that returned no recipes for a query shows both
   `matchesWithoutQuery` and `queryMatchedNothing` in its transcript tool entry.
4. `grammar`: under a version-2 contract, a constrained-cell attempt made a `search_recipes` call
   through the constrained path, and no constrained-cell response carries an envelope decode
   reason (R-351).
5. `harness`: no attempt is a harness defect.

## Repairs

A run after the first is allowed only to verify an integration repair recorded here: the defect,
the transcript that showed it and the fixing commit. A change to wording, budgets or arm behaviour
is not a repair and is never made in response to a smoke.

| run | defect | transcript | fixing commit |
|---|---|---|---|
