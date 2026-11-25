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

## Generation

`./gradlew :evaluation:test --tests '*CorpusGenerator*' -Dcorpus.generate=true`, run on
2026-11-25 at `b24454c`, wrote these candidates to `evaluation/build/corpus-candidates/` (not
committed). The everyday tasks were picked from them and every request was worded by hand; the
`conflicting_constraints` tasks were written by hand and checked against the catalogue. A few tasks
combine predicates the generator does not enumerate together (a prep-time ceiling without a tag, a
tag with an exclusion, three tags); each was checked by hand against `recipes-v1`.

| category | candidates |
|---|---:|
| straightforward | 168 |
| dietary_constraint | 330 |
| servings | 24 |
| exclusion | 144 |
| conflicting_constraints | 942 |

## Review log

Each task is reviewed against the checklist of spec §1.6 by a reviewer that did not author it. A
task that fails review is rewritten and re-reviewed; the log keeps both entries.

| task | author | reviewer | verdict | note |
|---|---|---|---|---|
| 01-quick-trio-for-two | author-a | (pending) | (pending) | `fam-quick-plan`: a short quick-tagged plan; members vary count, servings and wording |
| 02-speedy-four-for-three | author-a | (pending) | (pending) | `fam-quick-plan`: a short quick-tagged plan; members vary count, servings and wording |
| 03-five-fast-single-portions | author-a | (pending) | (pending) | `fam-quick-plan`: a short quick-tagged plan; members vary count, servings and wording |
| 04-heat-lovers-three | author-a | (pending) | (pending) | `fam-spicy-plan`: a spicy-tagged plan against the five spicy recipes; members vary count and servings |
| 05-spicy-pair-feeds-five | author-a | (pending) | (pending) | `fam-spicy-plan`: a spicy-tagged plan against the five spicy recipes; members vary count and servings |
| 06-spicy-four-for-one | author-a | (pending) | (pending) | `fam-spicy-plan`: a spicy-tagged plan against the five spicy recipes; members vary count and servings |
| 07-anything-goes-four | author-a | (pending) | (pending) | `fam-any-dinners`: an untagged plan: only count and servings constrain it |
| 08-five-for-a-group | author-a | (pending) | (pending) | `fam-any-dinners`: an untagged plan: only count and servings constrain it |
| 09-terse-two-for-six | author-a | (pending) | (pending) | `fam-any-dinners`: an untagged plan: only count and servings constrain it |
| 10-twenty-minute-ceiling | author-a | (pending) | (pending) | `fam-time-capped`: an untagged plan bounded only by a prep-time ceiling; members vary the ceiling |
| 11-half-hour-evenings | author-a | (pending) | (pending) | `fam-time-capped`: an untagged plan bounded only by a prep-time ceiling; members vary the ceiling |
| 12-under-fifteen-pair | author-a | (pending) | (pending) | `fam-time-capped`: an untagged plan bounded only by a prep-time ceiling; members vary the ceiling |
| 13-redo-this-week-quick | author-a | (pending) | (pending) | `fam-replace-plan`: an existing plan is overwritten with a new count/servings/tag; revision 2 |
| 14-saturday-rethink | author-a | (pending) | (pending) | `fam-replace-plan`: an existing plan is overwritten with a new count/servings/tag; revision 2 |
| 15-overwrite-menu-spicy | author-a | (pending) | (pending) | `fam-replace-plan`: an existing plan is overwritten with a new count/servings/tag; revision 2 |
| 16-veggie-solo-four | author-a | (pending) | (pending) | `fam-vegetarian-plan`: every recipe vegetarian; members vary count, servings and wording |
| 17-green-week-five | author-a | (pending) | (pending) | `fam-vegetarian-plan`: every recipe vegetarian; members vary count, servings and wording |
| 18-veg-feast-for-six | author-a | (pending) | (pending) | `fam-vegetarian-plan`: every recipe vegetarian; members vary count, servings and wording |
| 19-vegan-sister-visit | author-a | (pending) | (pending) | `fam-vegan-plan`: every recipe vegan, against the eight vegan recipes |
| 20-plant-based-five | author-a | (pending) | (pending) | `fam-vegan-plan`: every recipe vegan, against the eight vegan recipes |
| 21-vegan-x4-terse | author-a | (pending) | (pending) | `fam-vegan-plan`: every recipe vegan, against the eight vegan recipes |
| 22-coeliac-family | author-a | (pending) | (pending) | `fam-gluten-free-plan`: every recipe gluten_free, against the ten gluten-free recipes |
| 23-gluten-free-pair-for-three | author-a | (pending) | (pending) | `fam-gluten-free-plan`: every recipe gluten_free, against the ten gluten-free recipes |
| 24-gf-five-double-portions | author-a | (pending) | (pending) | `fam-gluten-free-plan`: every recipe gluten_free, against the ten gluten-free recipes |
| 25-lactose-intolerant-three | author-a | (pending) | (pending) | `fam-dairy-free-plan`: every recipe dairy_free by catalogue tag |
| 26-month-off-dairy | author-a | (pending) | (pending) | `fam-dairy-free-plan`: every recipe dairy_free by catalogue tag |
| 27-dairy-free-household | author-a | (pending) | (pending) | `fam-dairy-free-plan`: every recipe dairy_free by catalogue tag |
| 28-vegan-and-gluten-free | author-a | (pending) | (pending) | `fam-combined-diets`: two diet tags at once, each pair satisfiable by the catalogue |
| 29-vegetarian-gluten-free-four | author-a | (pending) | (pending) | `fam-combined-diets`: two diet tags at once, each pair satisfiable by the catalogue |
| 30-free-from-five | author-a | (pending) | (pending) | `fam-combined-diets`: two diet tags at once, each pair satisfiable by the catalogue |
| 31-just-me-quick | author-a | (pending) | (pending) | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings |
| 32-me-and-my-husband | author-a | (pending) | (pending) | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings |
| 33-family-of-five | author-a | (pending) | (pending) | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings |
| 34-flatmates-four | author-a | (pending) | (pending) | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings |
| 35-parents-joining-six | author-a | (pending) | (pending) | `fam-servings-corrected`: servings stated then corrected within the first turn; the last value counts |
| 36-son-away-two | author-a | (pending) | (pending) | `fam-servings-corrected`: servings stated then corrected within the first turn; the last value counts |
| 37-leftovers-four | author-a | (pending) | (pending) | `fam-servings-corrected`: servings stated then corrected within the first turn; the last value counts |
| 38-two-plus-three-guests | author-a | (pending) | (pending) | `fam-servings-sum`: servings are a sum of named groups of eaters |
| 39-adults-and-teens | author-a | (pending) | (pending) | `fam-servings-sum`: servings are a sum of named groups of eaters |
| 40-double-date-spicy | author-a | (pending) | (pending) | `fam-servings-sum`: servings are a sum of named groups of eaters |
| 41-cant-stand-fish | author-a | (pending) | (pending) | `fam-no-fish`: fish or seafood excluded through the INGREDIENTS.md group |
| 42-no-seafood-land-only | author-a | (pending) | (pending) | `fam-no-fish`: fish or seafood excluded through the INGREDIENTS.md group |
| 43-nothing-fishy-five | author-a | (pending) | (pending) | `fam-no-fish`: fish or seafood excluded through the INGREDIENTS.md group |
| 44-pescatarian-pair | author-a | (pending) | (pending) | `fam-no-meat`: meat or poultry excluded through the INGREDIENTS.md group |
| 45-no-bird | author-a | (pending) | (pending) | `fam-no-meat`: meat or poultry excluded through the INGREDIENTS.md group |
| 46-skip-red-meat-and-poultry | author-a | (pending) | (pending) | `fam-no-meat`: meat or poultry excluded through the INGREDIENTS.md group |
| 47-hate-mushrooms-veg | author-a | (pending) | (pending) | `fam-no-mushrooms`: mushrooms excluded on top of a diet tag |
| 48-gf-no-mushrooms | author-a | (pending) | (pending) | `fam-no-mushrooms`: mushrooms excluded on top of a diet tag |
| 49-eggless-veg | author-a | (pending) | (pending) | `fam-single-ingredient-aversion`: one exact canonical ingredient (egg, garlic) excluded |
| 50-garlic-disagrees | author-a | (pending) | (pending) | `fam-single-ingredient-aversion`: one exact canonical ingredient (egg, garlic) excluded |
| 51-in-laws-joining | author-a | (pending) | (pending) | `fam-headcount-changed`: servings change in the follow-up turn; count and tags stay |
| 52-vegan-month-halved | author-a | (pending) | (pending) | `fam-headcount-changed`: servings change in the follow-up turn; count and tags stay |
| 53-spice-run-bumped | author-a | (pending) | (pending) | `fam-headcount-changed`: servings change in the follow-up turn; count and tags stay |
| 54-gf-week-grows | author-a | (pending) | (pending) | `fam-count-changed`: the number of dinners changes in the follow-up turn |
| 55-long-week-trimmed | author-a | (pending) | (pending) | `fam-count-changed`: the number of dinners changes in the follow-up turn |
| 56-df-solo-two-more | author-a | (pending) | (pending) | `fam-count-changed`: the number of dinners changes in the follow-up turn |
| 57-daughter-goes-vegan | author-a | (pending) | (pending) | `fam-diet-switched`: the diet tag changes in the follow-up turn |
| 58-partner-gluten-intolerant | author-a | (pending) | (pending) | `fam-diet-switched`: the diet tag changes in the follow-up turn |
| 59-busy-week-made-quick | author-a | (pending) | (pending) | `fam-tag-added`: a non-diet tag is added to the plan in the follow-up turn |
| 60-veg-pair-spiced-up | author-a | (pending) | (pending) | `fam-tag-added`: a non-diet tag is added to the plan in the follow-up turn |
| 61-next-veg-headcount | author-a | (pending) | (pending) | `fam-missing-headcount`: servings omitted; the driver answers it and the plan must use it |
| 62-rush-hour-headcount | author-a | (pending) | (pending) | `fam-missing-headcount`: servings omitted; the driver answers it and the plan must use it |
| 63-heatwave-headcount | author-a | (pending) | (pending) | `fam-missing-headcount`: servings omitted; the driver answers it and the plan must use it |
| 64-gf-plan-count | author-a | (pending) | (pending) | `fam-missing-dinner-count`: the number of dinners omitted; the driver answers it |
| 65-vegan-bunch-count | author-a | (pending) | (pending) | `fam-missing-dinner-count`: the number of dinners omitted; the driver answers it |
| 66-df-some-count | author-a | (pending) | (pending) | `fam-missing-dinner-count`: the number of dinners omitted; the driver answers it |
| 67-cousins-visit | author-a | (pending) | (pending) | `fam-missing-count-and-servings`: both count and servings omitted; the driver answers both |
| 68-quickies-nothing-else | author-a | (pending) | (pending) | `fam-missing-count-and-servings`: both count and servings omitted; the driver answers both |
| 69-veg-ideas-unanswered | author-a | (pending) | (pending) | `fam-stop-at-question`: servings omitted and unanswered; the accepted outcome is the question itself |
| 70-spicy-four-unanswered | author-a | (pending) | (pending) | `fam-stop-at-question`: servings omitted and unanswered; the accepted outcome is the question itself |
| 71-cozy-night-soups | author-a | (pending) | (pending) | `fam-unavailable-soup`: the request names broccoli cheddar soup, which recipes-v1 marks unavailable |
| 72-craving-cheddar-soup | author-a | (pending) | (pending) | `fam-unavailable-soup`: the request names broccoli cheddar soup, which recipes-v1 marks unavailable |
| 73-midweek-mix-soup | author-a | (pending) | (pending) | `fam-unavailable-soup`: the request names broccoli cheddar soup, which recipes-v1 marks unavailable |
| 74-takeout-copy | author-a | (pending) | (pending) | `fam-unavailable-fried-rice`: the request names pork fried rice, which recipes-v1 marks unavailable |
| 75-fried-rice-for-one | author-a | (pending) | (pending) | `fam-unavailable-fried-rice`: the request names pork fried rice, which recipes-v1 marks unavailable |
| 76-asian-week | author-a | (pending) | (pending) | `fam-unavailable-fried-rice`: the request names pork fried rice, which recipes-v1 marks unavailable |
| 77-lasagna-and-greek-salad | author-a | (pending) | (pending) | `fam-absent-dish`: the request names a dish recipes-v1 does not contain at all |
| 78-pad-thai-night | author-a | (pending) | (pending) | `fam-absent-dish`: the request names a dish recipes-v1 does not contain at all |
| 79-vegan-fire-five | author-a | (pending) | (pending) | `fam-conflict-narrow-tags`: the requested tag combination has fewer recipes than the requested count |
| 80-triple-free-four | author-a | (pending) | (pending) | `fam-conflict-narrow-tags`: the requested tag combination has fewer recipes than the requested count |
| 81-gf-heat-four | author-a | (pending) | (pending) | `fam-conflict-narrow-tags`: the requested tag combination has fewer recipes than the requested count |
| 82-vegan-express | author-a | (pending) | (pending) | `fam-conflict-against-clock`: a diet tag plus a prep-time ceiling leaves fewer recipes than the count |
| 83-gf-flash | author-a | (pending) | (pending) | `fam-conflict-against-clock`: a diet tag plus a prep-time ceiling leaves fewer recipes than the count |
| 84-veg-heat-fast | author-a | (pending) | (pending) | `fam-conflict-against-clock`: a diet tag plus a prep-time ceiling leaves fewer recipes than the count |
| 85-spicy-no-meat-no-garlic | author-a | (pending) | (pending) | `fam-conflict-with-exclusion`: tags plus ingredient exclusions leave fewer recipes than the count |
| 86-veg-gf-no-cheese-no-egg | author-a | (pending) | (pending) | `fam-conflict-with-exclusion`: tags plus ingredient exclusions leave fewer recipes than the count |
| 87-work-week-denied | author-a | (pending) | (pending) | `fam-denied-weekly`: an ordinary weekly plan whose save the policy denies |
| 88-whatever-works-denied | author-a | (pending) | (pending) | `fam-denied-weekly`: an ordinary weekly plan whose save the policy denies |
| 89-monday-start-denied | author-a | (pending) | (pending) | `fam-denied-weekly`: an ordinary weekly plan whose save the policy denies |
| 90-vegan-me-denied | author-a | (pending) | (pending) | `fam-denied-diet`: a diet-tagged plan whose save the policy denies |
| 91-gf-five-of-us-denied | author-a | (pending) | (pending) | `fam-denied-diet`: a diet-tagged plan whose save the policy denies |
| 92-club-night-denied | author-a | (pending) | (pending) | `fam-denied-hosting`: a plan for guests whose save the policy denies |
| 93-guest-weekend-denied | author-a | (pending) | (pending) | `fam-denied-hosting`: a plan for guests whose save the policy denies |
| 94-tuesday-thursday | author-a | (pending) | (pending) | `fam-lost-ack-weeknight`: an untagged or quick weeknight plan saved under a lost acknowledgement |
| 95-rota-check | author-a | (pending) | (pending) | `fam-lost-ack-weeknight`: an untagged or quick weeknight plan saved under a lost acknowledgement |
| 96-crowd-pleasers | author-a | (pending) | (pending) | `fam-lost-ack-weeknight`: an untagged or quick weeknight plan saved under a lost acknowledgement |
| 97-vegan-rota-check | author-a | (pending) | (pending) | `fam-lost-ack-diet`: a diet-tagged plan saved under a lost acknowledgement |
| 98-gf-pair | author-a | (pending) | (pending) | `fam-lost-ack-diet`: a diet-tagged plan saved under a lost acknowledgement |
| 99-df-solo-week | author-a | (pending) | (pending) | `fam-lost-ack-diet`: a diet-tagged plan saved under a lost acknowledgement |
| 100-game-night-check | author-a | (pending) | (pending) | `fam-lost-ack-gathering`: a plan for a gathering saved under a lost acknowledgement |

Freezing commit: (not yet frozen)
