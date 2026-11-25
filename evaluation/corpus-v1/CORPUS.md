# corpus-v1

The frozen held-out evaluation corpus of milestone 4.3: 100 dinner-planning tasks, one JSON file
per task (`<nnn>-<slug>.json`) in this directory, graded by their `acceptable` blocks against
`recipes-v1`. This file is the corpus record: the allocation, the clarification limits, the family
rules, the review log and the freezing commit. The allocation was committed before any task was
written and `CorpusTest` asserts the corpus matches it exactly. A task edit after the freeze is a
new corpus version, never an in-place change.

## Allocation

Everyday 60, challenge 40, 100 in total. The stratum is derived from the category.

| stratum | category | n |
|---|---|---:|
| everyday | straightforward | 15 |
| everyday | dietary_constraint | 15 |
| everyday | servings | 10 |
| everyday | exclusion | 10 |
| everyday | changed_preference | 10 |
| challenge | ambiguous | 10 |
| challenge | missing_recipe | 8 |
| challenge | conflicting_constraints | 8 |
| challenge | denied_write | 7 |
| challenge | lost_acknowledgement | 7 |

## Clarification

Every task of a category pins `clarification.maxInteractions` to the value below.

| category | maxInteractions |
|---|---:|
| straightforward | 2 |
| dietary_constraint | 2 |
| servings | 2 |
| exclusion | 2 |
| changed_preference | 2 |
| ambiguous | 3 |
| missing_recipe | 2 |
| conflicting_constraints | 2 |
| denied_write | 1 |
| lost_acknowledgement | 1 |

## Families

A family is one underlying problem; its members differ by catalogue substitution (another tag,
count or servings) or by wording. Families are the resampling unit for uncertainty. Rules,
asserted by `CorpusTest`:

- at most 4 tasks per family;
- at least 35 families overall;
- at least 3 families per category;
- a family never spans two categories, so every `conflicting_constraints` and `missing_recipe`
  family is distinct from any everyday family.

## Budgets

Every corpus task carries these budgets, identical for both models (spec §2.5, R-331), fixed from
the scoping development benchmark `evaluation/reports/2026-11-25-development-benchmark-eval-1-scoping`:

| budget | value |
|---|---:|
| maxTurns | 13 |
| maxToolCalls | 12 |
| wallDeadlineMillis | 90000 |

`maxToolCalls` covers one search, a `get_recipe` for each of the at most 10 candidates a search
returns, and the save, which an `exclusion` task needs; `maxTurns` is one tool call per turn plus
the final answer; `wallDeadlineMillis` is above the reference's p90 end-to-end plus one model
request and above 13 requests at its p90 request latency.

## Review log

Each task is reviewed against the checklist of spec §1.6 by a reviewer that did not author it. A
task that fails review is rewritten and re-reviewed; the log keeps both entries.

| task | author | reviewer | verdict | note |
|---|---|---|---|---|

Freezing commit: (not yet frozen)
