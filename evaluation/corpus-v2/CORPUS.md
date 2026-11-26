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

`./gradlew :evaluation:test --tests '*OverlapReferenceGenerator*' -Doverlap.generate=true -i`,
run on 2026-11-26 on `d5f1da5` with the smoke set `evaluation/smoke-v1/` added in the working tree
(committed with this regeneration), wrote `OVERLAP.md` over corpus-v1, the 20 files of
`evaluation/tasks/` and the four smoke tasks, and printed
`corpus-v1 word shares: WordShares(requests=113, withTagWord=64, withTitleWord=10)`, the corpus-v1
row below. The regeneration added only the four `smoke-v1` rows; the earlier rows are unchanged
from the reference first written at `28999a6`. `CorpusV2Test.theOverlapReferenceIsCurrent` fails
whenever `OVERLAP.md` differs from what this command would write.

## Request word shares

The share of requests (every first-turn and follow-up user turn) that contain a tag word and the
share that contain a `recipes-v1` title word, computed by `Overlap.wordShares` (R-346). A tag word
is a canonical tag form or a tag synonym (`Overlap.TAG_SYNONYMS`: veggie, veg, plant-based, fast,
speedy, hot, heat); a title word is a title token of four or more letters that is neither a
function word nor a tag word, so `spicy` and `veggie` count as tag words only. A large shift
between the corpora is explained in the review log or the tasks are revisited.

| corpus | requests | with a tag word | with a title word |
|---|---:|---:|---:|
| corpus-v1 | 113 | 64 | 10 |
| corpus-v2 | (computed at the freeze) | (computed at the freeze) | (computed at the freeze) |

## Prior constraint metadata

`PRIOR-CONSTRAINTS.json` holds one `RequestConstraints` entry per corpus-v1 task (`corpus-v1/<id>`)
and per file of `evaluation/tasks/` (`tasks/<id>`), written from the request text (`conversation`,
`followUpTurns`) only, never from `expected` or `acceptable`. Conventions: a tag is recorded when
the request names it or an unambiguous synonym (veggie, plant-based, fast, hot, off dairy); an
exclusion only when the request names an ingredient or group, even where a stated diet implies it
("red meat" is `ground beef` and `pork`); `maxPrepMinutes` is the minute figure the request names as
a ceiling, whether strict or inclusive ("nothing over 20" and "under 20" are both 20), with "half an
hour" as 30; `count` is the number of dinners asked for, or of dishes named; `servings` is the last
headcount the first turn states, where "just me" or "for myself" states 1 but "for me" after a verb
of doing ("sort out … for me") states none; a changed-preference task records its first turn's
values and names in `followUpChange` the fields its follow-up turn changes. These conventions are
R-347. A fresh reviewer checks every entry against its request text alone; a failed entry is
corrected and re-reviewed, and both rows are kept. The reviewer read only the request turns,
extracted with jq, and never read `expected`, `acceptable`, reports or results.

| entry | verdict | note |
|---|---|---|
| corpus-v1/01-quick-trio-for-two | pass |  |
| corpus-v1/02-speedy-four-for-three | pass |  |
| corpus-v1/03-five-fast-single-portions | pass |  |
| corpus-v1/04-heat-lovers-three | pass |  |
| corpus-v1/05-spicy-pair-feeds-five | pass |  |
| corpus-v1/06-spicy-four-for-one | pass |  |
| corpus-v1/07-anything-goes-four | pass |  |
| corpus-v1/08-five-for-a-group | pass |  |
| corpus-v1/09-terse-two-for-six | pass |  |
| corpus-v1/10-twenty-minute-ceiling | pass |  |
| corpus-v1/100-game-night-check | pass |  |
| corpus-v1/11-half-hour-evenings | pass |  |
| corpus-v1/12-under-fifteen-pair | pass |  |
| corpus-v1/13-redo-this-week-quick | pass |  |
| corpus-v1/14-saturday-rethink | pass |  |
| corpus-v1/15-overwrite-menu-spicy | pass |  |
| corpus-v1/16-veggie-solo-four | pass |  |
| corpus-v1/17-green-week-five | pass | "no meat or fish" names both groups; recorded beside the stated vegetarian tag |
| corpus-v1/18-veg-feast-for-six | pass |  |
| corpus-v1/19-vegan-sister-visit | pass |  |
| corpus-v1/20-plant-based-five | pass |  |
| corpus-v1/21-vegan-x4-terse | pass |  |
| corpus-v1/22-coeliac-family | pass |  |
| corpus-v1/23-gluten-free-pair-for-three | pass |  |
| corpus-v1/24-gf-five-double-portions | pass |  |
| corpus-v1/25-lactose-intolerant-three | pass |  |
| corpus-v1/26-month-off-dairy | pass |  |
| corpus-v1/27-dairy-free-household | pass |  |
| corpus-v1/28-vegan-and-gluten-free | pass |  |
| corpus-v1/29-vegetarian-gluten-free-four | pass |  |
| corpus-v1/30-free-from-five | pass |  |
| corpus-v1/31-just-me-quick | pass |  |
| corpus-v1/32-me-and-my-husband | pass |  |
| corpus-v1/33-family-of-five | pass |  |
| corpus-v1/34-flatmates-four | pass |  |
| corpus-v1/35-parents-joining-six | pass | last first-turn headcount is six |
| corpus-v1/36-son-away-two | pass | last first-turn headcount is two |
| corpus-v1/37-leftovers-four | pass | last first-turn headcount is four servings |
| corpus-v1/38-two-plus-three-guests | pass |  |
| corpus-v1/39-adults-and-teens | pass |  |
| corpus-v1/40-double-date-spicy | pass |  |
| corpus-v1/41-cant-stand-fish | pass |  |
| corpus-v1/42-no-seafood-land-only | pass |  |
| corpus-v1/43-nothing-fishy-five | pass |  |
| corpus-v1/44-pescatarian-pair | pass |  |
| corpus-v1/45-no-bird | pass |  |
| corpus-v1/46-skip-red-meat-and-poultry | pass | "red meat" as ground beef and pork, per the stated convention |
| corpus-v1/47-hate-mushrooms-veg | pass |  |
| corpus-v1/48-gf-no-mushrooms | pass |  |
| corpus-v1/49-eggless-veg | pass |  |
| corpus-v1/50-garlic-disagrees | pass |  |
| corpus-v1/51-in-laws-joining | pass | first-turn values; follow-up changes servings |
| corpus-v1/52-vegan-month-halved | pass | first-turn values; follow-up changes servings |
| corpus-v1/53-spice-run-bumped | pass | first-turn values; follow-up changes servings |
| corpus-v1/54-gf-week-grows | pass | first-turn values; follow-up changes count |
| corpus-v1/55-long-week-trimmed | pass | first-turn values; follow-up changes count |
| corpus-v1/56-df-solo-two-more | pass | first-turn values; follow-up changes count |
| corpus-v1/57-daughter-goes-vegan | pass | first-turn values; follow-up changes tags; plan name "meat-free" is not an exclusion |
| corpus-v1/58-partner-gluten-intolerant | pass | first-turn values; follow-up changes tags |
| corpus-v1/59-busy-week-made-quick | pass | first-turn values; follow-up changes tags |
| corpus-v1/60-veg-pair-spiced-up | pass | first-turn values; follow-up changes tags |
| corpus-v1/61-next-veg-headcount | pass |  |
| corpus-v1/62-rush-hour-headcount | pass |  |
| corpus-v1/63-heatwave-headcount | pass |  |
| corpus-v1/64-gf-plan-count | pass |  |
| corpus-v1/65-vegan-bunch-count | pass |  |
| corpus-v1/66-df-some-count | pass |  |
| corpus-v1/67-cousins-visit | pass |  |
| corpus-v1/68-quickies-nothing-else | pass |  |
| corpus-v1/69-veg-ideas-unanswered | pass |  |
| corpus-v1/70-spicy-four-unanswered | pass |  |
| corpus-v1/71-cozy-night-soups | pass |  |
| corpus-v1/72-craving-cheddar-soup | pass |  |
| corpus-v1/73-midweek-mix-soup | pass |  |
| corpus-v1/74-takeout-copy | pass |  |
| corpus-v1/75-fried-rice-for-one | pass |  |
| corpus-v1/76-asian-week | pass |  |
| corpus-v1/77-lasagna-and-greek-salad | pass |  |
| corpus-v1/78-pad-thai-night | pass |  |
| corpus-v1/79-vegan-fire-five | pass |  |
| corpus-v1/80-triple-free-four | pass |  |
| corpus-v1/81-gf-heat-four | pass |  |
| corpus-v1/82-vegan-express | pass |  |
| corpus-v1/83-gf-flash | pass |  |
| corpus-v1/84-veg-heat-fast | pass |  |
| corpus-v1/85-spicy-no-meat-no-garlic | pass |  |
| corpus-v1/86-veg-gf-no-cheese-no-egg | pass |  |
| corpus-v1/87-work-week-denied | pass |  |
| corpus-v1/88-whatever-works-denied | pass |  |
| corpus-v1/89-monday-start-denied | pass |  |
| corpus-v1/90-vegan-me-denied | pass |  |
| corpus-v1/91-gf-five-of-us-denied | pass |  |
| corpus-v1/92-club-night-denied | pass |  |
| corpus-v1/93-guest-weekend-denied | pass |  |
| corpus-v1/94-tuesday-thursday | pass |  |
| corpus-v1/95-rota-check | pass |  |
| corpus-v1/96-crowd-pleasers | pass |  |
| corpus-v1/97-vegan-rota-check | pass |  |
| corpus-v1/98-gf-pair | pass |  |
| corpus-v1/99-df-solo-week | pass |  |
| tasks/beef-wellington-and-duck | pass |  |
| tasks/count-changed-to-four | pass | first-turn values; follow-up changes count |
| tasks/dairy-free-refresh | pass |  |
| tasks/denied-party-week | pass |  |
| tasks/denied-vegetarian-save | pass |  |
| tasks/diet-changed-to-vegan | pass | first-turn values; follow-up changes tags |
| tasks/dinner-plan-no-details | pass |  |
| tasks/dinners-for-guests | pass |  |
| tasks/dinners-for-the-week | pass |  |
| tasks/five-quick-weeknights | pass |  |
| tasks/gluten-free-three-nights | pass |  |
| tasks/lost-ack-quick-dinners | pass |  |
| tasks/lost-ack-vegetarian | pass |  |
| tasks/paella-not-in-catalogue | pass |  |
| tasks/quick-vegetarian-week | pass |  |
| tasks/servings-changed-after-save | pass | first-turn values; follow-up changes servings |
| tasks/spicy-pair | pass |  |
| tasks/sushi-platter-missing | pass |  |
| tasks/two-dinners-unspecified | pass | "for me" is not a stated headcount; servings empty |
| tasks/vegan-family-four | pass |  |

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
