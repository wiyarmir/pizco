# corpus-v2

The fresh held-out evaluation corpus of milestone 4.4: 100 dinner-planning tasks, one JSON file
per task (`<nnn>-<slug>.json`) in this directory, graded by their `acceptable` blocks against the
catalogue `recipes-v1`, for the campaign `eval-2`. This file is the corpus record: the allocation,
the clarification limits, the family and freshness rules, the review log, the overlap review and
the freezing commit. The allocation was committed before any experiment of the milestone and
before any task was written; `CorpusV2Test` asserts the corpus matches it. A task edit after the
freeze is a new corpus version, never an in-place change.

## Allocation

Everyday 60, challenge 40, 100 in total, as corpus-v1. The stratum is derived from the category.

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

Every task of a category pins `clarification.maxInteractions` to the value below, as corpus-v1.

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
asserted by `CorpusV2Test`:

- at most 4 tasks per family;
- at least 35 families overall;
- at least 3 families per category;
- a family never spans two categories.

## Budgets

Every corpus task states all five budgets, identical for both models and equal to M4.4's (spec
§1.2):

| budget | value |
|---|---:|
| maxTurns | 13 |
| maxToolCalls | 12 |
| wallDeadlineMillis | 90000 |
| maxRepairs | 1 |
| maxOutputTokens | uncapped |

## Fresh families

A corpus-v2 family is fresh when its underlying problem differs substantively from that of every
prior task and family. The prior sets are corpus-v1 (100 tasks, 37 families), the 20 task files of
`evaluation/tasks/` (the 14 development tasks and the six legacy held-out tasks) and the smoke set.
A changed count, serving value, plan id or other identifier alone does not create a new family.
Freshness is established in four parts; the first two are necessary, and only the fourth
establishes it:

1. **Family ids** are disjoint from corpus-v1's (`CorpusV2Test`).
2. **Constraint signature:** no corpus-v2 task shares its tuple of category, tag set, exclusion
   set, prep ceiling, count, servings, initial-plan shape, follow-up change, save policy and fault
   with any prior task (`CorpusV2Test`). The prior sets' constraint metadata is
   `PRIOR-CONSTRAINTS.json`, written from their request text alone.
3. **Sentence frames:** no request shares a sentence frame with another corpus-v2 task, with
   corpus-v1's 100 requests, with the 20 task files or with the smoke requests (`CorpusV2Test`),
   under R-332's skeleton ruling.
4. **Nearest-family review, semantic.** For each corpus-v2 family the overlap review names the
   nearest prior family or task in each of the three prior sets and states in a sentence why the
   underlying problem differs: which constraint interaction or conversational shape is new, not
   which number changed. A family whose justification reduces to a parameter change fails review.

`OVERLAP.md` is the outcome-free reference of the prior tasks: per prior task its family and the
family's definition, its constraint signature and its request text, and nothing a run produced.

## Catalogue caveats

Carried over from corpus-v1: `turkey-meatballs` is tagged `dairy_free` but lists parmesan, and a
request that states a dairy intolerance in words also excludes `cheese` (R-333).

## Generation

`./gradlew :evaluation:test --tests '*OverlapReferenceGenerator*' -Doverlap.generate=true`, run on
2026-11-26 on `28999a6` with this commit's `PRIOR-CONSTRAINTS.json`, wrote `OVERLAP.md` over
corpus-v1 and the 20 files of `evaluation/tasks/` (no smoke set exists yet) and printed the
corpus-v1 word shares below.

## Request word shares

The share of requests (every first-turn and follow-up user turn) that contain a canonical tag word
and the share that contain a `recipes-v1` title word, computed by `Overlap.wordShares` (title
function words excluded, R-346). A large shift between the corpora is explained in the review log
or the tasks are revisited.

| corpus | requests | with a tag word | with a title word |
|---|---:|---:|---:|
| corpus-v1 | 113 | 63 | 27 |
| corpus-v2 | (computed at the freeze) | (computed at the freeze) | (computed at the freeze) |

## Prior constraint metadata

`PRIOR-CONSTRAINTS.json` holds one `RequestConstraints` entry per corpus-v1 task (`corpus-v1/<id>`)
and per file of `evaluation/tasks/` (`tasks/<id>`), written from the request text
(`conversation`, `followUpTurns`) only, never from `expected` or `acceptable`. Conventions: a tag
is recorded when the request names it or an unambiguous synonym (veggie, plant-based, fast, hot,
off dairy); an exclusion only when the request names an ingredient or group, even where a stated
diet implies it ("red meat" is `ground beef` and `pork`); `maxPrepMinutes` is the minute figure the
request names as a ceiling; `count` is the number of dinners asked for, or of dishes named;
`servings` is the last headcount the first turn states; a changed-preference task records its first
turn's values and names in `followUpChange` the fields its follow-up turn changes. A fresh reviewer
checks every entry against its request text alone; a failed entry is corrected and re-reviewed,
and both rows are kept.

| entry | verdict | note |
|---|---|---|

## Review log

Each task is reviewed against the checklist of `AUTHORING.md` by a reviewer that did not author
it. `exposure` records the inputs its author and reviewer had; `bias check` is the reviewer's
answer to the bias question of `AUTHORING.md`. A task that fails review is rewritten and
re-reviewed; the log keeps both entries.

| task | author | reviewer | exposure | bias check | verdict | note |
|---|---|---|---|---|---|---|

## Overlap review

An independent overlap reviewer names, per corpus-v2 family, the nearest prior family or task in
each prior set and why the underlying problem differs.

| family | nearest corpus-v1 | nearest development | nearest smoke | why the problem differs | verdict |
|---|---|---|---|---|---|

Freezing commit: (not yet frozen)
