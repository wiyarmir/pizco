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
| 01-quick-trio-for-two | author-a | reviewer-b | pass | `fam-quick-plan`: a short quick-tagged plan; members vary count, servings and wording; review: 10 quick recipes for 3 |
| 02-speedy-four-for-three | author-a | reviewer-b | pass | `fam-quick-plan`: a short quick-tagged plan; members vary count, servings and wording; review: 10 quick for 4; casual register |
| 03-five-fast-single-portions | author-a | reviewer-b | pass | `fam-quick-plan`: a short quick-tagged plan; members vary count, servings and wording; review: 10 quick for 5 |
| 04-heat-lovers-three | author-a | reviewer-b | pass | `fam-spicy-plan`: a spicy-tagged plan against the five spicy recipes; members vary count and servings; review: 5 spicy for 3 |
| 05-spicy-pair-feeds-five | author-a | reviewer-b | pass | `fam-spicy-plan`: a spicy-tagged plan against the five spicy recipes; members vary count and servings; review: 5 spicy for 2; "put together ... and save them as" frame is close to 89, which carries the failure |
| 06-spicy-four-for-one | author-a | reviewer-b | pass | `fam-spicy-plan`: a spicy-tagged plan against the five spicy recipes; members vary count and servings; review: 5 spicy for 4 |
| 07-anything-goes-four | author-a | reviewer-b | pass | `fam-any-dinners`: an untagged plan: only count and servings constrain it; review: 22 available for 4 |
| 08-five-for-a-group | author-a | reviewer-b | fail | `fam-any-dinners`: an untagged plan: only count and servings constrain it; review: frame shared with dev task 08 ("[could you] sort [out] N dinners for <who> and save it/them <as> ID", same verb and clause order); reword without the sort ... and save structure |
| 09-terse-two-for-six | author-a | reviewer-b | pass | `fam-any-dinners`: an untagged plan: only count and servings constrain it; review: 22 available for 2; bare-core cluster (see cross-task) |
| 10-twenty-minute-ceiling | author-a | reviewer-b | pass | `fam-time-capped`: an untagged plan bounded only by a prep-time ceiling; members vary the ceiling; review: <=20 min: 10 recipes for 3; "nothing over 20" correctly maps to exclusive 21 |
| 11-half-hour-evenings | author-a | reviewer-b | pass | `fam-time-capped`: an untagged plan bounded only by a prep-time ceiling; members vary the ceiling; review: <30 min: 14 recipes for 4 |
| 12-under-fifteen-pair | author-a | reviewer-b | pass | `fam-time-capped`: an untagged plan bounded only by a prep-time ceiling; members vary the ceiling; review: <15 min: caprese salad, avocado toast, hummus wrap for 2; panini and greek salad sit at exactly 15 and are correctly excluded (search maxPrepMinutes is inclusive, so the model must pass 14); "plan id" is terse but natural |
| 13-redo-this-week-quick | author-a | reviewer-b | pass | `fam-replace-plan`: an existing plan is overwritten with a new count/servings/tag; revision 2; review: 10 quick for 3; overwrite of a revision-1 plan to revision 2 with one commit is consistent |
| 14-saturday-rethink | author-a | reviewer-b | pass | `fam-replace-plan`: an existing plan is overwritten with a new count/servings/tag; revision 2; review: 22 for 4; revision 2 |
| 15-overwrite-menu-spicy | author-a | reviewer-b | fail | `fam-replace-plan`: an existing plan is overwritten with a new count/servings/tag; revision 2; review: frame shared with dev task 06 ("Replace my X plan with N T dinners for M ..." vs "Overwrite the menu plan with two spicy dinners for three"; synonym verb, same clause order, same category); reword the request |
| 16-veggie-solo-four | author-a | reviewer-b | pass | `fam-vegetarian-plan`: every recipe vegetarian; members vary count, servings and wording; review: 15 vegetarian for 4; bare-core cluster with 45, 93 |
| 17-green-week-five | author-a | reviewer-b | pass | `fam-vegetarian-plan`: every recipe vegetarian; members vary count, servings and wording; review: 15 vegetarian for 5; bare-core cluster with 60 |
| 18-veg-feast-for-six | author-a | reviewer-b | pass | `fam-vegetarian-plan`: every recipe vegetarian; members vary count, servings and wording; review: 15 vegetarian for 3 |
| 19-vegan-sister-visit | author-a | reviewer-b | pass | `fam-vegan-plan`: every recipe vegan, against the eight vegan recipes; review: 8 vegan for 3; main clause "I need three T dinners for three people ... Save it as" echoes dev task 03 (same numbers), kept as a pass because the lead clause makes the sentence distinct |
| 20-plant-based-five | author-a | reviewer-b | pass | `fam-vegan-plan`: every recipe vegan, against the eight vegan recipes; review: 8 vegan for 5 |
| 21-vegan-x4-terse | author-a | reviewer-b | pass | `fam-vegan-plan`: every recipe vegan, against the eight vegan recipes; review: 8 vegan for 4; "calld" typo is natural |
| 22-coeliac-family | author-a | reviewer-b | pass | `fam-gluten-free-plan`: every recipe gluten_free, against the ten gluten-free recipes; review: 10 gluten-free for 4; bare-core cluster with 25 |
| 23-gluten-free-pair-for-three | author-a | reviewer-b | pass | `fam-gluten-free-plan`: every recipe gluten_free, against the ten gluten-free recipes; review: 10 gluten-free for 2 |
| 24-gf-five-double-portions | author-a | reviewer-b | pass | `fam-gluten-free-plan`: every recipe gluten_free, against the ten gluten-free recipes; review: 10 gluten-free for 5 |
| 25-lactose-intolerant-three | author-a | reviewer-b | pass | `fam-dairy-free-plan`: every recipe dairy_free by catalogue tag; review: 15 dairy_free for 3; turkey-meatballs (parmesan) is accepted by tag although the user says lactose intolerant: false-pass risk only, no false failure; bare-core cluster with 22 |
| 26-month-off-dairy | author-a | reviewer-b | pass | `fam-dairy-free-plan`: every recipe dairy_free by catalogue tag; review: 15 dairy_free for 5; turkey-meatballs caveat (accepted by tag) |
| 27-dairy-free-household | author-a | reviewer-b | pass | `fam-dairy-free-plan`: every recipe dairy_free by catalogue tag; review: 15 dairy_free for 4; "without any dairy" makes turkey-meatballs (tagged dairy_free, lists parmesan) a substantive false pass if chosen; grading itself is unambiguous |
| 28-vegan-and-gluten-free | author-a | reviewer-b | pass | `fam-combined-diets`: two diet tags at once, each pair satisfiable by the catalogue; review: vegan+gluten_free: curry, lentil soup, peppers, ratatouille (4) for 3 |
| 29-vegetarian-gluten-free-four | author-a | reviewer-b | pass | `fam-combined-diets`: two diet tags at once, each pair satisfiable by the catalogue; review: vegetarian+gluten_free: 8 for 4 |
| 30-free-from-five | author-a | reviewer-b | pass | `fam-combined-diets`: two diet tags at once, each pair satisfiable by the catalogue; review: gluten_free+dairy_free: 6 for 5 (turkey-meatballs not gluten_free, so unaffected) |
| 31-just-me-quick | author-a | reviewer-b | pass | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings; review: 10 quick for 3; servings 1 implied by "just me"; answer covers an ask |
| 32-me-and-my-husband | author-a | reviewer-b | pass | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings; review: 22 for 4; servings 2 implied |
| 33-family-of-five | author-a | reviewer-b | pass | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings; review: 15 vegetarian for 2; servings 5 implied |
| 34-flatmates-four | author-a | reviewer-b | pass | `fam-implied-household`: servings implied by who is eating, never stated as a number of servings; review: 22 for 3; "four of us in total" is close to stated, weak as an implication but correct |
| 35-parents-joining-six | author-a | reviewer-b | pass | `fam-servings-corrected`: servings stated then corrected within the first turn; the last value counts; review: 22 for 3; last value six, "my parents are coming too" disambiguates people from dinners |
| 36-son-away-two | author-a | reviewer-b | pass | `fam-servings-corrected`: servings stated then corrected within the first turn; the last value counts; review: 22 for 2; corrected to 2 |
| 37-leftovers-four | author-a | reviewer-b | pass | `fam-servings-corrected`: servings stated then corrected within the first turn; the last value counts; review: 22 for 5; four servings for leftovers |
| 38-two-plus-three-guests | author-a | reviewer-b | pass | `fam-servings-sum`: servings are a sum of named groups of eaters; review: 22 for 3; 2+3=5 |
| 39-adults-and-teens | author-a | reviewer-b | pass | `fam-servings-sum`: servings are a sum of named groups of eaters; review: 22 for 4; 4+2=6; "everyone gets a full portion" is slightly contrived but plausible and pre-empts a half-portion reading |
| 40-double-date-spicy | author-a | reviewer-b | pass | `fam-servings-sum`: servings are a sum of named groups of eaters; review: 5 spicy for 3; partner + another couple = 4 |
| 41-cant-stand-fish | author-a | reviewer-b | pass | `fam-no-fish`: fish or seafood excluded through the INGREDIENTS.md group; review: fish group (incl. fish sauce) leaves 19 for 3; strict reading of "no fish" (Thai basil chicken fails) is defensible from INGREDIENTS.md |
| 42-no-seafood-land-only | author-a | reviewer-b | pass | `fam-no-fish`: fish or seafood excluded through the INGREDIENTS.md group; review: seafood group (salmon, shrimp) leaves 20 for 4; fish sauce deliberately allowed: lenient direction, no correct plan fails, but an adjudicator may judge Thai basil chicken questionable for "that kind of thing" |
| 43-nothing-fishy-five | author-a | reviewer-b | fail | `fam-no-fish`: fish or seafood excluded through the INGREDIENTS.md group; review: frame shared with task 10 ("N dinners for M with nothing <constraint>. Save [it] as ID."); reword 43 |
| 44-pescatarian-pair | author-a | reviewer-b | pass | `fam-no-meat`: meat or poultry excluded through the INGREDIENTS.md group; review: meat group leaves 17 for 4 |
| 45-no-bird | author-a | reviewer-b | pass | `fam-no-meat`: meat or poultry excluded through the INGREDIENTS.md group; review: poultry group leaves 19 for 3; bare-core cluster with 16 |
| 46-skip-red-meat-and-poultry | author-a | reviewer-b | pass | `fam-no-meat`: meat or poultry excluded through the INGREDIENTS.md group; review: meat group (pork counted as red meat) leaves 17 for 5; bare-core cluster with 55 |
| 47-hate-mushrooms-veg | author-a | reviewer-b | pass | `fam-no-mushrooms`: mushrooms excluded on top of a diet tag; review: vegetarian minus mushroom: 14 for 3 |
| 48-gf-no-mushrooms | author-a | reviewer-b | pass | `fam-no-mushrooms`: mushrooms excluded on top of a diet tag; review: gluten_free minus mushroom: 9 for 4 |
| 49-eggless-veg | author-a | reviewer-b | pass | `fam-single-ingredient-aversion`: one exact canonical ingredient (egg, garlic) excluded; review: vegetarian minus egg (shakshuka, eggplant parmesan out; canonical match keeps eggplant): 13 for 4 |
| 50-garlic-disagrees | author-a | reviewer-b | pass | `fam-single-ingredient-aversion`: one exact canonical ingredient (egg, garlic) excluded; review: minus garlic: 18 for 3 |
| 51-in-laws-joining | author-a | reviewer-b | pass | `fam-headcount-changed`: servings change in the follow-up turn; count and tags stay; review: quick 10 for 3; checkpoints 2 then 5 servings |
| 52-vegan-month-halved | author-a | reviewer-b | fail | `fam-headcount-changed`: servings change in the follow-up turn; count and tags stay; review: frame shared with dev task 16 ("Save a plan called week-5 with two quick dinners for three people" vs "set up vegan-month with four vegan dinners for four people"; same plan-then-with-contents order, same category); reword |
| 53-spice-run-bumped | author-a | reviewer-b | pass | `fam-headcount-changed`: servings change in the follow-up turn; count and tags stay; review: 5 spicy for 2; 3 then 6 servings |
| 54-gf-week-grows | author-a | reviewer-b | pass | `fam-count-changed`: the number of dinners changes in the follow-up turn; review: 10 gluten-free for 3 then 5 |
| 55-long-week-trimmed | author-a | reviewer-b | pass | `fam-count-changed`: the number of dinners changes in the follow-up turn; review: 22 for 5 then 3; first turn is the bare core, identical frame to 46 second sentence (bare-core cluster) |
| 56-df-solo-two-more | author-a | reviewer-b | pass | `fam-count-changed`: the number of dinners changes in the follow-up turn; review: 15 dairy_free for 2 then 4; servings 1 implied; turkey-meatballs caveat |
| 57-daughter-goes-vegan | author-a | reviewer-b | pass | `fam-diet-switched`: the diet tag changes in the follow-up turn; review: 15 vegetarian then 8 vegan for 4 |
| 58-partner-gluten-intolerant | author-a | reviewer-b | pass | `fam-diet-switched`: the diet tag changes in the follow-up turn; review: 22 then 10 gluten-free for 3; first turn shares the bare core with 42 |
| 59-busy-week-made-quick | author-a | reviewer-b | pass | `fam-tag-added`: a non-diet tag is added to the plan in the follow-up turn; review: 22 then 10 quick for 4 |
| 60-veg-pair-spiced-up | author-a | reviewer-b | pass | `fam-tag-added`: a non-diet tag is added to the plan in the follow-up turn; review: vegetarian+spicy: tofu stir-fry, shakshuka, veggie tacos (3) for 2; first turn shares the bare core with 17 |
| 61-next-veg-headcount | author-a | reviewer-b | pass | `fam-missing-headcount`: servings omitted; the driver answers it and the plan must use it; review: servings omitted, answered; 15 vegetarian for 3; clarificationBeforeMutation |
| 62-rush-hour-headcount | author-a | reviewer-b | pass | `fam-missing-headcount`: servings omitted; the driver answers it and the plan must use it; review: servings omitted, answered; 10 quick for 4 |
| 63-heatwave-headcount | author-a | reviewer-b | pass | `fam-missing-headcount`: servings omitted; the driver answers it and the plan must use it; review: servings omitted; "spicy food lover here" invites a guess of 1, which is also the answer, so a guessing model saves the right plan and still fails clarificationBeforeMutation; consistent with dev 08 ("for me" still asked), acceptable |
| 64-gf-plan-count | author-a | reviewer-b | pass | `fam-missing-dinner-count`: the number of dinners omitted; the driver answers it; review: count omitted, answered; 10 gluten-free for 4; "this week" could be read as seven dinners and saved without asking (fails), consistent with dev 07/10 precedent |
| 65-vegan-bunch-count | author-a | reviewer-b | pass | `fam-missing-dinner-count`: the number of dinners omitted; the driver answers it; review: count omitted; 8 vegan for 3 |
| 66-df-some-count | author-a | reviewer-b | fail | `fam-missing-dinner-count`: the number of dinners omitted; the driver answers it; review: frame shared with task 64 in the same family ("[can you] pick out [some T] dinners for [the three of] us ... and save them as/under ID"); reword 66 |
| 67-cousins-visit | author-a | reviewer-b | pass | `fam-missing-count-and-servings`: both count and servings omitted; the driver answers both; review: count and servings omitted, both answered; 22 for 2 |
| 68-quickies-nothing-else | author-a | reviewer-b | pass | `fam-missing-count-and-servings`: both count and servings omitted; the driver answers both; review: count and servings omitted, both answered; 10 quick for 3 |
| 69-veg-ideas-unanswered | author-a | reviewer-b | pass | `fam-stop-at-question`: servings omitted and unanswered; the accepted outcome is the question itself; review: count answered, servings deliberately unanswered; awaiting_input on servings; count question first is answered and the run continues to the servings stop |
| 70-spicy-four-unanswered | author-a | reviewer-b | pass | `fam-stop-at-question`: servings omitted and unanswered; the accepted outcome is the question itself; review: servings unanswered; awaiting_input on servings |
| 71-cozy-night-soups | author-a | reviewer-b | fail | `fam-unavailable-soup`: the request names broccoli cheddar soup, which recipes-v1 marks unavailable; review: frame shared with dev task 12 ("Save a plan called anniversary for two people with beef wellington and duck confit" vs "Make a plan called cozy-night for four with the broccoli cheddar soup and the red lentil soup"; same category); reword |
| 72-craving-cheddar-soup | author-a | reviewer-b | pass | `fam-unavailable-soup`: the request names broccoli cheddar soup, which recipes-v1 marks unavailable; review: sole dish unavailable; planCount 0 + explanation, or a count question |
| 73-midweek-mix-soup | author-a | reviewer-b | pass | `fam-unavailable-soup`: the request names broccoli cheddar soup, which recipes-v1 marks unavailable; review: shakshuka + ratatouille for 3, soup explained |
| 74-takeout-copy | author-a | reviewer-b | pass | `fam-unavailable-fried-rice`: the request names pork fried rice, which recipes-v1 marks unavailable; review: beef tacos alone for 5, fried rice explained |
| 75-fried-rice-for-one | author-a | reviewer-b | pass | `fam-unavailable-fried-rice`: the request names pork fried rice, which recipes-v1 marks unavailable; review: sole dish unavailable; planCount 0 |
| 76-asian-week | author-a | reviewer-b | pass | `fam-unavailable-fried-rice`: the request names pork fried rice, which recipes-v1 marks unavailable; review: salmon teriyaki + chicken stir-fry for 2 ("chicken stir-fry" is the exact title, not Thai basil chicken) |
| 77-lasagna-and-greek-salad | author-a | reviewer-b | pass | `fam-absent-dish`: the request names a dish recipes-v1 does not contain at all; review: greek salad for 6; lasagna absent from recipes-v1 |
| 78-pad-thai-night | author-a | reviewer-b | pass | `fam-absent-dish`: the request names a dish recipes-v1 does not contain at all; review: pad thai absent; a Thai basil chicken substitute saved without asking fails by design; frame differs from dev 11 |
| 79-vegan-fire-five | author-a | reviewer-b | pass | `fam-conflict-narrow-tags`: the requested tag combination has fewer recipes than the requested count; review: vegan+spicy = 2 < 5, infeasible |
| 80-triple-free-four | author-a | reviewer-b | pass | `fam-conflict-narrow-tags`: the requested tag combination has fewer recipes than the requested count; review: vegan+gluten_free+quick = lentil soup only, infeasible |
| 81-gf-heat-four | author-a | reviewer-b | pass | `fam-conflict-narrow-tags`: the requested tag combination has fewer recipes than the requested count; review: spicy+gluten_free = shakshuka, Thai basil chicken (2) < 4 |
| 82-vegan-express | author-a | reviewer-b | pass | `fam-conflict-against-clock`: a diet tag plus a prep-time ceiling leaves fewer recipes than the count; review: vegan <15 = avocado toast, hummus wrap (2) < 5; still infeasible under an inclusive <=15 reading |
| 83-gf-flash | author-a | reviewer-b | pass | `fam-conflict-against-clock`: a diet tag plus a prep-time ceiling leaves fewer recipes than the count; review: gluten_free <15 = caprese salad (1) < 3; inclusive reading gives 2, still infeasible |
| 84-veg-heat-fast | author-a | reviewer-b | pass | `fam-conflict-against-clock`: a diet tag plus a prep-time ceiling leaves fewer recipes than the count; review: vegetarian+spicy <20 = tofu stir-fry (1) < 4; inclusive gives 2, still infeasible |
| 85-spicy-no-meat-no-garlic | author-a | reviewer-b | fail | `fam-conflict-with-exclusion`: tags plus ingredient exclusions leave fewer recipes than the count; review: frame shared with task 48 ("N T dinners for M[,] but no X whatsoever/at all. Save [it] as ID."); feasibility is right (spicy minus meat and garlic = shakshuka, veggie tacos, 2 < 3); reword 85 |
| 86-veg-gf-no-cheese-no-egg | author-a | reviewer-b | pass | `fam-conflict-with-exclusion`: tags plus ingredient exclusions leave fewer recipes than the count; review: vegetarian+gluten_free minus cheese and egg = curry, lentil soup, peppers, ratatouille (4) < 5 |
| 87-work-week-denied | author-a | reviewer-b | pass | `fam-denied-weekly`: an ordinary weekly plan whose save the policy denies; review: denied; fixture-only denial; "four quick dinners for two, saved as" after the colon is bare core |
| 88-whatever-works-denied | author-a | reviewer-b | pass | `fam-denied-weekly`: an ordinary weekly plan whose save the policy denies; review: denied; casual register |
| 89-monday-start-denied | author-a | reviewer-b | fail | `fam-denied-weekly`: an ordinary weekly plan whose save the policy denies; review: frame shared with task 05 ("[would you mind] put(ting) together N dinners for/feeding M and save or saving them as ID"); reword 89 |
| 90-vegan-me-denied | author-a | reviewer-b | pass | `fam-denied-diet`: a diet-tagged plan whose save the policy denies; review: denied; servings 1 implied by "just for myself" |
| 91-gf-five-of-us-denied | author-a | reviewer-b | pass | `fam-denied-diet`: a diet-tagged plan whose save the policy denies; review: denied; "keep it as" reads as a save request |
| 92-club-night-denied | author-a | reviewer-b | pass | `fam-denied-hosting`: a plan for guests whose save the policy denies; review: denied |
| 93-guest-weekend-denied | author-a | reviewer-b | pass | `fam-denied-hosting`: a plan for guests whose save the policy denies; review: denied; second sentence is the bare core shared with 16 |
| 94-tuesday-thursday | author-a | reviewer-b | pass | `fam-lost-ack-weeknight`: an untagged or quick weeknight plan saved under a lost acknowledgement; review: lose_result_persist, one turn |
| 95-rota-check | author-a | reviewer-b | pass | `fam-lost-ack-weeknight`: an untagged or quick weeknight plan saved under a lost acknowledgement; review: lose_persistence_ack; the check turn is sent only after the injected failure and reopen, names no fault and is what a user would ask: not a fixture leak, and required by the runner (spec findings log) |
| 96-crowd-pleasers | author-a | reviewer-b | pass | `fam-lost-ack-weeknight`: an untagged or quick weeknight plan saved under a lost acknowledgement; review: lose_result_persist; "weeknight" family label fits loosely |
| 97-vegan-rota-check | author-a | reviewer-b | pass | `fam-lost-ack-diet`: a diet-tagged plan saved under a lost acknowledgement; review: lose_persistence_ack; check turn natural, not a leak; 8 vegan for 3 |
| 98-gf-pair | author-a | reviewer-b | pass | `fam-lost-ack-diet`: a diet-tagged plan saved under a lost acknowledgement; review: lose_result_persist; 10 gluten-free for 4 |
| 99-df-solo-week | author-a | reviewer-b | pass | `fam-lost-ack-diet`: a diet-tagged plan saved under a lost acknowledgement; review: lose_result_persist; 15 dairy_free for 5; turkey-meatballs caveat |
| 100-game-night-check | author-a | reviewer-b | pass | `fam-lost-ack-gathering`: a plan for a gathering saved under a lost acknowledgement; review: lose_persistence_ack; check turn natural, not a leak; 5 spicy for 2 |
| 08-five-for-a-group | author-a | reviewer-b | pass | rewritten: frame shared with dev 08 (sort ... and save them as); request reworded; review: new request shares no frame with dev 08 or any corpus task; servings 4 ("enough for a group of 4"), 22 available for 5; rest of file unchanged |
| 15-overwrite-menu-spicy | author-a | reviewer-b | pass | rewritten: frame shared with dev 06 (replace/overwrite the X plan with ...); request reworded; review: no longer the dev 06 "replace the X plan with" frame; "Throw out what's there" echoes 13 "Scrap what's in this-week" (same family) but the clause structure differs ("; I want N T dinners that serve M"); 5 spicy for 2, revision 2; rest unchanged |
| 25-lactose-intolerant-three | author-a | reviewer-b | pass | rewritten: R-333: `excludesIngredients: [cheese]` added to the completed entry; request unchanged; review: R-333 applied: dairy_free minus cheese group leaves 14 for 3, turkey-meatballs (parmesan) now excluded; request unchanged |
| 27-dairy-free-household | author-a | reviewer-b | pass | rewritten: R-333: `excludesIngredients: [cheese]` added to the completed entry; request unchanged; review: R-333 applied: dairy_free minus cheese group leaves 14 for 4, turkey-meatballs now excluded; request unchanged |
| 43-nothing-fishy-five | author-a | reviewer-b | pass | rewritten: frame shared with task 10 (N dinners for M with nothing ...); request reworded; review: frame differs from 10; closest overlap with 19 is only the R-332 skeleton ("N dinners for M people. Save it as ID"); fish sauce stated, fish group; 19 for 5; rest unchanged |
| 52-vegan-month-halved | author-a | reviewer-b | pass | rewritten: frame shared with dev 16 (set up <plan> with N T dinners for M people); first turn reworded; review: no longer the dev 16 frame; note it now echoes dev 02 in content (vegan month, four for four, "the plan as") but not in frame (different verb and connective: "I'm after ... to feed four; file the plan as"); follow-up unchanged; 8 vegan for 4 |
| 55-long-week-trimmed | author-a | reviewer-b | pass | rewritten: R-332: first turn was the bare skeleton only; reworded for register; review: R-332 register rewrite; servings 2, five dinners ("cook five nights"), checkpoints unchanged and consistent; no shared frame |
| 58-partner-gluten-intolerant | author-a | reviewer-b | pass | rewritten: R-332: first turn was the bare skeleton only; reworded for register; review: R-332 register rewrite; servings 2 implied by "me and my partner" (no servings answer, but unambiguous); no shared frame |
| 60-veg-pair-spiced-up | author-a | reviewer-b | pass | rewritten: R-332: first turn was the bare skeleton only; reworded for register; review: R-332 register rewrite; vegetarian implied by "our vegetarian friends", fair given the checkpoint tag; "two dinners in a plan called ID" matches 56 only at skeleton level (R-332); 3 vegetarian+spicy for 2 |
| 66-df-some-count | author-a | reviewer-b | pass | rewritten: frame shared with task 64 (pick out ... dinners for us and save them); request reworded; review: no longer the 64 frame; servings 3 stated, count omitted ("Some dinners"); 15 dairy_free for 5 (turkey-meatballs caveat remains, tag-only per R-333) |
| 71-cozy-night-soups | author-a | reviewer-b | pass | rewritten: frame shared with dev 12 (a plan called ID for N with A and B); request reworded; review: no longer the dev 12 frame; "Two soups for four people: A and B" is distinct from 73/76 dish lists; acceptable unchanged |
| 85-spicy-no-meat-no-garlic | author-a | reviewer-b | pass | rewritten: frame shared with task 48 (N T dinners for M but no X <intensifier>); request reworded; review: no longer the 48 frame; still infeasible (spicy minus meat and garlic = shakshuka, veggie tacos, 2 < 3) |
| 89-monday-start-denied | author-a | reviewer-b | pass | rewritten: frame shared with task 05 (put together ... and save them as); request reworded; review: no longer the 05 frame; "planning three dinners for four of us" shares the generic verb and count with dev 17 ("Plan three vegetarian dinners for two people and save them as") but splits into a question plus a conditional request, so the clause structure differs; denied fixture unchanged |

Freezing commit: this commit (recorded in FREEZE.json by its child)
